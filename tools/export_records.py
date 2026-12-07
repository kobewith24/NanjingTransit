"""Publish inspectable UTF-8 tables alongside the data attribution page."""
import csv
import gzip
import json
from pathlib import Path

res=Path(__file__).resolve().parents[1]/'src/main/resources'
data=res/'network'
web=res/'static'
g=json.loads(gzip.decompress((data/'nanjing.json.gz').read_bytes()))
with (web/'region-bus.tsv').open('w',encoding='utf-8-sig',newline='') as f:
    t=csv.writer(f,delimiter='\t')
    t.writerow(['线路归属','线路','起点','方向','首班参考HHmm','末班参考HHmm','站序','来源'])
    for name,term,mode,a,b,ids,_,_ in g['lines']:
        if mode!='BUS':continue
        stops=[g['stops'][i][0] for i in ids]
        source='CPTOND-2025'
        if name in ('镇江·606路','滁州·来安N01B路'):source+='及2026年公开首末班，沿用历史站序'
        if name=='扬州·高邮20路':source='高邮客运公示站序及首末班 https://www.gydaolukeyun.com/home/bmfw/index'
        if name=='扬州·润扬城际旅游专线':source='2026-09-10 站序调整 https://www.sina.cn/news/detail/5347686350849792.html'
        if '仪征99路' in name:source+='及2026年站名、班距参考，站位按历史轨迹'
        if '狸高毗邻1路' in name:source='2026公开班表，仅两端';a,b=('0630','1600') if '高淳' in term else ('0730','1700')
        city=name.split('·')[0] if '·' in name else '南京'
        t.writerow([city,name,stops[0],term,a,b,' → '.join(stops),source])
with (web/'region-roads.tsv').open('w',encoding='utf-8-sig',newline='') as f:
    t=csv.writer(f,delimiter='\t')
    t.writerow(['城市','观察日期','白天','早高峰','晚高峰','上年同期白天','上年同期早高峰','上年同期晚高峰'])
    for city,key in [('南京','nanjing'),('扬州','321000'),('镇江','321100'),('常州','320400')]:
        with (data/f'road-{key}.tsv').open(encoding='utf8') as inp:
            rows=csv.reader(inp,delimiter='\t')
            next(rows)
            for row in rows:t.writerow([city]+row)
