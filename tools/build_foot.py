"""Extract the pedestrian network. Input: Anhui and Jiangsu OSM PBF, pyosmium 4."""
import gzip
import json
import math
import re
import struct
from pathlib import Path
import osmium

root=Path(__file__).resolve().parents[1]
out=root/'src/main/resources/network'
graph=json.loads(gzip.decompress((out/'nanjing.json.gz').read_bytes()))
stations={s:graph['stops'][s] for line in graph['lines'] if line[2]=='METRO' for s in line[5]}
from PIL import Image, ImageDraw, ImageFilter
region=json.loads((out.parent/'static/region.json').read_bytes())
mask=Image.new("L",(800,800))
def tile(x,y):return int((x-115)*100),int((y-28)*100)
for city in region:
    for ring in city['wgs']:
        ImageDraw.Draw(mask).polygon([tile(x,y) for x,y in ring],fill=1)
mask=mask.filter(ImageFilter.MaxFilter(7)).load()
seen=set()
portals=set()
ids={}
vertices=bytearray()
links=bytearray()
denied=set()
exits=[]
walkways=set("footway path steps pedestrian living_street residential service unclassified tertiary tertiary_link secondary secondary_link primary road track".split())
allowed={'yes','designated','permissive','official'}
restricted={'no','private','customers','military','agricultural','forestry','use_sidepath'}
def inside(lon,lat):
    return 115<lon<123 and 28<lat<36 and mask[tile(lon,lat)]

def blocked(tags):
    if tags.get('foot') in restricted:
        return True
    if tags.get('foot') in allowed:
        return False
    return tags.get('access') in restricted or tags.get('barrier') in ('wall','fence','hedge','locked_gate') or tags.get('locked')=='yes'

def entrance(node):
    x,y=node.location.lon,node.location.lat
    tags=node.tags
    name=tags.get('name:zh') or tags.get('name','')
    def dist(s):
        return math.hypot(94000*(x-s[1]),111200*(y-s[2]))
    close=[s for s in stations if dist(stations[s])<440]
    if not close:
        return
    matched=[s for s in close if stations[s][0].split('·')[-1] in name]
    st=min(matched or close,key=lambda i:dist(stations[i]))
    ref=tags.get("ref","")
    if not ref:
        code=re.search(r'(\d+[A-Za-z]?|[A-Z])(?:号)?(?:出入口|出口|入口|口)?$',name)
        ref=code.group(1) if code else ''
    title=stations[st][0]+' '+(ref+' 号口' if ref and re.fullmatch(r'[\dA-Za-z]+',ref) else '出入口')
    flag=tags.get("entrance","")
    exits.append((st,x,y,title,flag))

def node_id(p):
    if p.ref not in ids:
        ids[p.ref]=len(ids)
        vertices.extend(struct.pack('>ii',round(p.lon*1e6),round(p.lat*1e6)))
    return ids[p.ref]

for province in ('jiangsu','anhui'):
    pbf=root/f'.cache/sources/{province}.osm.pbf'
    items=osmium.FileProcessor(str(pbf)).with_locations().with_filter(
        osmium.filter.KeyFilter('highway','railway','barrier','foot','access'))
    for item in items:
        t=item.tags
        if item.is_node():
            if inside(item.location.lon,item.location.lat):
                if blocked(t):
                    denied.add(item.id)
                elif t.get('railway')=='subway_entrance' and t.get('disused')!='yes':
                    if item.id not in portals: entrance(item); portals.add(item.id)
            continue
        if not item.is_way() or not t.get('highway') or blocked(t):
            continue
        road=t.get('highway')
        if road in ('motorway','motorway_link','construction','proposed') or t.get('motorroad')=='yes':
            continue
        if t.get('foot') not in allowed:
            if road not in walkways or t.get('sidewalk')=='separate' or t.get('sidewalk:both')=='separate':
                continue
            if road=='primary' and (t.get('sidewalk') in ('no','none') or t.get('tunnel')=='yes'):
                continue
        direction=t.get('oneway:foot','')
        flags=1 if direction in ('yes','1','true') else 2 if direction=='-1' else 3
        if road=='steps':
            flags+=4
        if item.id in seen:continue
        seen.add(item.id)
        prev=None
        for p in item.nodes:
            if not p.location.valid() or p.ref in denied or not inside(p.lon,p.lat):
                prev=None
                continue
            if prev is not None and prev.ref!=p.ref:
                links.extend(struct.pack('>iiB',node_id(prev),node_id(p),flags))
            prev=p
print('vertices',len(ids),'edges',len(links)//9,'entrances',len(exits),'stations',len({e[0] for e in exits}),flush=True)
with gzip.open(out/'foot.bin.gz','wb') as f:
    f.write(struct.pack('>ii',len(ids),len(links)//9))
    f.write(vertices)
    f.write(links)
    f.write(struct.pack('>i',len(exits)))
    for st,x,y,title,flag in exits:
        text=title.encode('utf8')
        mode=1 if flag=='entrance' else 2 if flag=='exit' else 3
        f.write(struct.pack('>iddBH',st,x,y,mode,len(text))+text)

