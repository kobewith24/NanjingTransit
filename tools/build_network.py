"""Rebuild the local Nanjing transit graph from the source files listed in README.md."""
import csv
import gzip
import json
import math
import re
import struct
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / ".cache/sources"
RES = ROOT / "src/main/resources"
OUT = RES / "network"
OUT.mkdir(parents=True, exist_ok=True)

def records(filename):
    data = (SOURCE / filename).read_bytes()
    count, header, width = struct.unpack_from("<IHH", data, 4)
    fields = [(data[i:i+11].rstrip(b"\0").decode(), data[i+16]) for i in range(32, header-1, 32)]
    for idx in range(count):
        pos = header + idx*width+1
        row = {}
        for name,size in fields:
            row[name] = data[pos:pos+size].strip().decode("utf-8")
            pos += size
        yield row

def point_shapes(prefix):
    data = (SOURCE/(prefix+"_stops.shp")).read_bytes()
    pos = 100
    while pos < len(data):
        size = 2*struct.unpack_from(">I",data,pos+4)[0]
        assert struct.unpack_from("<I",data,pos+8)[0] == 1
        yield struct.unpack_from("<2d",data,pos+12)
        pos += 8+size


def segment_shapes(prefix):
    data=(SOURCE/(prefix+"_segments.shp")).read_bytes()
    pos=100
    while pos<len(data):
        size=2*struct.unpack_from(">I",data,pos+4)[0]
        points=[]
        if struct.unpack_from("<i",data,pos+8)[0]==3:
            parts,count=struct.unpack_from("<ii",data,pos+44)
            if parts==1:
                for i in range(count):
                    lon,lat=struct.unpack_from("<dd",data,pos+56+i*16)
                    points.append([round(lon,6),round(lat,6)])
        yield points
        pos+=size+8

def bus_tracks(prefix):
    tracks=[]
    for row,points in zip(records(prefix+"_segments.dbf"),segment_shapes(prefix),strict=True):
        a=nodeids.get(prefix+row["s_stopid"])
        b=nodeids.get(prefix+row["e_stopid"])
        if a is None or b is None or len(points)<2:
            continue
        def mismatch(path):
            return max(length(nodes[a],[None,*path[0]]),length(nodes[b],[None,*path[-1]]))
        if mismatch(points)>mismatch(points[::-1]):
            points.reverse()
        if mismatch(points)<=250 and all(116<x<121 and 29<y<34 for x,y in points):
            tracks.append([a,b,points])
    print("accepted bus geometries",len(tracks))
    return tracks

def compact(path,data):
    path.write_text(json.dumps(data,ensure_ascii=False,separators=(",",":")),encoding="utf-8")

def length(a,b):
    return math.hypot((a[1]-b[1])*94000,(a[2]-b[2])*111000)

nodes=[]
lines=[]
nodeids={}
def station(key,name,x,y):
    if key not in nodeids:
        nodeids[key]=len(nodes)
        nodes.append([name,round(x,6),round(y,6)])
    return nodeids[key]

geometry=[]
used=set()
for city,tag in zip(('nanking','yangzhou','zhenjiang','changzhou','chuzhou','ma_on_shan','xuancheng'),('','扬州·','镇江·','常州·','滁州·','马鞍山·','宣城·')):
    prefix=city+'_bus'
    bus=defaultdict(list)
    for row,(x,y) in zip(records(prefix+"_stops.dbf"),point_shapes(prefix),strict=True):
        k=row["stop_id"]
        idx=station(prefix+k,tag+row["name_cn"],x,y)
        bus[row["route_cn"]].append((int(row["sequence"]),idx,k))
    routes={r["route_cn"]:r for r in records(prefix+"_routes.dbf")}
    dist={(r["s_stopid"],r["e_stopid"]):float(r["distance"])*1000 for r in records(prefix+"_segments.dbf")}
    for name,stops in bus.items():
        info=routes.get(name)
        if not info or info["status"]!="1":continue
        if (name,stops[0][2]) in used or "K35路" in name:continue
        used.add((name,stops[0][2]))
        seq=sorted(stops)
        ids=[t[1] for t in seq]
        meters=[max(10,round(dist.get((a[2],b[2]),length(nodes[a[1]],nodes[b[1]])*1.25))) for a,b in zip(seq,seq[1:])]
        if len(ids)<2 or any(m>45000 for m in meters):continue
        # 20 km/h moving speed plus 18 s dwell per stop is the explicit cold-start assumption.
        times=[round(m*3.6/20)+18 for m in meters]
        operator=tag
        for start,city in [('来安','滁州'),('天长','滁州'),('仪征','扬州'),('句容','镇江'),('和县','马鞍山'),('当涂','马鞍山'),('博望','马鞍山'),('溧阳','常州'),('镇江','镇江')]:
            if name.startswith(start):operator=city+'·'
        if name.startswith('仪征99路'):
            info['start_time'],info['end_time']=('0630','1930') if '枢纽' in info['e_stop_cn'] else ('0600','1830')
        lines.append([operator+name.split("(")[0],info["e_stop_cn"],"BUS",info["start_time"],info["end_time"],ids,meters,times])
    geometry.extend(bus_tracks(prefix))
