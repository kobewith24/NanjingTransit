"""Match named residential/commercial OSM areas to nearby mapped entrances or bus stops."""
from pathlib import Path
from collections import defaultdict
import gzip
import json
import math
import osmium

root = Path(__file__).resolve().parents[1]
source = root / ".cache/sources"
data = root / "src/main/resources/network"
graph = json.loads(gzip.decompress((data / "nanjing.json.gz").read_bytes()))
active = {i for line in graph["lines"] if line[2] == "BUS" for i in line[5]}
grid = defaultdict(list)


def cell(x, y):
    return int(x * 200), int(y * 200)


for i in sorted(active):
    title, x, y = graph["stops"][i]
    grid[cell(x, y)].append([title.split("·")[-1] + "公交站旁", x, y])


def distance(p, a, b):
    x, y = (p[0]-a[0])*94400, (p[1]-a[1])*111000
    dx, dy = (b[0]-a[0])*94400, (b[1]-a[1])*111000
    ratio = min(1, max(0, (dx*x+dy*y) / (dx*dx+dy*dy or 1)))
    return math.hypot(x-dx*ratio, y-dy*ratio)


areas = {}
for province in ("jiangsu", "anhui"):
    gates = {}
    items = osmium.FileProcessor(str(source / (province + ".osm.pbf"))).with_locations().with_filter(
        osmium.filter.KeyFilter("landuse", "entrance", "amenity", "building", "tourism"))
    for item in items:
        t = item.tags
        if item.is_node() and t.get("entrance") in ("main", "yes") and t.get("access") not in ("private", "no"):
            gates[item.id] = [t.get("name", "出入口"), item.location.lon, item.location.lat]
        if not item.is_way() or item.id in areas or not t.get("name") or t.get("access") in ("private","no"):
            continue
        public = (t.get("amenity") in ("library","arts_centre","hospital","university","theatre","bus_station")
                  or t.get("tourism") == "museum"
                  or t.get("building") in ("civic","public","library","train_station","retail")
                  or t["name"].endswith(("图书馆","博物馆","客运站","体育馆","会展中心")))
        if not public and t.get("landuse") not in ("residential","retail","commercial"):
            continue
        if not item.is_closed() or not all(p.location.valid() for p in item.nodes):
            continue
        ring = [[p.lon, p.lat] for p in item.nodes]
        xs, ys = zip(*ring)
        if max(xs)-min(xs)>0.02 or max(ys)-min(ys)>0.02:
            continue
        left, low = cell(min(xs)-.001, min(ys)-.001)
        right, high = cell(max(xs)+.001, max(ys)+.001)
        options = {}
        for i in range(left, right+1):
            for j in range(low, high+1):
                for stop in grid.get((i,j), []):
                    p = tuple(stop[1:])
                    if p not in options and any(distance(p,a,b)<(95 if public else 70) for a,b in zip(ring,ring[1:])):
                        options[p] = stop
        entrances = [gates[p.ref] for p in item.nodes if p.ref in gates]
        named = [s for s in options.values() if t["name"] in s[0]]
        anchors = entrances or named or list(options.values())
        if anchors:
            areas[item.id] = [t["name"], ring, anchors]
            if t["name"] in ("扬州市图书馆","宝能睿城"):
                print(t["name"], anchors)

print("mapped areas",len(areas))
payload=json.dumps(list(areas.values()),ensure_ascii=False,separators=(",",":")).encode()
(data/"areas.json.gz").write_bytes(gzip.compress(payload,mtime=0))
