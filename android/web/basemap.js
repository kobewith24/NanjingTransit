// Local vector map: source data are in Web Mercator at zoom 17. Draw only the
// visible portion, using an in-memory grid of byte offsets into the bundled map.
window.addTransitBase=async function(map) {
  const bytes=await fetch('/roads.bin').then(r=>r.arrayBuffer());
  const data=new DataView(bytes),size=data.getUint32(0,true);
  const names=JSON.parse(new TextDecoder().decode(new Uint8Array(bytes,4,size)));
  const grid=new Map(), cell=32768;
  const word=p=>data.getUint16(p,true),int=p=>data.getInt32(p,true);
  for(let pos=4+size;pos<bytes.byteLength;){
    const count=word(pos+2), end=pos+8+count*8;
    let x0=Infinity,x1=-Infinity,y0=Infinity,y1=-Infinity;
    for(let p=pos+8;p<end;p+=8){
      const x=int(p),y=int(p+4);
      x0=Math.min(x0,x);x1=Math.max(x1,x);y0=Math.min(y0,y);y1=Math.max(y1,y);
    }
    for(let x=x0>>15;x<=(x1>>15);x++)for(let y=y0>>15;y<=(y1>>15);y++){
      const key=x*2048+y;
      if(!grid.has(key))grid.set(key,[]);
      grid.get(key).push(pos);
    }
    pos=end;
  }

  const Base=L.GridLayer.extend({
    createTile(t) {
      const canvas=document.createElement('canvas');
      const z=t.z, dpr=Math.min(2,devicePixelRatio), scale=Math.pow(2,z-17);
      canvas.width=canvas.height=256*dpr;
      const ctx=canvas.getContext('2d');
      ctx.scale(dpr,dpr);
      ctx.fillStyle='#f5f3ec';ctx.fillRect(0,0,256,256);
      const x=t.x*256,y=t.y*256;
      const hits=new Set();
      const lowX=Math.max(0,Math.floor(x/scale/cell)),lowY=Math.max(0,Math.floor(y/scale/cell));
      const hiX=Math.min(1023,Math.floor((x+256)/scale/cell)),hiY=Math.min(1023,Math.floor((y+256)/scale/cell));
      // Coarse views use municipal outlines and names supplied by region-map.
      if(z<7 || lowX>855 || hiX<842 || lowY>425 || hiY<409)return canvas;
      for(let i=lowX;i<=hiX;i++)for(let j=lowY;j<=hiY;j++){
        const bucket=grid.get(i*2048+j);
        if(bucket)for(const offset of bucket)hits.add(offset);
      }
      const paths=Array.from({length:8},()=>new Path2D());
      const labels=[];
      const minZoom=[99,12,11,10,8,7,7,8,12,11,11];
      for(const pos of hits){
        const kind=word(pos),n=word(pos+2);
        if(z<minZoom[kind])continue;
        const start=pos+8,end=start+n*8;
        const name=names[int(pos+4)];
        const path=paths[kind];
        let cap=0,at=0,ax=0,ay=0;
        for(let p=start;p<end;p+=8){
          const px=int(p)*scale-x,py=int(p+4)*scale-y;
          if(kind>=8){labels.push([kind,name,px,py,0]);break;}
          if(p===start)path.moveTo(px,py);
          else {
            path.lineTo(px,py);
            const length=(px-ax)**2+(py-ay)**2;
            if(length>cap && (px+ax)>0 && (px+ax)<512 && (py+ay)>0 && (py+ay)<512){
              at=p;cap=length;
            }
          }
          ax=px;ay=py;
        }
        if(kind===7)path.closePath();
        if(kind<=5 && z>=14 && at && name && name.length<11 && cap>2500){
          const ax=int(at-8)*scale-x,bx=int(at)*scale-x;
          const ay=int(at-4)*scale-y,by=int(at+4)*scale-y;
          labels.push([kind,name,(ax+bx)/2,(ay+by)/2,Math.atan((by-ay)/(bx-ax||.01))]);
        }
      }
      ctx.fillStyle='#aed9ec';ctx.fill(paths[7]);
      ctx.lineCap=ctx.lineJoin='round';
      const width=Math.max(.55,Math.min(7,Math.pow(1.25,z-11)));
      const stroke=(i,c,w)=>{ctx.lineWidth=w;ctx.strokeStyle=c;ctx.stroke(paths[i])};
      stroke(6,'#8fc9e5',Math.max(1,width*1.6));
      for(const i of [1,2,3,4,5])stroke(i,'#dedbd1',1.0+width*(.56+i*.22));
      for(const i of [1,2,3,4,5])stroke(i,['','#fff','#fff','#fff5c6','#ffdf99','#ffc373'][i],
          width*(.56+i*.22));
      const seen=new Set(), taken=[];
      for(const [kind,name,lx,ly,angle] of labels.sort((a,b)=>b[0]-a[0])){
        if(!name||seen.has(name))continue;
        ctx.font=kind>=8?'bold 13px sans-serif':'11px sans-serif';
        const half=ctx.measureText(name).width/2+4;
        if(lx<half || lx>256-half || ly<13 || ly>243 || taken.some(([a,b,w])=>Math.abs(a-lx)<w+half && Math.abs(b-ly)<34))continue;
        seen.add(name);taken.push([lx,ly,half]);
        ctx.save();ctx.translate(lx,ly);ctx.rotate(angle);
        ctx.textAlign='center';ctx.textBaseline='middle';
        ctx.strokeStyle='#fcfcfa';ctx.lineWidth=3;ctx.strokeText(name,0,0);
        ctx.fillStyle=kind>=8?'#475770':'#726351';ctx.fillText(name,0,0);
        ctx.restore();
      }
      return canvas;
    }
  });
  new Base({zIndex:1,updateWhenIdle:true,keepBuffer:1,
    attribution:'© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>'}).addTo(map);
};
