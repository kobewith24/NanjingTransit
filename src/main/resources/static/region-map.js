// Both the server and the picker use the same simplified city outlines.
const regionMap=(()=>{
  const canvas=document.getElementById('region-layer'),ctx=canvas.getContext('2d');
  const select=document.getElementById('region-focus');
  const data=fetch('/region.json').then(r=>r.json());
  let cities=[], view, convert;
  const merc=y=>Math.log(Math.tan(Math.PI*(.25+y/360)))*180/Math.PI;
  function polygon(rings,fy){
    const path=new Path2D();
    for(const ring of rings){
      ring.forEach(([x,y],i)=>i?path.lineTo(x,fy(y)):path.moveTo(x,fy(y)));
      path.closePath();
    }
    return path;
  }
  function paint(){
    if(!cities.length)return;
    const w=canvas.clientWidth,h=canvas.clientHeight,d=Math.min(devicePixelRatio,2);
    if(canvas.width!==Math.round(w*d)||canvas.height!==Math.round(h*d)){
      canvas.width=Math.round(w*d);canvas.height=Math.round(h*d);
    }
    const [lng,lat]=view.center(),p=view.project([lng,lat]);
    const sx=view.project([lng+1,lat]).x-p.x;
    document.getElementById('map-panel').classList.toggle('regional',sx<145);
    if(sx>=145)document.getElementById('map-panel').classList.remove('all-cities');
    ctx.setTransform(d,0,0,d,0,0);
    ctx.clearRect(0,0,w,h);
    ctx.fillStyle='rgba(226,232,240,.91)';ctx.fillRect(0,0,w,h);
    ctx.save();
    ctx.translate(p.x,p.y);ctx.scale(sx,-sx);ctx.translate(-lng,-merc(lat));
    ctx.globalCompositeOperation='destination-out';ctx.fillStyle='#000';ctx.strokeStyle='#000';
    ctx.lineJoin='round';ctx.lineWidth=Math.max(.009,1.5/sx);
    for(const c of cities){ctx.fill(c.path,'evenodd');ctx.stroke(c.path);}
    ctx.globalCompositeOperation='source-over';
    if(view.zoom()<12){
      ctx.strokeStyle='rgba(52,77,114,.42)';ctx.lineWidth=1/sx;
      for(const c of cities)ctx.stroke(c.path);
    }
    ctx.restore();
    if(view.zoom()<11){
      ctx.font='bold 13px "Microsoft YaHei",sans-serif';ctx.textAlign='center';
      ctx.textBaseline='middle';ctx.lineWidth=4;ctx.lineJoin='round';ctx.strokeStyle='#fff';
      for(const city of cities){
        let {x,y}=view.project(convert(city.center));
        if(sx<100 && city.name==='扬州')y-=10;
        if(sx<95 && city.name==='滁州')x-=10;
        if(sx<95 && city.name==='马鞍山')x-=17;
        if(sx<95 && city.name==='常州')x+=9;
        if(sx<100 && city.name==='镇江'){x+=8;y+=6;}
        city.label=[x,y];
        ctx.fillStyle=city.name==='南京'?'#a12d32':'#283f61';
        ctx.strokeText(city.name,x,y);ctx.fillText(city.name,x,y);
      }
    }
  }
  async function start(map,toGCJ){
    view=map;convert=view.amap?toGCJ:p=>p;
    cities=(await data).map(c=>({...c,
      path:polygon(view.amap?c.gcj:c.wgs,merc),check:polygon(c.wgs,y=>y)}));
    document.getElementById('picker').append(canvas);
    select.disabled=false;
    for(const c of cities)select.add(new Option(c.name+'市',c.name));
    select.onchange=()=>{
      const city=cities.find(c=>c.name===select.value);
      document.getElementById('map-panel').classList.toggle('all-cities',!city);
      if(city){
        const [x,y]=city.center;
        view.fit(convert([x-.046,y-.028]),convert([x+.046,y+.028]));
      }else{
        const pts=cities.flatMap(c=>c.wgs.flat()),xs=pts.map(p=>p[0]),ys=pts.map(p=>p[1]);
        view.fit(convert([Math.min(...xs),Math.min(...ys)]),convert([Math.max(...xs),Math.max(...ys)]),true);
      }
      select.value='';
      paint();
    };
    paint();
  }
  const hit=document.createElement('canvas').getContext('2d');
  hit.lineWidth=.008;
  function city(p){
    return (cities.find(c=>hit.isPointInPath(c.check,...p,'evenodd')) ||
      cities.find(c=>hit.isPointInStroke(c.check,...p)))?.name;
  }
  function zoomCity(point){
    if(!document.getElementById('map-panel').classList.contains('regional'))return false;
    const {x,y}=view.project(point);
    const target=cities.find(c=>c.label&&Math.abs(x-c.label[0])<20&&Math.abs(y-c.label[1])<10);
    if(!target)return false;
    select.value=target.name;select.onchange();return true;
  }
  return {paint,start,city,zoomCity};
})();