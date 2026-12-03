"""Compile published schedules with road-based driving estimates, not vehicle GPS traces."""
import csv
import heapq
import json
import math
import re
from collections import defaultdict
from pathlib import Path

import osmium

root = Path(__file__).resolve().parents[1]
raw = root / '.cache/sources'
output = root / 'src/main/resources'
# Boarding points approximate the station forecourt, not an individual ticket gate.
stations = {
    '金坛东': ('金坛东','常州·金坛客运东站（机场班车）',119.584713,31.751078),
    '溧阳总站': ('溧阳','常州·溧阳汽车总站',119.472264,31.407988),
    '天长候机楼': ('天长','滁州·天长城市候机楼',119.013074,32.674348),
    '镇江汽车站': ('镇江汽车站','镇江·长途汽车客运站',119.429884,32.199215),
    '宣城客运总站（龙川路）': ('宣城总站','宣城·宣城客运总站',118.77152,30.950192),
    '南京葛塘站': ('葛塘','葛塘汽车客运站',118.748942,32.24672),
    '溧水汽车总站': ('溧水总站','溧水汽车客运站',119.04124,31.66505),
    '高淳站': ('高淳站','高淳客运站',118.871262,31.343089),
    '高邮汽车客运站': ('高邮','扬州·高邮汽车客运站',119.499226,32.773982),
    '仪征汽车站': ('仪征','扬州·仪征汽车客运站',119.207647,32.287342),
    '常州奔牛机场站': ('奔牛机场','常州·奔牛机场客运点',119.780496,31.913374),
    '丹徒行政服务中心站': ('丹徒','镇江·丹徒行政服务中心',119.438583,32.130038),
    '扬州西站': ('扬州西', '扬州·扬州西站（汽车）', 119.343123,32.390152),
    '南京南站': ('南京南','南京汽车客运南站',118.790565,31.972023),
    '南京汽车客运站': ('小红山','南京汽车客运站（小红山）',118.793866,32.089524),
    '常州汽车总站': ('常州总站','常州·常州汽车总站',119.967507,31.78998),
    '常州花园汽车站': ('常州花园','常州·花园汽车站',119.886975,31.776687),
    '南京禄口机场': ('禄口机场','禄口机场城际班车点',118.86863,31.732418),
    '郎溪长途汽车站': ('郎溪','宣城·郎溪长途汽车站',119.213322,31.142204),
    '含山汽车站': ('含山','马鞍山·含山汽车站',118.102916,31.726279)
}
aliases={'常州总站':'常州汽车总站','南京客运南站':'南京南站','南京南':'南京南站'}

def load_schedules():
    routes=defaultdict(dict)
    pending=[]
    for file in ('mobile-schedules.json','district-schedules.json','intercity.json','border.json'):
        for page in json.loads((raw/file).read_bytes()):
            if not page:continue
            for t,src,dst,fare in re.findall(r'(\d\d:\d\d) (\S+) (\S+) ¥ ([\d.]+) 起',page['raw']):
                assert '12月4日 周五' in page['raw']
                a,b=(s.split('·')[-1] for s in (src,dst))
                key=(aliases.get(a,a),aliases.get(b,b))
                if all(v in stations for v in key):
                    routes[key][t]=[fare,page['url']]
                else:pending.append(['2026-12-04',src,dst,t,fare,page['url']])
    with (output/'static/pending.tsv').open('w',encoding='utf-8-sig',newline='') as f:
        writer=csv.writer(f,delimiter='\t')
        writer.writerow(['日期','上车点','到达标记（站点未完全核对，不参与规划）','发车','起价','来源'])
        writer.writerows(sorted(set(map(tuple,pending))))
    return routes

def meters(a,b):
    return math.hypot(94400*(a[0]-b[0]),111000*(a[1]-b[1]))