metro=json.loads((SOURCE/"Nanjing-L.json").read_text(encoding="utf-8"))
freq={r["route_id"]:r for r in csv.DictReader((SOURCE/"route_frequency_sources.csv").open(encoding="utf-8-sig")) if r["city"]=="Nanjing"}
bands=[]
names={}
for k,row in freq.items():
    code=re.search(r'S?\d+',row["Line name (English)"]).group()
    name=code+"号线"
    names[k]="地铁"+name
    bands.append("\t".join([name,row["published_peak_headway_min"],row["published_offpeak_headway_min"],str("unsourced" not in row["data source"]).lower()]))
(OUT/"metro-bands.tsv").write_text("\n".join(bands),encoding="utf-8")
mids={}
for row in metro["nodes"]:
    n=row["name"].removeprefix("南京").removesuffix("(地铁站)")
    mids[row["id"]]=station("M"+str(row["id"]),n,row["lon"],row["lat"])
groups=defaultdict(list)
for e in metro["links"]:
    for k in e["route_I_counts"]:
        for direction in e["direction_id"]:
            if k in names:groups[k,direction].append((mids[e["source"]],mids[e["target"]],e["d"],e["duration_avg"]))
tracks=[]
for (k,direction),edges in groups.items():
    adj=defaultdict(list)
    targets=set()
    for a,b,m,s in edges:adj[a].append((b,m,s));targets.add(b)
    def trace(ids,ds,ts):
        nxt=[(b,m,s) for b,m,s in adj.get(ids[-1],[]) if b not in ids]
        if not nxt and ds:
            lines.append([names[k],nodes[ids[-1]][0],"METRO","0600","2230",ids,ds,ts])
            if direction=="0":tracks.append([[nodes[i][2],nodes[i][1]] for i in ids])
        for b,m,s in nxt:trace(ids+[b],ds+[max(1,round(m))],ts+[max(1,round(s))])
    for a in set(adj)-targets:trace([a],[],[])
# Xuanzhou Transport Bureau: only the two confirmed termini of this infrequent service.
ends=[next(i for i,node in enumerate(nodes) if node[0]==n) for n in ('宣城·狸桥镇政府','高淳枢纽站')]
for a,b in [ends,ends[::-1]]:
    lines.append(['宣城·狸高毗邻1路',nodes[b][0],'BUS','0630','1700',[a,b],[28000],[3000]])
# Add operational rail only. Timings here are distance-based estimates.
osm,rels=json.loads((SOURCE/'rail.json').read_bytes())
def rail(name,seq,first,last,kmh,band):
    ids=[]
    for title,x,y in seq:
        same=next((i for i in mids.values() if nodes[i][0]==title and length(nodes[i],[title,x,y])<500),None)
        if same is None:
            same=station("rail"+str(len(nodes)),title,x,y)
            mids["rail"+str(same)]=same
        ids.append(same)
    ds=[round(length(nodes[a],nodes[b])*1.06) for a,b in zip(ids,ids[1:])]
    ts=[round(m*3.6/kmh+32) for m in ds]
    tracks.append([[nodes[i][2],nodes[i][1]] for i in ids])
    for step in (1,-1):
        direction=ids[::step]
        lines.append([name,nodes[direction[-1]][0],"METRO",first,last[0 if step==1 else 1],direction,ds[::step],ts[::step]])
    bands.append(name.replace("地铁","")+"\t"+band)
    print(name,len(ids),round(sum(ts)/60))
for label,match,first,last,speed,band in [
  ('地铁S2号线','西善桥 → 太白','0600',['2200','2200'],76,'6\t8.5\ttrue'),
  ('地铁6号线','南京南站→栖霞山','0600',['2338','2300'],55,'8\t10\tfalse'),
  ('滁州·地铁S4号线','汊河→滁州高铁站','0630',['2130','2130'],77,'15\t15\tfalse')]:
    seq=[]
    for idx,ref in enumerate(next(ids for k,ids in rels if match in k)):
        title,x,y=osm[str(ref)]
        if 'S4' in label and title in ('相官','腰铺','担子','水口'):continue
        prefix='滁州·' if 'S4' in label else '马鞍山·' if 'S2' in label and idx>=8 else ''
        seq.append([prefix+title.replace('・','·'),x,y])
    rail(label,seq,first,last,speed,band)
