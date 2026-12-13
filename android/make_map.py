"""Produce a small vector fallback from Geofabrik OSM extracts, not downloaded raster tiles.
Optional rebuild only. Requires the source files used by tools/build_foot.py and pyosmium.
"""
from collections import Counter
import gzip
import io
import json
import math
from pathlib import Path
import struct
import sys

HERE=Path(__file__).resolve().parent
ROOT=HERE.parent
sys.path.insert(0,str(ROOT/".cache/py"))
import osmium

SCALE=1<<25
PRIMARY={"motorway":5,"trunk":4,"primary":3,"secondary":2,"tertiary":1}
NAMES={"city":10,"town":9,"suburb":8,"district":8}
def xy(lon,lat):
    return (round(SCALE*(lon+180)/360),round(SCALE*(1-math.asinh(math.tan(math.radians(lat)))/math.pi)/2))

def simplify(pts,tolerance):
    if len(pts)<3:return pts
    # Iterative Douglas-Peucker in Mercator units.
    pending=[(0,len(pts)-1)]
    keep={0,len(pts)-1}
    while pending:
        lo,hi=pending.pop()
        if hi-lo<2:continue
        x,y=pts[lo]
        u,v=pts[hi][0]-x,pts[hi][1]-y
        d=u*u+v*v or 1
        error=tolerance*tolerance
        at=None
        for j in range(lo+1,hi):
            dx,dy=pts[j][0]-x,pts[j][1]-y
            f=min(1,max(0,(dx*u+dy*v)/d))
            sq=(dx-f*u)**2+(dy-f*v)**2
            if sq>error:error,at=sq,j
        if at is not None:
            keep.add(at)
            pending.extend(((lo,at),(at,hi)))
    return [pts[j] for j in sorted(keep)]

def main():
    buf=io.BytesIO()
    names={"":0}
    counts=Counter()
    seen=set()
    def add(kind,label,pts):
        names.setdefault(label,len(names))
        if len(pts)>65535:raise ValueError("path too long")
        buf.write(struct.pack("<HHI",kind,len(pts),names[label]))
        for x,y in pts:buf.write(struct.pack("<ii",x,y))
        counts[kind]+=1
    # A margin around the seven cities keeps regional segments visible at the border.
    def inside(lon,lat):
        return 116.96<=lon<=120.44 and 29.90<=lat<=33.56 and not (
            (lon<118.25 and lat<31.45) or (lon>119.7 and lat>32.55))
    for prov in ("jiangsu","anhui"):
        src=ROOT/".cache"/"sources"/(prov+".osm.pbf")
        ways=osmium.FileProcessor(str(src)).with_locations().with_filter(
            osmium.filter.KeyFilter("place","waterway","natural","highway"))
        for item in ways:
            if item.is_node():
                rank=NAMES.get(item.tags.get("place"))
                name=item.tags.get("name","")
                if rank and name and inside(item.location.lon,item.location.lat):
                    add(rank,name,[xy(item.location.lon,item.location.lat)])
                continue
            if not item.is_way():continue
            kind=PRIMARY.get(item.tags.get("highway"),-1)
            if item.tags.get("waterway") in ("river","canal"):kind=6
            if item.tags.get("natural")=="water" and item.tags.get("water") not in ("pond","ditch"):kind=7
            if kind<0 or item.id in seen:continue
            raw=[(n.lon,n.lat) for n in item.nodes if n.location.valid()]
            if len(raw)<2 or not any(inside(*p) for p in raw):continue
            seen.add(item.id)
            pts=[xy(*p) for p in raw]
            if kind==7:
                xs,ys=zip(*pts)
                if (max(xs)-min(xs))*(max(ys)-min(ys))<16000 or pts[0]!=pts[-1]:continue
            simplified=simplify(pts,9 if kind<6 else 23)
            if len(simplified)<2 or (len(simplified)<4 and simplified[0]==simplified[-1]):continue
            add(kind,item.tags.get("name",""),simplified)
    header=json.dumps(list(names),ensure_ascii=False,separators=(",",":")).encode()
    raw=struct.pack("<I",len(header))+header+buf.getvalue()
    data=gzip.compress(raw,compresslevel=9,mtime=0)
    print(counts,"bytes",len(raw),"packed",len(data))
    (HERE/"roads.bin.gz").write_bytes(data)


if __name__=="__main__":
    main()
