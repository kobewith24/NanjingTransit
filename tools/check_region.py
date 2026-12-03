import requests,sys
from datetime import date,timedelta
when=sys.argv[1] if len(sys.argv)>1 else str(date.today()+timedelta(days=1))+'T07:30'
cities=['总统府','扬州市图书馆','镇江·南门汽车客运站','常州·常州汽车总站','滁州·琅琊山','马鞍山·马鞍山汽车客运站','宣城·宣城客运总站']
def query(a,b):
 try:
  r=requests.get('http://localhost:8765/api/routes',params={'origin':cities[a],'destination':cities[b],'maxWalk':5000,'departure':when,'mode':'forecast'},timeout=45).json()['routes']
  if r and any(x['seconds']>y['seconds'] for x,y in zip(r,r[1:])): raise AssertionError('sort')
  assert all(v['walkMeters']<=5000 for v in r)
  return round(r[0]['seconds']/60) if r else 0
 except Exception as e:print(e);return -1
m=[[query(a,b) if a!=b else None for b in range(7)] for a in range(7)]
for row in m:print(row)
print(sum((v or 0)>0 for row in m for v in row))
if any(v is not None and v<=0 for row in m for v in row):sys.exit(1)
