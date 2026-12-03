// DataV city boundaries are in GCJ-02. Keep both systems for map and routing.
const fs=require('fs'),coord=require('../src/main/resources/static/vendor/coordtransform.js');
function wgs(p){
  const v=p.slice();
  for(let i=0;i<4;i++){const t=coord.wgs84togcj02(...v);v[0]+=p[0]-t[0];v[1]+=p[1]-t[1]}
  return v.map(x=>+x.toFixed(6));
}
const provinces=[320000,340000].flatMap(id=>JSON.parse(fs.readFileSync('.cache/sources/'+id+'.json')).features);
const region=['南京','扬州','镇江','常州','滁州','马鞍山','宣城'].map(name=>{
  const {geometry:g,properties:p}=provinces.find(f=>f.properties.name===name+'市');
  const gcj=(g.type==='Polygon'?[g.coordinates]:g.coordinates).flat();
  return {name,code:String(p.adcode),center:wgs(p.center),gcj,wgs:gcj.map(r=>r.map(wgs))};
});
fs.writeFileSync('src/main/resources/static/region.json',JSON.stringify(region));
