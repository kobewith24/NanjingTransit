"""Build schematic inter-station geometry from the same OSM extracts as the foot graph."""
from collections import defaultdict
from heapq import heappop, heappush
from pathlib import Path
import csv
import gzip
import json
import math
import sys

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "src/main/resources"
sys.path.insert(0, str(ROOT / ".cache/py"))
import osmium


def distance(a, b):
    return math.hypot((a[0] - b[0]) * 94400, (a[1] - b[1]) * 111000)


def read_graph():
    nodes, edges = {}, defaultdict(dict)
    for prov in ("jiangsu", "anhui"):
        pbf = ROOT / ".cache/sources" / (prov + ".osm.pbf")
        ways = osmium.FileProcessor(str(pbf)).with_locations().with_filter(osmium.filter.KeyFilter("railway"))
        for w in ways:
            if not w.is_way() or w.tags.get("railway") != "rail":
                continue
            if w.tags.get("service") in ("spur", "yard") or w.tags.get("usage") in ("industrial", "military"):
                continue
            previous = None
            name = w.tags.get("name", "")
            for n in w.nodes:
                if not n.location.valid() or not (118.05 < n.lon < 120.25 and 30.75 < n.lat < 32.70):
                    previous = None
                    continue
                nodes[n.ref] = (n.lon, n.lat)
                if previous is not None:
                    length = distance(nodes[previous], nodes[n.ref])
                    edges[previous][n.ref] = edges[n.ref][previous] = (length, name)
                previous = n.ref
    # At Wuhu, OSM splits the two high-speed lines into disconnected platforms.
    # Join tracks only within the interchange. These links do not change travel time.
    wh = (118.3860019, 31.349784)
    for i, pt in list(nodes.items()):
        if distance(wh, pt) < 470 and any(edge[1] in ("宁安客专线","合杭高速线") for edge in edges[i].values()):
            edges[i][-1] = edges[-1][i] = (distance(wh, pt), "站区")
    nodes[-1] = wh
    # The Chaoma and Ning'an tracks meet at Ma'anshan East in separate OSM components.
    omh = (118.5367785, 31.6946178)
    for i, pt in list(nodes.items()):
        if distance(omh, pt) < 150:
            edges[i][-2] = edges[-2][i] = (distance(omh, pt), "站区")
    nodes[-2] = omh
    return nodes, edges


def paths(source, starts, edges, ordinary):
    costs, prev, queue = {}, {}, []
    for key, d in starts[source]:
        costs[key] = d
        prev[key] = None
        heappush(queue, (d, key))
    while queue:
        cost, point = heappop(queue)
        if cost != costs[point]:
            continue
        for nxt, (length, name) in edges[point].items():
            weight = 1
            if not name:
                weight = 1.10
            elif name in ("京沪线", "宁芜线", "皖赣线"):
                weight = 1.0 if ordinary else 1.65
            elif ordinary:
                weight = 1.65
            new = cost + length * weight
            if new < costs.get(nxt, float("inf")):
                costs[nxt] = new
                prev[nxt] = point
                heappush(queue, (new, nxt))
    return costs, prev


def simplify(points, epsilon=45):
    # Douglas-Peucker in local metres, preserving endpoints.
    a, b = points[0], points[-1]
    dx, dy = (b[0] - a[0]) * 94400, (b[1] - a[1]) * 111000
    span = dx*dx + dy*dy or 1
    worst, pivot = epsilon, None
    for i, p in enumerate(points[1:-1], 1):
        x, y = (p[0] - a[0]) * 94400, (p[1] - a[1]) * 111000
        t = min(1, max(0, (x*dx + y*dy) / span))
        error = math.hypot(x - t*dx, y - t*dy)
        if error > worst:
            worst, pivot = error, i
    if pivot is None:
        return [a, b]
    return simplify(points[:pivot+1], epsilon)[:-1] + simplify(points[pivot:], epsilon)


def main():
    with (RES / "network/rail-stations.tsv").open(encoding="utf-8") as f:
        stations = {row[0]: (float(row[3]), float(row[4])) for row in list(csv.reader(f, delimiter="\t"))[1:]}
    with (RES / "static/rail-calendar.tsv").open(encoding="utf-8") as f:
        pairs = sorted({tuple(sorted(row[1:3])) for row in list(csv.reader(f, delimiter="\t"))[1:]})
    nodes, edges = read_graph()
    print("Nodes", len(nodes))
    near = {key: [(i, distance(p, pt)) for i, pt in nodes.items() if distance(p, pt) <= (800 if key=="ECH" else 260)]
            for key, p in stations.items()}
    print("Candidates", {k:len(v) for k,v in near.items()})
    data = {}
    last = None
    for a, b in pairs:
        ordinary = "CUH" in (a, b)
        if last != (a, ordinary):
            costs, prev = paths(a, near, edges, ordinary)
            last = (a, ordinary)
        ends = [(costs[i]+d, i) for i,d in near[b] if i in costs]
        if not ends:
            print("No continuous track", a, b)
            continue
        i = min(ends)[1]
        path = [stations[b]]
        corridor = defaultdict(float)
        while i is not None:
            path.append(nodes[i])
            if prev[i] is not None:
                length, name = edges[i][prev[i]]
                corridor[name] += length
            i = prev[i]
        path.append(stations[a])
        path.reverse()
        length = sum(distance(x, y) for x, y in zip(path, path[1:]))
        if length > 4 * distance(path[0], path[-1]):
            print("Unlikely alignment", a, b, length, list(corridor.keys()))
            continue
        print(a, b, round(length / 1000), " ".join(k+str(round(v / 1000)) for k,v in corridor.items() if v>4500))
        data[a+"-"+b] = [[round(x,6),round(y,6)] for x,y in simplify(path)]
    if not data:
        raise ValueError("No paths. Check the source extracts.")
    print(len(data), "of", len(pairs), "station pairs")
    (RES / "network/rail-paths.json.gz").write_bytes(
        gzip.compress(json.dumps(data,separators=(",",":")).encode("utf-8"),mtime=0))


if __name__ == "__main__":
    main()
