"""Build the local, directed taxi feeder network. Data © OpenStreetMap contributors, ODbL."""
from collections import defaultdict
import csv
import gzip
import json
import math
from pathlib import Path
import struct

import osmium

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT/'src/main/resources/network'
CACHE = ROOT/'.cache/sources'
# Effective driving speeds for route comparison, not legal speed limits.
SPEED = {'motorway': 80, 'trunk': 55, 'primary': 36, 'secondary': 30, 'tertiary': 26,
         'unclassified': 22, 'residential': 18, 'living_street': 12, 'service': 12}
EXCLUDE = {'private', 'no', 'customers', 'agricultural', 'forestry', 'delivery', 'permit'}


def stations():
    with (DATA/'rail-stations.tsv').open(encoding='utf8') as fp:
        rows = list(csv.reader(fp, delimiter='\t'))[1:]
    hubs = {(float(r[3]), float(r[4])) for r in rows}
    for coach in json.loads((DATA/'coaches.json').read_bytes()):
        for i in [0, -1]:
            hubs.add(tuple(coach['path'][i]))
    return hubs


def route_network():
    # Index 0.1 degree tiles around covered stations. Allow a margin around the
    # 30 km maximum road distance for snapping and roads crossing a tile.
    tiles = defaultdict(list)
    for x, y in sorted(stations()):
        for i in range(int(x*10)-4, int(x*10)+5):
            for j in range(int(y*10)-3, int(y*10)+4):
                tiles[i, j].append((x, y))
    ids = {}
    seen = set()
    blocked = set()
    nodes = []
    edges = bytearray()
    pack = struct.Struct('>iiB').pack

    def node(ref, x, y, curb):
        if ref is not None and ref in ids:
            v = ids[ref]
            if curb:
                nodes[v][2] = 1
            return v
        v = len(nodes)
        if ref is not None:
            ids[ref] = v
        nodes.append([round(x*1e6), round(y*1e6), int(curb)])
        return v

    for province in ['jiangsu', 'anhui']:
        path = str(CACHE/(province+'.osm.pbf'))
        for n in osmium.FileProcessor(path).with_filter(osmium.filter.KeyFilter('barrier')):
            if n.is_node() and (n.tags.get('barrier') in ('bollard','block','bus_trap','cycle_barrier','jersey_barrier')
                                or any(n.tags.get(k) in EXCLUDE for k in ('access','vehicle','motor_vehicle','motorcar'))):
                blocked.add(n.id)
        ways = osmium.FileProcessor(path).with_locations().with_filter(osmium.filter.KeyFilter('highway'))
        for w in ways:
            if not w.is_way() or w.id in seen:
                continue
            t = w.tags
            kind = t['highway']
            main = kind.removesuffix('_link')
            if main not in SPEED or any(t.get(k) in EXCLUDE for k in ('access','vehicle','motor_vehicle','motorcar','taxi')):
                continue
            if t.get('service') in ('driveway','parking_aisle','emergency_access','drive-through') or t.get('area') == 'yes':
                continue
            speed = min(SPEED[main], 28) if kind.endswith('_link') else SPEED[main]
            if t.get('maxspeed','').isdigit():
                speed = max(1, min(int(t['maxspeed']),speed))
            direction = t.get('oneway','yes' if main=='motorway' or t.get('junction')=='roundabout' else 'no')
            curb = main not in ('trunk','motorway') and kind == main and t.get('junction') != 'roundabout' and all(
                t.get(k,'no') == 'no' for k in ('bridge','tunnel'))
            prev = None
            for p in w.nodes:
                if not p.location.valid() or p.ref in blocked:
                    prev = None
                    continue
                x, y = p.lon, p.lat
                hubs = tiles.get((int(x*10),int(y*10)))
                if not hubs or not any(((x-hx)*94400)**2+((y-hy)*111000)**2 <= 32000**2 for hx,hy in hubs):
                    prev = None
                    continue
                seen.add(w.id)
                v = node(p.ref,x,y,curb)
                if prev is not None:
                    u, px, py = prev
                    parts = max(1,math.ceil(math.hypot((x-px)*94400,(y-py)*111000)/100)) if curb else 1
                    for i in range(1,parts+1):
                        dest = v if i==parts else node(None,px+(x-px)*i/parts,py+(y-py)*i/parts,curb)
                        if u != dest:
                            if direction not in ('-1','reverse'):
                                edges.extend(pack(u,dest,speed))
                            if direction not in ('yes','1','true'):
                                edges.extend(pack(dest,u,speed))
                        u = dest
                prev = v, x, y
        print(province,len(nodes),'points',len(edges)//9,'directed arcs',flush=True)
    return nodes, edges


if __name__ == '__main__':
    nodes, edges = route_network()
    dest = DATA/'taxi-roads.bin.gz'
    with gzip.GzipFile(filename=str(dest),mode='wb',mtime=0,compresslevel=6) as out:
        out.write(struct.pack('>4sii',b'NJT1',len(nodes),len(edges)//9))
        for x,y,curb in nodes:
            out.write(struct.pack('>iiB',x,y,curb))
        out.write(edges)
    print(dest.name,dest.stat().st_size,'bytes')
