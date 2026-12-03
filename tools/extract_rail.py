import sys;sys.path.insert(0,'.cache/py')
import osmium,json,pathlib
n={};rr=[]
for p in pathlib.Path(".cache/sources").glob("*.osm.pbf"):
 print(p,osmium.io.Reader(str(p)).header().get('osmosis_replication_timestamp'))
 for o in osmium.FileProcessor(str(p)).with_filter(osmium.filter.KeyFilter('railway','construction:railway','route','proposed:railway')):
  if o.is_node() and o.tags.get('name') and any(a in ['station','stop','halt','proposed','construction'] for a in [o.tags.get('railway'),o.tags.get('construction:railway'),o.tags.get('proposed:railway')]):n[o.id]=[o.tags.get('name'),o.location.lon,o.location.lat]
  if o.is_relation() and o.tags.get('route') in ('subway','light_rail','train') and any(k in o.tags.get('name','') for k in ('宁马','S2','南京地铁6','南京地铁 6','宁滁')):rr.append([o.tags.get('name'),[m.ref for m in o.members if m.type=='n']])
print([r[0] for r in rr][:8])
pathlib.Path('.cache/sources/rail.json').write_text(json.dumps([n,rr],ensure_ascii=False),encoding='utf8')
import sys;sys.path.insert(0,'.cache/py')
import osmium,json,pathlib
n,rr=json.loads(pathlib.Path('.cache/sources/rail.json').read_bytes()); targets={v for k,ids in rr for v in ids}
for p in pathlib.Path(".cache/sources").glob("*.osm.pbf"):
 print(p,osmium.io.Reader(str(p)).header().get('osmosis_replication_timestamp'))
 for o in osmium.FileProcessor(str(p),osmium.osm.NODE).with_filter(osmium.filter.IdFilter(targets)):
  n[str(o.id)]=[o.tags.get('name',''),o.location.lon,o.location.lat]
for k,ids in rr[-3:]:print(k,[n.get(str(i),['-'])[0] for i in ids])
pathlib.Path('.cache/sources/rail.json').write_text(json.dumps([n,rr],ensure_ascii=False),encoding='utf8')