const routeLayer=(()=>{
  // Nanjing Metro system map: median of solid swatches / coloured line badges.
  // Use the same teal for the connected 6 and S1. See data-sources.html.
  const metro={
    1:'#00a1df',2:'#c2003d',3:'#009750',4:'#7c6fb4',5:'#ffea0b',6:'#42bbb2',
    7:'#256d32',10:'#edc382',S1:'#42bbb2',S2:'#b62436',S3:'#c093b2',
    S4:'#ff6620',S6:'#c29bc3',S7:'#e89b9c',S8:'#f2a456',S9:'#f4c033'
  };
  const aliases={'机场线':'S1','宁马线':'S2','宁和线':'S3','宁滁线':'S4',
    '宁句线':'S6','宁溧线':'S7','宁天线':'S8','宁高线':'S9'};
  function colour(step){
    if(step.mode==='WALK')return '#485668';
    if(step.mode==='BUS')return '#242c3a';
    if(step.mode==='RAIL')return '#6541b3';
    if(step.mode==='TAXI')return '#b3630b';
    const name=step.line.normalize('NFKC').toUpperCase().replace(/\s/g,'');
    const code=name.match(/S\d+(?=号?线|$|\()|\d+(?=号线)/)?.[0]
      || aliases[Object.keys(aliases).find(alias=>name.includes(alias))];
    if(name.startsWith('常州'))return ({1:'#da2633',2:'#076bb3'})[code]||'#7b8090';
    return metro[code] || '#7b8090';
  }

  const canvas=document.getElementById('route-path');
  const ctx=canvas.getContext('2d');
  const legend=document.getElementById('route-key');
  let hitPaths=[];
  canvas.parentElement.addEventListener('pointermove',e=>{
    if(e.buttons || e.pointerType!=='mouse' || canvas.hidden || !document.getElementById('itinerary').hidden)return;
    const rect=canvas.getBoundingClientRect();
    const x=e.clientX-rect.x,y=e.clientY-rect.y;
    for(const {xy} of hitPaths) for(let i=1;i<xy.length;i++){
      const a=xy[i-1],b=xy[i];
      if(x<Math.min(a.x,b.x)-9 || x>Math.max(a.x,b.x)+9 || y<Math.min(a.y,b.y)-9 || y>Math.max(a.y,b.y)+9)continue;
      const dx=b.x-a.x,dy=b.y-a.y;
      const t=Math.max(0,Math.min(1,((x-a.x)*dx+(y-a.y)*dy)/(dx*dx+dy*dy||1)));
      if(Math.hypot(x-a.x-dx*t,y-a.y-dy*t)<=9){
        document.dispatchEvent(new Event('route-hover'));return;
      }
    }
  });
  let parts=[],stops=[],map,ends=[];
  const last=a=>a.at(-1);
  function clear(){
    focusedStep=null;
    canvas.hidden=legend.hidden=true;
    legend.replaceChildren();
    parts=[];stops=[];ends=[];
  }
  function legendItem(step){
    const item=document.createElement('span');
    item.className='route-swatch '+(step.mode==='WALK'?'dashed':step.mode==='BUS'?'bus-mark':'');
    item.style.setProperty('--stroke',colour(step));
    if(step.mode==='TAXI')item.classList.add('cab-key');
    item.textContent=step.line;
    legend.append(item);
  }
  function show(view,route,convert,local){
    clear();
    map=view;
    const messages=new Set(),seen=new Set();
    if(route.steps.some(s=>s.mode==='RAIL'))messages.add('紫色为铁路区间示意，非列车实时位置');
    if(route.taxi)messages.add('橙色为打车接驳估算路线，上下车点仅供参考');
    legend.hidden=false;
    for(const step of route.steps){
      const path=(step.shape||[]).map(p=>convert([p.lng,p.lat]));
      if(step.mode==='WALK' && step.meters===0)continue;
      if(!seen.has(step.line)){legendItem(step);seen.add(step.line);}
      if(path.length<2){
        messages.add(step.line+'缺少轨迹');
        continue;
      }
      if(step.schematic){
        if(step.mode==='WALK' && !step.portals.some(p=>p.action==='站区接驳'))messages.add('步行连线仅示意');
        if(step.mode==='METRO')messages.add('地铁按站序示意');
        if(step.mode==='BUS')messages.add('部分公交站间为连线示意');
      }
      if(local && step.mode==='WALK' && !step.schematic)messages.add('地面步行按路网 · 接路及站内段估算');
      if(step.portals.some(p=>p.action==='枢纽内换乘')){
        messages.add('枢纽内换乘计入步行，通道未绘制');
        continue;
      }
      if(step.portals.some(p=>p.estimatedMeters>0))messages.add('站区与场地内部距离估算');
      if(local && step.mode==='BUS')messages.add(step.line.endsWith('（购票）')?'城际客运走向按道路推算':'公交采用历史轨迹');
      parts.push({step,path,color:colour(step)});
    }
    if(messages.size){
      const tip=document.createElement('small');
      tip.textContent=[...messages].join(' · ');
      legend.append(tip);
    }
    if(!parts.length)return [];
    const rides=parts.filter(p=>p.step.mode!=='WALK');
    for(const [i,ride] of rides.entries()){
      const {step,path,color}=ride;
      const previous=last(stops);
      if(i && previous.name===step.from && Math.hypot(
          (previous.p[0]-path[0][0])*94000,(previous.p[1]-path[0][1])*111000)<12){
        previous.action='换乘';
        previous.color=color;
      }else{
        stops.push({p:path[0],action:step.mode==='TAXI'?'打车':i?'换乘上车':'上车',name:step.mode==='TAXI'?step.from.replace(/附近上车点$/,'附近'):step.from,color});
      }
      stops.push({p:last(path),action:'下车',name:step.mode==='TAXI'?step.to.replace(/附近下车点$/,'附近'):step.to,color});
    }
    for(const {step} of parts){
      for(const portal of step.portals){
        if(portal.action==="站区接驳")continue;
        stops.push({p:convert([portal.point.lng,portal.point.lat]),name:portal.name,
          action:portal.action,color:'#405571',portal:true});
      }
    }
    ends=[parts[0].path[0],last(last(parts).path)];
    canvas.hidden=false;
    canvas.setAttribute('aria-label',stops.map(s=>s.action+' '+s.name).join('，')||'步行路线');
    fit();
    return ends;
  }
  let focusedStep;
  function fit(step){
    focusedStep=step;
    const focus=step ? parts.filter(p=>p.step===step) : parts;
    if(!focus.length)return;
    let west=180,east=-180,south=90,north=-90;
    for(const {path} of focus)for(const [x,y] of path){
      west=Math.min(west,x);east=Math.max(east,x);
      south=Math.min(south,y);north=Math.max(north,y);
    }
    map.fit([west,south],[east,north]);
    paint();
  }
  function disk({x,y},r,color){
    ctx.beginPath();ctx.arc(x,y,r,0,2*Math.PI);
    ctx.fillStyle=color;ctx.fill();
  }
  function trace(path,stroke,width,dash=[]){
    ctx.beginPath();
    ctx.moveTo(path[0].x,path[0].y);
    for(let i=1;i<path.length;i++)ctx.lineTo(path[i].x,path[i].y);
    ctx.strokeStyle=stroke;ctx.lineWidth=width;
    ctx.setLineDash(dash);ctx.stroke();ctx.setLineDash([]);
  }
  // Check segment/rectangle intersections without sampling long off-screen lines.
  function crosses(a,b,x,y,width,height){
    if(Math.max(a.x,b.x)<x || Math.min(a.x,b.x)>x+width ||
       Math.max(a.y,b.y)<y || Math.min(a.y,b.y)>y+height)return false;
    const dx=b.x-a.x,dy=b.y-a.y;
    const offset=dx*(y+height/2-a.y)-dy*(x+width/2-a.x);
    return Math.abs(offset)<=(Math.abs(dx)*height+Math.abs(dy)*width)/2;
  }
  function drawLabels(w,h,lines){
    const labels=[];
    const anchors=stops.filter(s=>!s.portal || map.zoom()>=14.5).map(stop=>({...stop,point:map.project(stop.p)}));
    const bottom=w<460?55:32;
    const occupied=[[0,0,46,89],[0,h-bottom,w,bottom]];
    for(const p of ends){
      const {x,y}=map.project(p);
      occupied.push([x-18,y-46,36,44]);
    }
    for(const {point:{x,y}} of anchors)occupied.push([x-8,y-8,16,16]);
    ctx.font='600 12px "Microsoft YaHei", sans-serif';
    ctx.textBaseline='middle';
    for(const {point,action,name,color} of anchors){
      const {x,y}=point;
      if(x<0 || y<0 || x>w || y>h)continue;
      const text=action+' · '+name;
      const width=Math.min(ctx.measureText(text).width+16,w-12);
      const height=25;
      let rect,score=Infinity;
      // Prefer labels close to the stop. Move them to another row on crowded transfers.
      for(const dy of [13,-38,-12,43,-68,73,-98,103,-128]){
        const top=y+dy;
        if(top<4 || top+height>h-4)continue;
        for(const dx of [-width/2,14,-width-14,30,-width-30,52,-width-52]){
          const left=Math.min(w-5-width,Math.max(5,x+dx));
          if(!occupied.some(([a,b,c,d])=>a<left+width+3 && a+c+3>left && b<top+height+3 && b+d+3>top)){
            const box=[left,top,width,height];
            const target={x:Math.max(left+4,Math.min(x,left+width-4)),y:Math.max(top,Math.min(y,top+height))};
            const length=Math.hypot(target.x-x,target.y-y);
            if(length>=score)continue;
            const obstructs=lines.some(({xy})=>xy.some((p,i)=>
              i>0 && crosses(xy[i-1],p,left-5,top-5,width+10,height+10)));
            const conflicts=labels.some(l=>crosses(point,target,...l.box) || crosses(l.start,l.target,...box));
            const cost=length+(obstructs?140:0)+(conflicts?220:0);
            if(cost<score){rect=box;score=cost;}
          }
        }
        if(score<=13)break;
      }
      if(!rect)continue;
      occupied.push(rect);
      const [left,top]=rect;
      const target={x:Math.max(left+4,Math.min(x,left+width-4)),y:Math.max(top,Math.min(y,top+height))};
      labels.push({box:rect,start:point,target});
      trace([point,target],color,1.5);
      ctx.beginPath();ctx.roundRect(...rect,5);
      ctx.fillStyle='#fff';ctx.fill();ctx.strokeStyle=color;ctx.lineWidth=1.5;ctx.stroke();
      ctx.fillStyle='#202a39';ctx.fillText(text,left+8,top+height/2,width-16);
    }
    for(const {point,color,action} of anchors){
      disk(point,8,'#fff');disk(point,6,color);disk(point,3,'white');
      if(action.startsWith('换乘'))disk(point,1.8,'#263449');
    }
  }
  function paint(){
    if(!parts.length)return;
    const w=canvas.clientWidth,h=canvas.clientHeight,dpr=window.devicePixelRatio||1;
    if(canvas.width!==Math.round(w*dpr) || canvas.height!==Math.round(h*dpr)){
      canvas.width=Math.round(w*dpr);canvas.height=Math.round(h*dpr);
    }
    ctx.setTransform(dpr,0,0,dpr,0,0);
    ctx.clearRect(0,0,w,h);
    ctx.lineCap=ctx.lineJoin='round';
    const lines=parts.map(part=>{
      const {step,path}=part;
      // Keep the selected endpoint for the pin and fit, leaving the unmapped part blank.
      const begin=step.portals.some(p=>p.action==='接入路网')?1:0;
      const end=path.length-(step.portals.some(p=>p.action==='离开路网')?1:0);
      return {...part,xy:path.slice(begin,end).map(p=>map.project(p))};
    });
    for(const {step,xy} of lines)trace(xy,'#fff',step.mode==='WALK'?7:10);
    for(const {step,xy,color} of lines){
      if(step.mode==='WALK')trace(xy,color,4,[5,7]);
      else {
        if(step.mode==='METRO')trace(xy,'rgba(23,37,54,.35)',7.5);
        trace(xy,color,6);
      }
      if(step.mode==='BUS')trace(xy,'#fff',1.4);
      if(step.mode==='RAIL')trace(xy,'#fff',2,[5,7]);
    }
    hitPaths=lines;
    drawLabels(w,h,lines);
    // The draggable pins sit in the map provider's own stacking context.
    ctx.globalCompositeOperation='destination-out';
    for (const p of ends){
      const {x,y}=map.project(p);
      disk({x,y:y-28},16,'black');
      ctx.beginPath();ctx.moveTo(x-7,y-15);ctx.lineTo(x+7,y-15);ctx.lineTo(x,y);ctx.fill();
    }
    ctx.globalCompositeOperation='source-over';
  }
  return {colour,show,clear,paint,fit,refit:()=>fit(focusedStep)};
})();