p='changzhou_metro'
seqs=defaultdict(list)
for r,(x,y) in zip(records(p+'_stops.dbf'),point_shapes(p),strict=True):
    title=r['name_cn']
    if title in ('常州火车','常州北'):title+='站'
    seqs[r['route_cn']].append((int(r['sequence']),['常州·'+title,x,y]))
for number,interval in [('1','7.762'),('2','7.722')]:
    seq=next(v for k,v in seqs.items() if k.startswith("地铁"+number+"号线(") and len(v)>=15)
    rail('常州·地铁'+number+'号线',[s for i,s in sorted(seq)],'0625',['2200','2200'],47,'6\t'+interval+'\ttrue')
(OUT/"metro-bands.tsv").write_text("\n".join(bands),encoding="utf-8")
# Current 99 route names, preserving the historical geometry and other lines'
# stop identities. Append after the metro nodes to preserve the entrance index.
renamed = {'客运枢纽':'仪征客运枢纽','胥浦站':'胥浦车站',
           '胥浦汽车站':'胥浦车站','棠城广场东':'雄州地铁站'}
track_pairs = {}
for line in lines:
    if line[0]=='滁州·来安N01B路':
        line[3:5]=['0645','1920'] if '林场' in line[1] else ['0700','1918']
    if line[0]=='D13路/D13路':
        line[0]='D13路'
    if line[0]=='606路' and line[1] in ('经天路地铁站','南门汽车站'):
        line[0]='镇江·606路'
        line[3:5]=['0620' if line[1]=='经天路地铁站' else '0630','1820']
    if line[0]!='扬州·仪征99路':
        continue
    # Single reported 2025 run (see data-sources). Preserve segment weights.
    original=sum(line[7])
    line[7]=[round(t*3000/original) for t in line[7]]
    line[7][-1]+=3000-sum(line[7])
    old=line[5]
    ids=[]
    for i in old:
        title,x,y=nodes[i]
        ids.append(station('yz99-'+str(i),renamed[title],x,y) if title in renamed else i)
    line[1]=nodes[ids[-1]][0]
    line[5]=ids
    for old_pair, pair in zip(zip(old,old[1:]),zip(ids,ids[1:])):
        if pair!=old_pair:track_pairs[old_pair]=pair
geometry.extend([[*track_pairs[a,b],path] for a,b,path in geometry if (a,b) in track_pairs])
# The operator's current Gaoyou 20 stop list supersedes the archived service via 第二中学.
# Both archived directions contain the published platforms in the corresponding order.
official20 = '临泽新客运站 蒋颜村 朱堆村 法青村 洋汊村 北荡村 东荡村 三联水产市场 兴联 兴楼 米仓 司徒养殖场 徐邵 王家 宝安 俞胡 二沟 二沟卫生院 范家桥 二沟轮窑 南丰桥 红庄桥 一沟大桥 红光桥 陈庄 文体中心 高铁客运枢纽'.split()
for line in lines:
    if line[0] != '扬州·高邮20路':
        continue
    ids = line[5]
    sequence = official20 if line[1] == official20[-1] else official20[::-1]
    indices = [i for i, ident in enumerate(ids) if nodes[ident][0].removeprefix('扬州·') in sequence]
    if [nodes[ids[i]][0].removeprefix('扬州·') for i in indices] != sequence:
        raise ValueError('Check Gaoyou 20 platforms against the operator stop list')
    distances, seconds = [], []
    for a, b in zip(indices, indices[1:]):
        if b == a + 1:
            distances.append(line[6][a])
            seconds.append(line[7][a])
        else:
            _, x, y = nodes[ids[a]]
            _, lon, lat = nodes[ids[b]]
            distance = round(1.25 * 111195 * math.hypot((x-lon)*math.cos(math.radians((lat+y)/2)), y-lat))
            distances.append(distance)
            seconds.append(round(distance*3.6/20) + 18)
    line[3:8] = ['0650' if sequence[0] == official20[0] else '0700', '1710',
                 [ids[i] for i in indices], distances, seconds]
from runyang import update as update_runyang
update_runyang(nodes, lines, geometry)
payload=json.dumps({"stops":nodes,"lines":lines,"busTracks":geometry},ensure_ascii=False,separators=(",",":")).encode()
(OUT/"nanjing.json.gz").write_bytes(gzip.compress(payload,compresslevel=5,mtime=0))
pois=[[nodes[i][0],nodes[i][2],nodes[i][1]] for i in mids.values()]
# WGS-84 visitor entrance near the Presidential Palace, distinct from the metro station.
pois.append(["扬州市图书馆",32.39417,119.36677])
pois.append(["总统府",32.0452,118.7907])
compact(RES/"static/map-network.json",{"places":pois,"tracks":tracks})
print("stops",len(nodes),"bus patterns",sum(x[2]=="BUS" for x in lines),"metro patterns",sum(x[2]=="METRO" for x in lines),"archive bytes",len(payload))
