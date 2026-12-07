"""Match dated public timetable observations to both endpoints and line identifier."""
import csv, gzip, json, re, collections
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
from collect_city_times import CITIES
from timetable_profiles import ALL, profiles

index = collections.defaultdict(list)
identities = collections.Counter((line[0], line[1]) for line in lines)
for line in lines:
    if line[2] == 'BUS':
        city, ref = line[0].split('·', 1) if '·' in line[0] else ('南京', line[0])
        index[city, simple(ref), stop(stops[line[5][0]][0]), stop(stops[line[5][-1]][0])].append(line)
records = {}
overrides = {'镇江·606路','扬州·仪征99路','滁州·来安N06路','宣城·狸高毗邻1路','宣城·118路','宣城·122路'}


def accept(key, rules, stamp, url, scope):
    choices = index.get(key, [])
    if not rules or len(choices) != 1:
        return
    line, terminal = choices[0][:2]
    if identities[line, terminal] != 1 or line in overrides:
        return
    # More specific service calendars supersede unqualified station snippets.
    restricted = any(row[:3] != ALL for row in rules)
    priority = (restricted, rules[0][3] != 'closed', scope, stamp, any(r[3] in ('times','window-band') for r in rules))
    previous = records.get((line, terminal))
    if previous is None or priority > previous[0]:
        records[line, terminal] = (priority, rules, stamp, url)


def match(city, name, parts, stamp, url, scope):
    m = re.fullmatch(r'(.+?)\((.+?)-(.+)\)', name)
    if not m or not stamp.startswith('2026'):
        return
    rules = profiles(parts)
    # A published qualifier without a usable table must not turn into all-day service.
    if not rules and re.search(r'停运|工作日|周末|周[一二三四五六日]|\d月\d', ' '.join(parts)):
        rules = [('0101','1231','unknown','closed','-')]
    if rules and len({r[:3] for r in rules}) != len(rules):
        rules = [('0101','1231','unknown','closed','-')]
    accept((city, simple(m[1]), stop(m[2]), stop(m[3])), rules, stamp, url, scope)


for title, stamp, url, rows in json.loads((raw/'hubs.json').read_bytes()):
    city=next((c for c in cities if c+'市' in title),None)
    for name, summary in rows:
        match(city, name, [summary.removesuffix('，查看详情').strip()], stamp, url, 1)
for code, page in json.loads((raw/'city-timetables.json').read_bytes()).items():
    if code in CITIES:
        for name, parts, target in page['rows']:
            match(CITIES[code], name, parts, page['date'], 'https://www.modiauto.com.cn/cx/bus_c'+code+'.html', 2)
_, relations=json.loads((raw/'osmbus.json').read_bytes())
for rid,(tags,members) in relations.items():
    ref=tags.get('ref','')
    if not tags.get('network','').startswith(('高邮','扬州','仪征')):continue
    if tags['network'].startswith('高邮') and not ref.startswith('高邮'):ref='高邮'+ref
    key=('扬州',simple(ref),stop(tags.get('from','')),stop(tags.get('to','')))
    m=re.fullmatch(r'(\d\d):(\d\d):00',tags.get('interval',''))
    if m and (v:=int(m[1])*60+int(m[2]))>0:
        accept(key,[(*ALL,'band',f'{v}-{v}')],'2026-12-01','https://www.openstreetmap.org/relation/'+rid,0)

# The city transport bureau's new terminal hours take priority over directory snippets.
for terminal, clock in [('迈皋桥东','0630-2215'),('南京开发区','0630-2300')]:
    records['333路',terminal] = ((), [(*ALL,'span',clock)], '2026-09-30',
                                 'https://jtj.nanjing.gov.cn/njsjtysj/202609/t20260924_5917834.html')
from runyang import LINE
times = '0630,0720,0820,0920,1020,1120,1250,1350,1500,1610,1720,1830'
for terminal, mask, day, source in [('扬州·新北门桥','all','2026-08-24','54334'),('镇江·焦山风景区','123467','2026-08-22','67348')]:
    records[LINE,terminal] = ((), [('0101','1231',mask,'times',times)], day, 'https://www.modiauto.com.cn/cx/bus_'+source+'.html')

for terminal, first in [('高铁客运枢纽','0650'), ('临泽新客运站','0700')]:
    records['扬州·高邮20路',terminal] = ((), [(*ALL,'window-band',first+'-1710/60-90')],
                                    '2026-12-07','https://www.gydaolukeyun.com/home/bmfw/index')
records['扬州·高邮188路','司徒客运站'] = ((), [(*ALL,'times','0900,1030,1530')],
                                    '2026-08-24','https://www.modiauto.com.cn/cx/bus_103944.html')
records['扬州·高邮188路','扬州东部客运枢纽'] = ((), [
    ('1001','0430','all','times','0630,1230,1530'), ('0501','0930','all','times','0600,1230,1530')],
    '2026-08-24','https://www.modiauto.com.cn/cx/bus_98955.html')
regular, conditional = [], []
for (line, terminal), (_, rules, stamp, source) in sorted(records.items()):
    if len(rules) == 1 and rules[0][:3] == ALL:
        regular.append([line,terminal,*rules[0][3:],stamp,source])
    else:
        conditional.extend([line,terminal,*r,stamp,source] for r in rules)
for name, header, rows in [
        ('hub-times', ['线路','方向','类型','值','资料快照日期','来源'], regular),
        ('service-calendar', ['线路','方向','开始月日','结束月日','运营日','类型','值','资料快照日期','来源'], conditional)]:
    with (out/'static'/f'{name}.tsv').open('w',encoding='utf-8',newline='') as f:
        writer=csv.writer(f,delimiter='\t',lineterminator='\n')
        writer.writerow(header)
        writer.writerows(rows)
print('Regular:',len(regular),'Conditional:',len(set(tuple(r[:2]) for r in conditional)), 'Unknown:',sum(r[4]=='unknown' for r in conditional))
