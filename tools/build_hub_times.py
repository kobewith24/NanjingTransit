"""Match dated public timetable observations to both endpoints and line identifier."""
import csv, gzip, json, re, collections, math
from pathlib import Path

root=Path(__file__).resolve().parents[1]
raw=root/'.cache/sources'
out=root/'src/main/resources'
g=json.loads(gzip.decompress((out/'network/nanjing.json.gz').read_bytes()))
stops,lines=g['stops'],g['lines']
cities=('南京','扬州','镇江','常州','滁州','马鞍山','宣城')
def simple(v):
    return re.sub(r'[·\s（）()]','',v.upper()).removesuffix('路')
def stop(v):
    if v.split('·')[0] in cities:v=v.split('·',1)[-1]
    return re.sub(r'\(.*?\)|（.*?）|[·\s]','',v).removesuffix('站')
def parse(raw):
    m=re.fullmatch(r'发车间隔[:：]\s*约?(\d+)(?:[-~](\d+))?分钟/趟',raw)
    if m:return 'band',m[1]+'-'+(m[2] or m[1])
    times=raw.split('：')[-1] if '：' in raw else raw.split(':',1)[-1].strip()
    if re.fullmatch(r'\d\d:\d\d-\d\d:\d\d',times):return 'span',times.replace(':','')
    if re.fullmatch(r'\d\d:\d\d(?:\s+\d\d:\d\d)+',times):
        ts=times.split()
        if ts==sorted(set(ts)):return 'times',','.join(t.replace(':','') for t in ts)
    return None
index=collections.defaultdict(list)
for l in lines:
    if l[2]!='BUS':continue
    city,ref=l[0].split('·',1) if '·' in l[0] else ('南京',l[0])
    index[city,simple(ref),stop(stops[l[5][0]][0]),stop(stops[l[5][-1]][0])].append(l)
found={}
def accept(key,info,date,url):
    candidates=index.get(key,[])
    if len(candidates)!=1:return
    l=candidates[0]
    if l[0] in ('镇江·606路','扬州·仪征99路','滁州·来安N06路'):return
    if sum(x[0]==l[0] and x[1]==l[1] for x in lines)>1:return
    found.setdefault((l[0],l[1]),[l[0],l[1],*info,date,url])
for title,date,url,rows in json.loads((raw/'hubs.json').read_bytes()):
    c=next((c for c in cities if c+'市' in title),None)
    if not c or not date.startswith('2026'):continue
    for name,t in rows:
        m=re.fullmatch(r'(.+?)\((.+?)-(.+)\)',name)
        info=parse(t.split('，')[0].strip())
        if m and info:
            accept((c,simple(m[1]),stop(m[2]),stop(m[3])),info,date,url)
n,relations=json.loads((raw/'osmbus.json').read_bytes())
for rid,(tags,members) in relations.items():
    ref=tags.get('ref','')
    if not tags.get('network','').startswith(('高邮','扬州','仪征')):continue
    if tags['network'].startswith('高邮') and not ref.startswith('高邮'):ref='高邮'+ref
    key=('扬州',simple(ref),stop(tags.get('from','')),stop(tags.get('to','')))
    m=re.fullmatch(r'(\d\d):(\d\d):00',tags.get('interval',''))
    if m and (v:=int(m[1])*60+int(m[2]))>0:
        accept(key,('band',f'{v}-{v}'),'2026-12-01','https://www.openstreetmap.org/relation/'+rid)
print(len(found),collections.Counter(v[2] for v in found.values()),collections.Counter(v[0].split('·')[0] if '·' in v[0] else '南京' for v in found.values()))

with (out/'static/hub-times.tsv').open('w',encoding='utf-8',newline='') as f:
    writer=csv.writer(f,delimiter='\t')
    writer.writerow(['线路','方向','类型(band分钟间隔,times时刻,span首末班)','值','资料快照日期','链接'])
    writer.writerows(sorted(found.values()))
