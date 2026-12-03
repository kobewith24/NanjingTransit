import sys,json,pathlib;sys.path.insert(0,'.cache/py')
import osmium
n={};rr={}
for p in pathlib.Path(".cache/sources").glob("*.osm.pbf"):
 for o in osmium.FileProcessor(str(p),osmium.osm.RELATION):
  if o.tags.get('route')=='bus':rr[o.id]=[dict(o.tags),[(m.ref,m.role) for m in o.members if m.type=='n']]
ids={i for a,b in rr.values() for i,r in b}
for p in pathlib.Path(".cache/sources").glob("*.osm.pbf"):
 for o in osmium.FileProcessor(str(p),osmium.osm.NODE).with_filter(osmium.filter.IdFilter(ids)):
  n[o.id]=[o.tags.get('name',''),o.location.lon,o.location.lat]
pathlib.Path('.cache/sources/osmbus.json').write_text(json.dumps([n,rr],ensure_ascii=False),encoding='utf8')
print(len(rr),len(n))