speeds={'motorway':80,'trunk':55,'primary':36,'secondary':30,'tertiary':26}
edges=defaultdict(list)
positions={}
used=set()
for province in ('jiangsu','anhui'):
    for way in osmium.FileProcessor(str(raw/(province+'.osm.pbf'))).with_locations().with_filter(osmium.filter.KeyFilter('highway')):
        if not way.is_way() or way.id in used:continue
        tags=way.tags
        kind=tags.get('highway','')
        speed=speeds.get(kind.removesuffix('_link'))
        if speed is None or any(tags.get(t) in ('private','no')for t in ('access','motor_vehicle','bus')):continue
        if kind.endswith('_link'):speed=28
        if tags.get('maxspeed','').isdigit():speed=min(speed,max(1,int(tags.get('maxspeed'))))
        one=tags.get('oneway','yes' if kind=='motorway' or tags.get('junction')=='roundabout' else '')
        prev=None
        for p in way.nodes:
            if not p.location.valid() or not (117.7<p.lon<120.3 and 30.75<p.lat<33.1):
                prev=None
                continue
            used.add(way.id)
            v=p.ref
            positions[v]=(p.lon,p.lat)
            if prev is not None:
                cost=meters(positions[v],positions[prev])*3.6/speed
                if one!='-1':edges[prev].append((v,cost))
                if one not in ('yes','1','true'):edges[v].append((prev,cost))
            prev=v

def approach(pos):
    return heapq.nsmallest(10,((meters(pos,q)*.24,v)for v,q in positions.items() if meters(pos,q)<1800))

near={a:approach(v[2:]) for a,v in stations.items()}
def path(src,dst):
    queue=near[src].copy()
    final={v:t for t,v in near[dst]}
    best={v:t for t,v in queue}
    previous={}
    target,total=None,math.inf
    while queue:
        t,node=heapq.heappop(queue)
        if t>=total:break
        if t>best[node]:continue
        if node in final and t+final[node]<total:
            total=t+final[node]
            target=node
        for nxt,dt in edges.get(node,()):
            if t+dt<best.get(nxt,math.inf):
                best[nxt]=t+dt
                previous[nxt]=node
                heapq.heappush(queue,(t+dt,nxt))
    if target is None:raise ValueError((src,dst))
    points=[stations[dst][2:]]
    while target is not None:
        points.append(positions[target])
        target=previous.get(target)
    points.append(stations[src][2:])
    return list(reversed(points)),total

routes=load_schedules()
airport='南京禄口机场'
airport_pairs={140090:(airport,'常州汽车总站'),123511:(airport,'金坛东'),
               136639:('金坛东',airport),114998:(airport,'溧阳总站'),86841:('天长候机楼',airport)}
days={}
for item in json.loads((raw/'airport.json').read_bytes()):
    pair=airport_pairs.get(item['name'])
    if not pair:continue
    assert pair not in routes and item['times']
    days[pair]=item['date']
    routes[pair]={t:['',item['url']] for t in item['times']}
records=[]
for (src,dst),trips in routes.items():
    if src=='常州汽车总站':
        first,_=path(src,'常州花园汽车站')
        second,t=path('常州花园汽车站',dst)
        points,total=first+second[1:],25*60+t
    else:points,total=path(src,dst)
    duration=round((total/60+10)/5)*5
    length=round(sum(meters(a,b) for a,b in zip(points,points[1:])))
    a,b=stations[src],stations[dst]
    line=f'{a[0]}—{b[0]}（购票）'
    schedules=sorted(trips)
    print(line,len(trips),duration,round(length/1000),flush=True)
    records.append(dict(line=line,start=a[1],end=b[1],minutes=duration,meters=length,
                        times=schedules,fares=[trips[t][0] for t in schedules],day=days.get((src,dst),'2026-12-04'),
                        path=points,source=trips[schedules[0]][1]))
(output/'network/coaches.json').write_text(json.dumps(records,ensure_ascii=False,separators=(',',':')),encoding='utf8')
with (output/'static/coaches.tsv').open('w',encoding='utf-8-sig',newline='') as f:
    writer=csv.writer(f,delimiter='\t')
    writer.writerow(['售票日期或资料日期','出发站','到达站','参考发车','起价（元）','模型估算车程（分）','来源'])
    for r in records:
        for time,price in zip(r['times'],r['fares']):
            writer.writerow([r['day'],r['start'],r['end'],time,price,r['minutes'],r['source']])
