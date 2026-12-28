const mapPicker = (() => {
  const id = name => document.getElementById(name);
  const keys = ['origin','destination'];
  const fields = Object.fromEntries(keys.map(k => [k,document.querySelector('[name='+k+']')]));
  const picks = {}, pins = {};
  const caption = k => k === 'origin' ? '起点' : '终点';
  const toGCJ = point => coordtransform.wgs84togcj02(...point);
  function toWGS(point) {
    const result = [...point];
    for (let i=0; i<4; i++) {
      const transformed = toGCJ(result);
      result[0] += point[0]-transformed[0];
      result[1] += point[1]-transformed[1];
    }
    return result;
  }
  const distance = (a,b) => Math.hypot(94000*(a[0]-b[0]),111000*(a[1]-b[1]));
  const initial = [118.7898,32.0438];
  let role = 'origin', view, lastPick, updating = false;
  let currentRoute, browsing=false;
  function mapClick(point){
    if(document.querySelector('.search-panel.is-leg'))return;
    if(!regionMap.zoomCity(point)&&!browsing)place(point);
  }
  function choose(kind) {
    browsing=false;
    id('map-panel').classList.remove('browsing');
    role = kind;
    lastPick=null;
    for (const k of keys) id('pick-'+k).setAttribute('aria-pressed', k===kind);
    id('map-hint').textContent = '点选'+caption(kind)+'，可切换城市，拖动图钉微调。';
  }
  function pinElement(k) {
    const el = document.createElement('div');
    el.className='location-pin '+k;
    el.title='拖动调整'+caption(k);
    const badge = document.createElement('b');
    badge.textContent=caption(k)[0];
    el.append(badge);
    return el;
  }
  function label(k, text) {
    text=text.replace(/#(\d+[A-Za-z]?)(附近)?$/, ' $1 号口$2');
    fields[k].value=text;
    document.querySelectorAll('[data-endpoint="'+k+'"]').forEach(n=>n.textContent=text);
  }
  async function nearStop([lng,lat]) {
    const r = await fetch('/api/map/stops?'+new URLSearchParams({lng,lat,radius:1056}));
    if (!r.ok) return;
    const [p] = await r.json();
    if (!p) return;
    const d=distance([lng,lat],[p.lng,p.lat]);
    return d<=8 ? p.name : p.name+'附近';
  }
  async function place(point,kind=role,drag=false) {
    if(document.querySelector('.search-panel.is-leg')){drawRoute();return}
    const wgs = view.amap ? toWGS(point) : point;
    const city=regionMap.city(wgs);
    if (!city) {
      if (drag) {
        if (pins[kind]) setPin(kind,pins[kind].point);
      }
      id('map-hint').textContent='请选择七市范围内的位置，淡色区域暂未覆盖。';
      return;
    }
    const pick = {wgs,point};
    picks[kind]=pick;
    if (drag) pins[kind].point=point;
    else setPin(kind,point);
    updating=true;
    fields[kind].value='地图所选'+caption(kind);
    fields[kind].dispatchEvent(new Event('input',{bubbles:true}));
    updating=false;
    if (!drag && kind==='origin') choose('destination');
    else id('map-hint').textContent='已设置'+caption(kind)+'，可拖动图钉微调。';
    lastPick=pick;
    try {
      const name=await view.name?.(point) || await nearStop(wgs);
      // Address lookup can finish after the user has swapped the endpoints.
      kind=keys.find(k=>picks[k]===pick);
      if (kind && name) {
        label(kind,city!=='南京'&&!name.startsWith(city)?city+'·'+name:name);
        if (lastPick===pick) id('map-hint').textContent=caption(kind)+'已选 '+fields[kind].value+
          (kind==='origin' && role==='destination'?'，请点选终点。':'，可拖动微调。');
      }
    } catch { /* The selected location remains usable without an address. */ }
  }
  function setPin(k,point) {
    pins[k]?.remove();
    delete pins[k];
    if(point)pins[k]={point,remove:view.pin(point,pinElement(k),p=>place(p,k,true))};

  }
  for (const k of keys) {
    id('pick-'+k).onclick=()=>{choose(k); if(pins[k]) view.focus(pins[k].point);};
    fields[k].addEventListener('input',()=>{
      if(updating) return;
      delete picks[k];setPin(k,null);choose(k);
    });
  }
  id('overview').onclick=()=>{panel.classList.remove('all-cities');routeLayer.fit();};
  id('center-pick').onclick=()=>{if(view) place(view.center());};
  const panel=id('map-panel');
  id('expand-map').onclick=()=>{
    const expanded=panel.classList.toggle('expanded');
    document.body.classList.toggle('map-open',expanded);
    id('expand-map').textContent=expanded?'收起地图':'展开地图';
    id('expand-map').setAttribute('aria-pressed',expanded);
    view?.resize();
    if(browsing)routeLayer.refit();
  };
  document.addEventListener('keydown',e=>{
    if(e.key==='Escape' && panel.classList.contains('expanded')) id('expand-map').click();
  });
  choose(role);
  const stopIds=new Map();
  let suggestTimer,seq=0;
  for(const key of keys)fields[key].addEventListener('input',()=>{
    const q=fields[key].value.trim(),token=++seq;
    if(!updating)id('place-names').replaceChildren();
    clearTimeout(suggestTimer);
    if(updating || !q)return;
    suggestTimer=setTimeout(async()=>{
      try {
        const res=await fetch('/api/map/names?'+new URLSearchParams({q,details:true}));
        const names=await res.json();
        if(res.ok && token===seq) {
          for(const option of names)if(option.id.startsWith('stop:'))stopIds.set(option.label,option.id);
          id('place-names').replaceChildren(...names.map(n=>new Option(n.label,n.label)));
        }
      }catch{}
    },180);
  });
  const network=fetch('/map-network.json').then(r=>r.json()).then(data=>{
    for(const [name] of data.places){
      const o=document.createElement('option');o.value=name;id('place-names').append(o);
    }
    return data;
  }).catch(()=>({tracks:[],places:[]}));
  function vectorStyle() {
    const layers=[{id:'background',type:'background',paint:{'background-color':'#f5f3ee'}}];
    const add=(source,type,paint,options={})=>layers.push({
      id:source,type,source:'city','source-layer':source,paint,...options
    });
    const byClass=(values,other)=>['match',['get','class'],...values,other];
    add('landuse','fill',{'fill-color':byClass([['school','college','university'],'#ede9d7','hospital','#f5e3df','industrial','#ebe7e6'],'#f0eee7')});
    add('landcover','fill',{'fill-color':'#cee6bf'});
    add('park','fill',{'fill-color':'#cee6bf','fill-opacity':0.5});
    add('water','fill',{'fill-color':'#aad7ee'});
    add('waterway','line',{'line-color':'#aad7ee','line-width':2});
    add('building','fill',{'fill-color':'#dcdfe3','fill-outline-color':'#c2c7ce'},{minzoom:14});
    const road=byClass([['motorway','trunk'],1.45,['primary','secondary'],1.2,'tertiary',1,'service',0.48,'path',0.22],0.72);
    const width=n=>['interpolate',['exponential',1.55],['zoom'],
      10,['*',road,1+n],15,['*',road,5+n],20,['*',road,60+n]];
    const rail=['in',['get','class'],['literal',['rail','transit']]];
    for(const edge of [true,false]){
      add('transportation','line',{
        'line-width':width(edge?2:0),
        'line-color':edge?'#cfcbc2':byClass([['motorway','trunk'],'#ffbc65','primary','#ffdd86','secondary','#fff1b8','path','#fefbf7'],'#ffffff')
      },{id:edge?'border':'streets',filter:['!',rail],layout:{'line-cap':'round','line-join':'round'}});
    }
    add('transportation','line',{'line-color':'#9597a2','line-width':1.6,'line-dasharray':[4,2]},{filter:rail});
    const title=['coalesce',['get','name:zh-Hans'],['get','name:zh'],['get','name'],''];
    function names(source,minzoom,color,size,extra={},maxzoom=24) {
      add(source,'symbol',{'text-color':color,'text-halo-color':'white','text-halo-width':1.6},
        {minzoom,maxzoom,layout:{'text-field':title,'text-font':['Microsoft YaHei','sans-serif'],
          'text-size':size,'text-padding':4,...extra}});
    }
    names('poi',15,byClass([['railway','bus'],'#185a99','hospital','#a73c48'],'#485879'),13,{'text-max-width':9});
    names('water_name',11,'#156789',14);
    names('transportation_name',12,'#564936',14,{'symbol-placement':'line','text-rotation-alignment':'viewport-glyph','symbol-spacing':300});
    names('place',11,'#394a52',16,{},15);
    return {version:8,sources:{city:{type:'vector',url:'https://tiles.openfreemap.org/planet'}},layers};
  }
  async function vectorMap(){
    const lib=maplibregl;
    const m=new lib.Map({container:'picker',style:vectorStyle(),center:initial,zoom:15.6,
      minZoom:4,maxZoom:21,dragRotate:false,pitchWithRotate:false,touchPitch:false,
      attributionControl:{compact:true}});
    m.touchZoomRotate.disableRotation();
    m.addControl(new lib.NavigationControl({showCompass:false}),'top-left');
    m.addControl(new lib.ScaleControl());
    try {
      await ready(m,'sourcedata',e=>e.tile?.state==='loaded');
    } catch(e){m.remove();throw e;}
    m.on('click',e=>mapClick(e.lngLat.toArray()));
    return {
      zoom:()=>m.getZoom(),
      project:p=>m.project(p),
      fit:(a,b,all)=>m.fitBounds([a,b],{padding:all?22:{top:62,bottom:65,left:51,right:51},duration:0,maxZoom:18}),
      watch:fn=>{m.on('move',fn);m.on('resize',fn);},
      title:'中文矢量地图',center:()=>m.getCenter().toArray(),resize:()=>m.resize(),focus:p=>m.jumpTo({center:p}),
      pin(point,element,done){
        const mark=new lib.Marker({element,anchor:'bottom',draggable:true,subpixelPositioning:true}).setLngLat(point).addTo(m);
        mark.on('dragend',()=>done(mark.getLngLat().toArray()));
        return ()=>mark.remove();
      },
      name(point){
        const pos=m.project(point);
        const road=m.queryRenderedFeatures(pos,{layers:['transportation_name']})[0];
        const title=f=>f.properties['name:zh-Hans']||f.properties['name:zh']||f.properties.name;
        const hit=m.queryRenderedFeatures(pos,{layers:['poi']})[0];
        if(hit && title(hit)){
          const gap=distance(point,hit.geometry.coordinates);
          if(gap<120)return title(hit)+(gap<10?'':'附近');
        }
        let best, nearest=120;
        for(const f of m.querySourceFeatures('city',{sourceLayer:'poi'})){
          if(f.geometry.type!=='Point' || !title(f))continue;
          const d=distance(point,f.geometry.coordinates);
          if(d<nearest){best=title(f);nearest=d;}
        }
        if(best && nearest<10)return best;
        if(road && title(road))return title(road)+'附近';
        if(best)return best+'附近';
      }
    };
  }
  function ready(map,event,loaded=()=>true){
    return new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>reject(Error('底图加载超时')),12000);
      function complete(e){
        if(!loaded(e))return;
        clearTimeout(timer);map.off(event,complete);resolve();
      }
      map.on(event,complete);
    });
  }
  async function amapView(key){
    window._AMapSecurityConfig={serviceHost:location.origin+'/_AMapService'};
    await new Promise((resolve,reject)=>{
      const script=document.createElement('script');
      const timer=setTimeout(reject,10000);
      window.njMapReady=()=>{clearTimeout(timer);resolve();};
      script.onerror=()=>{clearTimeout(timer);reject();};
      script.src='https://webapi.amap.com/maps?v=2.0&plugin=AMap.Geocoder,AMap.ToolBar,AMap.Scale&callback=njMapReady&key='+encodeURIComponent(key);
      document.head.append(script);
    });
    const m=new AMap.Map('picker',{viewMode:'2D',center:toGCJ(initial),zoom:17,zooms:[4,20],
      resizeEnable:true,showIndoorMap:false,isHotspot:false});
    try{await ready(m,'complete');}catch(e){m.destroy();throw e;}
    m.addControl(new AMap.ToolBar());m.addControl(new AMap.Scale());
    const pair=p=>[p.getLng(),p.getLat()];
    m.on('click',e=>mapClick(pair(e.lnglat)));
    const coder=new AMap.Geocoder({radius:100,extensions:'all'});
    return {
      zoom:()=>m.getZoom(),
      project:p=>m.lngLatToContainer(new AMap.LngLat(...p)),
      fit:(a,b,all)=>m.setBounds(new AMap.Bounds(a,b),true,all?[20,20,20,20]:[62,65,51,51]),
      watch:fn=>['mapmove','zoomchange','resize','moveend'].forEach(event=>m.on(event,fn)),
      title:'高德地图',amap:true,center:()=>pair(m.getCenter()),resize:()=>m.resize?.(),focus:p=>m.setCenter(p,true),
      pin(point,element,done){
        const mark=new AMap.Marker({position:point,content:element,anchor:'bottom-center',
          offset:new AMap.Pixel(0,0),draggable:true,raiseOnDrag:false});
        m.add(mark);mark.on('dragend',()=>done(pair(mark.getPosition())));
        return ()=>m.remove(mark);
      },
      name(point){
        return new Promise(resolve=>{
          const timeout=setTimeout(resolve,6500);
          coder.getAddress(point,(status,result)=>{
            clearTimeout(timeout);
            const address=result?.regeocode;
            const poi=address?.pois?.[0];
            if(status!=='complete')resolve();
            else if(poi?.name && Number(poi.distance)<20)resolve(poi.name);
            else resolve(address?.formattedAddress?.replace(/^江苏省南京市/,''));
          });
        });
      }
    };
  }
  function rasterMap(){
    const flip=([x,y])=>[y,x];
    const m=L.map('picker',{minZoom:4,maxZoom:19}).setView(flip(initial),17);
    L.control.scale({imperial:false}).addTo(m);
    const tiles=L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{
      maxZoom:19,attribution:'© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>'
    }).addTo(m);
    const offline=L.layerGroup();
    network.then(data=>{
      L.polyline(data.tracks,{weight:2,color:'#698e81',interactive:false}).addTo(offline);
    });
    tiles.on('tileerror',()=>{id('tile-note').hidden=false;offline.addTo(m);});
    tiles.on('tileload',()=>{id('tile-note').hidden=true;offline.remove();});
    const pair=p=>[p.lng,p.lat];
    m.on('click',e=>mapClick(pair(e.latlng)));
    return {
      zoom:()=>m.getZoom(),
      project:p=>m.latLngToContainerPoint(flip(p)),
      fit:(a,b,all)=>m.fitBounds([flip(a),flip(b)],{padding:all?[20,20]:[51,65],maxZoom:18,animate:false}),
      watch:fn=>m.on('move resize zoomend',fn),
      title:'OpenStreetMap 街道图',center:()=>pair(m.getCenter()),resize:()=>m.invalidateSize(),focus:p=>m.panTo(flip(p)),
      pin(point,element,done){
        const mark=L.marker(flip(point),{draggable:true,icon:L.divIcon({html:element,className:'',iconSize:[32,44],iconAnchor:[16,44]})}).addTo(m);
        mark.on('dragend',()=>done(pair(mark.getLatLng())));
        return ()=>mark.remove();
      }
    };
  }
  async function start(){
    const status=id('map-source');
    let prefix='';
    const config=await fetch('/api/map/config',{signal:AbortSignal.timeout(3000)}).then(r=>r.json()).catch(()=>({}));
    if(config.jsKey){
      try{view=await amapView(config.jsKey);}
      catch{prefix='高德加载失败 · ';}
    }
    if(!view){
      try{view=await vectorMap();}
      catch{view=rasterMap();}
    }
    status.textContent=prefix+view.title;
    await regionMap.start(view,toGCJ);
    id('center-pick').disabled=false;
    view.watch(()=>{regionMap.paint();routeLayer.paint();});
    new ResizeObserver(()=>{
      view.resize();
      if(browsing)routeLayer.refit();
    }).observe(id('picker'));
    if(currentRoute)drawRoute();
    const {places}=await network;
    if(currentRoute)return;
    for(const k of keys){
      const p=places.find(row=>row[0]===fields[k].value);
      if(!p||picks[k])continue;
      const wgs=[p[2],p[1]],point=view.amap?toGCJ(wgs):wgs;
      setPin(k,point);
    }
  }
  function drawRoute(){
    panel.classList.remove('all-cities');
    const {route,crs}=currentRoute;
    const local=crs!=='GCJ02';
    const convert=local && view.amap ? toGCJ : !local && !view.amap ? toWGS : p=>p;
    const ends=routeLayer.show(view,route,convert,local);
    const readOnly=!!document.querySelector('.search-panel.is-leg');
    ends.forEach((point,i)=>setPin(keys[i],readOnly?point:picks[keys[i]]?.point || point));
    if(!ends.length)return;
    browsing=true;lastPick=null;
    panel.classList.add('browsing');
    for(const k of keys)id('pick-'+k).setAttribute('aria-pressed','false');
    id('map-hint').textContent='拖动图钉可调整位置。';
  }
  start();
  return {
    show(route,crs){
      currentRoute={route,crs};
      if(view)drawRoute();
    },
    clear(){
      currentRoute=null;
      routeLayer.clear();
      if(browsing)choose(role);
    },
    applyJourney(query){
      ++seq;clearTimeout(suggestTimer);lastPick=null;
      for(const k of keys){
        if(picks[k] && query[k].startsWith('wgs:') && this.value(k,false)===query[k])continue;
        delete picks[k];setPin(k,null);
        const value=query[k+'Label']||query[k];
        fields[k].value=value;
        if(value!==query[k])stopIds.set(value,query[k]);
      }
    },
    swap(){
      [fields.origin.value,fields.destination.value]=[fields.destination.value,fields.origin.value];
      [picks.origin,picks.destination]=[picks.destination,picks.origin];
      const from=pins.origin?.point, to=pins.destination?.point;
      setPin('origin',to);
      setPin('destination',from);
      for(const k of keys){
        if(picks[k] && /^地图所选(起点|终点)$/.test(fields[k].value))
          fields[k].value='地图所选'+caption(k);
      }
      choose(fields.origin.value && !fields.destination.value?'destination':'origin');
    },
    picked:k=>!!picks[k] && !document.querySelector('.search-panel.is-leg'),
    restorePicks(){
      for(const key of keys)setPin(key,picks[key]?.point);
    },
    localStop:k=>!picks[k] && stopIds.has(fields[k].value.trim()),
    cityOf(k) {
      return picks[k] ? regionMap.city(picks[k].wgs)
        : fields[k].value.match(/^(南京|扬州|镇江|常州|滁州|马鞍山|宣城)/)?.[1] || '南京';
    },
    value(k,cityLive){
      const pick=picks[k];
      if(!pick){
        const name=fields[k].value.trim();
        return stopIds.get(name) || name;
      }
      const coord=cityLive?(view.amap?pick.point:toGCJ(pick.wgs)):pick.wgs;
      return (cityLive?'':'wgs:')+coord.map(v=>v.toFixed(6)).join(',');
    }
  };
})();