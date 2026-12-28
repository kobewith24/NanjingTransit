const form = document.querySelector('#form');
const select = id => document.getElementById(id);
const time = value => new Date(value).toLocaleTimeString('zh-CN', {timeZone:'Asia/Shanghai',hour:'2-digit',minute:'2-digit',hour12:false});

function localDay(value) {
  return Math.floor((new Date(value).getTime()+28800000)/86400000);
}
function journeyTime(value,reference) {
  const days=localDay(value)-localDay(reference);
  return (days===1?'次日 ':days>1?days+' 天后 ':'')+time(value);
}
function isNight(value) {
  const hour=new Date(Date.parse(value)+28800000).getUTCHours();
  return hour>=21 || hour<6;
}
let cityRouting = false, demo = false, refreshFailed = false;
let active;
let refreshTimer;
let liveSubmitted=false;
function scheduleRefresh() {
  clearTimeout(refreshTimer);
  if (document.hidden || !liveSubmitted || !select('refresh').checked || form.elements.mode.value!=='live') return;
  refreshTimer=setTimeout(()=>{if(form.checkValidity()) plan(true);},60000);
}
document.addEventListener('visibilitychange',scheduleRefresh);
select('refresh').addEventListener('change',scheduleRefresh);
function element(tag, text, cls) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (cls) node.className = cls;
  return node;
}
dateFields.mount(form.elements.departure,'选择出发时间');
if(form.elements.arriveBy)dateFields.mount(form.elements.arriveBy,'选择最晚到达时间');
function optionsChanged() {
  const predictive=form.elements.mode.value==='forecast';
  select('depart-control').hidden=!predictive;
  form.elements.departure.required=predictive;
  form.elements.departure.disabled=!predictive;
  select('refresh-control').hidden=predictive;
  if (predictive && !form.elements.departure.value) {
    const tomorrow=new Date(Date.now()+86400000+8*3600000);
    form.elements.departure.value=tomorrow.toISOString().slice(0,10)+'T08:00';
  }
  dateFields.sync(form.elements.departure);
  const acceptsRail=form.elements.rail.value==='auto';
  const allowTaxi=form.elements.taxi.value!=='off';
  select('route-taxi-help').textContent=allowTaxi?'步行超限时考虑':'仅限往返车站';
  const ground=allowTaxi?'已排除国铁，可打车接驳城际客车。':'仅比较公交、地铁、步行与城际客车。';
  select('availability').textContent=demo ? (acceptsRail
    ? '历史演示 · 固定使用归档班次，不能作为当前出行依据。'
    : '历史演示 · '+ground) :
    refreshFailed ? '班表更新失败，继续使用上次可用数据。' :
    !acceptsRail ? ground :
    predictive ? '按日期查询 12306 时刻，余票请另核实。' :
    cityRouting ? '使用当前公交预报和高德候选路线。' : '公交按到站预报，跨市可查 12306 列车时刻。';
}
const tabs=select('route-tabs');
const cards=select('cards');
let chosen;
function taxiSide(fare) {
  return fare.toStation && fare.fromStation?'两端打车':fare.toStation?'打车到站':'出站打车';
}
function taxiPrice(fare) { return '约 ¥'+fare.lowYuan+'–'+fare.highYuan; }
function taxiDetails(fare) {
  const box=element('div',undefined,'cab-details');
  const details=element('div',undefined,'cab-parts');
  for(const text of [fare.rides+' 次 · '+distance(fare.meters),'等车约 '+Math.round(fare.waitSeconds/60)+' 分钟',
      '车程约 '+Math.max(1,Math.round(fare.rideSeconds/60))+' 分钟'])details.append(element('span',text));
  const note=element('small','按本地道路估时，预算不含过路费或临时加价。请自行确认上下车点及实际车价。');
  const basis=element('a','估算说明');basis.href='/data-sources.html#taxi';basis.target='_blank';basis.rel='noopener';
  note.append(' ',basis);
  box.append(element('strong',taxiSide(fare)+' · 预算'+taxiPrice(fare)),details,note);
  return box;
}
const minutes=route=>Math.max(1,Math.round(route.seconds/60));
const distance=m=>m<1000 ? m+' 米' : (m/1000).toFixed(1)+' 公里';
function reveal(node,block){
  const behavior=matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth';
  node.scrollIntoView({block,behavior});
}
const side=select('itinerary'),pane=select('side-scroll');
let tabTimer, pinned=false, suppressUntil=0;
function hideSide(){
  clearTimeout(tabTimer);
  side.hidden=true;
  pinned=false;
  suppressUntil=performance.now()+220;
  select('to-detail').setAttribute('aria-expanded','false');
}
function showSide(pin=false,basis=false){
  if(!basis&&!cards.children.length)return;
  if(pin)pinned=true;
  if(side.hidden || basis){
    side.hidden=false;
    select('to-detail').setAttribute('aria-expanded','true');
    select('basis').open=basis;
    pane.scrollTop=basis?select('basis').offsetTop-pane.offsetTop:0;
  }
}
select('to-detail').onclick=()=>{showSide(true);select('close-side').focus({preventScroll:true})};
select('evidence').onclick=()=>showSide(true,true);
select('close-side').onclick=()=>{
  if(document.querySelector('.search-panel.is-leg') && matchMedia('(min-width:881px)').matches
      && !select('map-panel').classList.contains('expanded')){
    select('back-to-ticket').click();
    return;
  }
  hideSide();
  (select('to-detail').hidden?select('evidence'):select('to-detail')).focus({preventScroll:true});
};
document.addEventListener('keydown',e=>{
  if(e.key==='Escape'&&!side.hidden){e.stopPropagation();select('close-side').click()}
},true);
form.addEventListener('pointerleave',()=>{if(!pinned&&!side.contains(document.activeElement))hideSide()});
document.addEventListener('pointerdown',e=>{
  if(document.querySelector('.search-panel.is-leg') && matchMedia('(min-width:881px)').matches)return;
  if(!side.hidden&&!side.contains(e.target)&&!tabs.contains(e.target))hideSide();
});
document.addEventListener('route-hover',()=>{if(performance.now()>suppressUntil)showSide()});
function busy(on){
  select('submit').disabled=on;
  select('submit').textContent=on?'查询中…':'查询路线';
  cards.setAttribute('aria-busy',String(on));
}
function resetResults(){
  clearRoutes();
  select('morning').hidden=true;
  select('morning').disabled=false;
  select('morning').onclick=null;
  select('decision').hidden=select('context').hidden=select('query-error').hidden=true;
  select('notes').replaceChildren();
  select('stamp').textContent='';
}
function clearRoutes(){
  hideSide();select('evidence').hidden=true;
  cards.replaceChildren();
  tabs.replaceChildren();
  select('to-detail').hidden=tabs.hidden=true;
  chosen=null;
  mapPicker.clear();
}
const signature=route=>JSON.stringify(route.steps.map(s=>[s.mode,s.line,s.direction,s.from,s.to]));
function renderRoutes(data,previous,reference){
  if(!data.routes.length)return;
  function activate(index,open=true){
    const route=data.routes[index];
    chosen=signature(route);
    for(let j=0;j<data.routes.length;j++){
      cards.children[j].classList.toggle('selected',j===index);
      tabs.children[j].setAttribute('aria-pressed',String(j===index));
      if(open)cards.children[j].open=j===index;
    }
    select('to-detail').textContent='方案 '+(index+1)+' 详情';
    pane.scrollTop=0;select('basis').open=false;
    mapPicker.show(route,data.crs);
  }
  select('to-detail').hidden=tabs.hidden=false;
  data.routes.forEach((route,index)=>{
    const tab=element('button');
    const hasTicket = route.steps.some(step => step.coachConnection);
    const train = route.steps.find(step => step.railConnection)?.railConnection;
    const ticket = train ? ' · '+train.trainNumber : hasTicket ? ' · 客车' : '';
    if(train)tab.classList.add('train-tab');
    const arrival = journeyTime(data.mode === 'forecast'
      ? Math.round(Date.parse(route.arrival) / 60000) * 60000 : route.arrival,reference);
    const changes = route.transfers ? '换乘' + route.transfers + '次' : '直达';
    const label = route.steps.every(step => step.mode === 'WALK') ? '步行' : changes;
    if(route.taxi)tab.classList.add('taxi-tab');
    tab.append(element('b', arrival + ' 到'), element('small', (route.taxi?taxiSide(route.taxi):label) + ticket));
    tab.setAttribute('aria-label','方案 '+(index+1)+'，'+arrival+' 到达，约 '+minutes(route)+' 分钟，'+label+ticket+(route.taxi?'，'+taxiSide(route.taxi)+'，打车'+taxiPrice(route.taxi):'')+(hasTicket || train?'，需购票':''));
    tab.type='button';
    tab.setAttribute('aria-controls','itinerary');
    function preview(pin){
      if(tab.getAttribute('aria-pressed')!=='true')activate(index);
      showSide(pin);
    }
    tab.addEventListener('pointerenter',e=>{
      if(!pinned&&e.pointerType==='mouse')tabTimer=setTimeout(()=>preview(false),140);
    });
    tab.addEventListener('pointerleave',()=>clearTimeout(tabTimer));
    tab.addEventListener('click',()=>preview(true));
    tabs.append(tab);
    const card=showRoute(route,index,data,reference,step=>{
      if(matchMedia('(max-width:880px)').matches) hideSide();
      routeLayer.fit(step);
      select('overview').focus({preventScroll:true});
      reveal(select('map-panel'),'center');
    });
    card.addEventListener('click',e=>{
      if(!e.target.closest('button') && !card.classList.contains('selected'))activate(index,false);
    });
    const locate=element('button','在地图上查看','see-map');
    locate.type='button';
    locate.addEventListener('click',()=>{
      activate(index);
      tab.focus({preventScroll:true});
      reveal(select('map-panel'),'center');
    });
    card.querySelector('.detail-bar').append(locate);
    cards.append(card);
  });
  activate(Math.max(0,data.routes.findIndex(route=>signature(route)===previous)));
}
function railTicket(step,clock) {
  const info=step.railConnection;
  const ticket=element('div',undefined,'rail-ticket');
  const main=element('div',undefined,'rail-stops');
  main.append(element('b',step.from+' '+clock(step.board)),
    element('span',info.trainNumber),element('b',clock(step.end)+' '+step.to));
  const spare=Math.floor(info.spareSeconds/60);
  const note=element('small',(info.online?'12306 在线时刻':info.source===''?'票面估算':'归档时刻')+' · 预留进站 '+info.entrySeconds/60+' 分钟后余 '+spare+' 分钟');
  if(spare<5)note.classList.add('tight');
  const controls=element('div',undefined,'rail-actions');
  const toggle=element('button','当日班次');
  toggle.type='button';
  toggle.setAttribute('aria-expanded','false');
  const check=element('a','去 12306 核对余票 ↗');
  check.href=info.ticketUrl;
  check.target='_blank';
  check.rel='noopener noreferrer';
  controls.append(toggle,check);
  const panel=element('div',undefined,'train-times');
  panel.hidden=true;
  let pending=null;
  toggle.onclick=async()=>{
    panel.hidden=!panel.hidden;
    toggle.textContent=panel.hidden?'当日班次':'收起班次';
    toggle.setAttribute('aria-expanded',String(!panel.hidden));
    pending?.abort();
    if(panel.hidden)return;
    const controller=new AbortController();
    pending=controller;
    const timeout=setTimeout(()=>controller.abort(),10000);
    panel.textContent='正在查询 '+info.travelDate+' 的同站车次…';
    try {
      const query=new URLSearchParams({origin:info.fromCode,destination:info.toCode,date:info.travelDate});
      const response=await fetch('/api/rail/trains?'+query,{signal:controller.signal});
      const data=await response.json();
      if(!response.ok)throw Error('查询失败');
      if(pending!==controller || !panel.isConnected)return;
      if(!data.trains.length){
        panel.textContent=data.notes.join(' ') || '未查到该站对的直达班次。';
        return;
      }
      const source=data.source==='online'?'12306 · '+time(data.checkedAt)+' 查询':'归档 · '+data.snapshotDate+' 采集';
      panel.replaceChildren(element('small',data.date+' · '+source+' · 不含余票'));
      const scroll=element('div',undefined,'train-scroll');
      scroll.tabIndex=0;
      const table=element('table');
      table.setAttribute('aria-label',step.from+'至'+step.to+'当日车次');
      const head=table.createTHead().insertRow();
      for(const label of ['车次',step.from+'发',step.to+'到','历时'])head.append(element('th',label));
      const body=table.createTBody();
      let current;
      for(const train of data.trains){
        const row=body.insertRow();
        if(train.trainNumber===info.trainNumber){current=row;row.className='current';row.setAttribute('aria-current','true');}
        const next=train.arrival.slice(0,10)===data.date?'':'次日 ';
        for(const value of [train.trainNumber,train.departure.slice(11,16),next+train.arrival.slice(11,16),train.durationMinutes+' 分'])
          row.append(element('td',value));
      }
      scroll.append(table);
      panel.append(scroll);
      if(current)scroll.scrollTop=Math.max(0,current.offsetTop-65);
      else panel.append(element('small','当前时刻表已变动，请重新查询路线。'));
    } catch {
      if(pending===controller && !panel.hidden)panel.textContent='未能取得最新时刻，请在铁路 12306 核对。';
    } finally {clearTimeout(timeout);}
  };
  ticket.append(main,note,controls,panel);
  return ticket;
}

function showRoute(route, index, {crs,mode},reference,focusWalk) {
  // Forecast times and durations use the same rounding. Keep live boarding times in their actual minute.
  const clock=value=>journeyTime(mode==='forecast'?Math.round(Date.parse(value)/60000)*60000:value,reference);
  const card = element('details',undefined,'card'); card.open = index === 0;
  const summary = element('summary');
  const timing=element('h3');
  timing.append(element('b','方案 '+(index+1),'plan-number'),'约 ',element('strong',minutes(route)), ' 分钟',
    element('span',clock(route.arrival)+' 到达'));
  summary.append(timing);
  const modes = element('div',undefined,'summary-line');
  const steps=route.steps.filter(s=>!(s.mode==='WALK' && s.board===s.end && s.meters===0 && s.from===s.to));
  const internal=s=>s.mode==='WALK' && !s.meters && s.waitSeconds===0 && s.from===s.to;
  for (const step of steps) {
    if(internal(step)||step.mode==='WALK'&&steps.some(s=>s.mode!=='WALK'))continue;
    const sequence=element('span',undefined,'sequence');
    if(modes.childNodes.length)sequence.append(element('span','›','next-leg'));
    const pill=element('span',step.line,'pill route-swatch '+(step.mode==='WALK'?'dashed':step.mode==='BUS'?'bus-mark':''));
    pill.style.setProperty('--stroke',routeLayer.colour(step));
    sequence.append(pill);modes.append(sequence);
  }
  const transfer=route.transfers?'换乘 '+route.transfers+' 次':steps.some(s=>s.mode!=='WALK')?'无需换乘':'全程步行';
  summary.append(modes,element('p',transfer+(route.walkMeters?'　·　步行 '+distance(route.walkMeters):''),'meta'));
  if(route.taxi)summary.append(element('p','打车预算'+taxiPrice(route.taxi),'taxi-amount'));
  if (steps.some(step => step.rideSource.includes('首末班待核实'))) {
    summary.append(element('p', '部分公交首末班待核实，早晚出行请确认运营时间。', 'meta'));
  }
  if(route.overnightWaitSeconds>0)
    summary.append(element('p','途中跨夜候车约 '+Math.round(route.overnightWaitSeconds/60)+' 分钟，可另查清晨出发。','meta'));
  const trainStep=steps.find(s=>s.railConnection);
  card.append(summary);
  if(trainStep)card.append(railTicket(trainStep,clock));
  if(route.taxi)card.append(taxiDetails(route.taxi));
  const totals={WALK:0,COACH:0,RAIL:0,BUS:0,METRO:0,TAXI:0,pickup:0,wait:0,change:0,exit:0};
  for(const s of route.steps){
    totals[s.mode==='TAXI'?'pickup':'wait']+=s.waitSeconds;
    totals[s.line==='国铁出站'?'exit':s.coachConnection?'COACH':internal(s)?'change':s.mode]+=(Date.parse(s.end)-Date.parse(s.board))/1000;
  }
  const durations=Object.entries({WALK:'步行',change:'换乘',wait:trainStep?'进站及候车':'候车',RAIL:'铁路乘行',exit:'国铁出站',COACH:'城际客运',BUS:'公交乘行',METRO:'地铁乘行',pickup:'等候上车',TAXI:'打车乘行'})
    .filter(([k])=>totals[k]>0).map(([k,name])=>name+' '+(totals[k]/60).toFixed(1));
  const breakdown=element('p',undefined,'breakdown');
  for(const item of durations) breakdown.append(element('span',item+' 分钟'));
  const detailBar=element('div',undefined,'detail-bar');
  detailBar.append(breakdown);
  const list = element('ol',undefined,'details');
  function endpoint(text,k,mode) {
    const node=element('span',text);
    if(k) node.className=k;
    if(k && mode==='WALK' && mapPicker.picked(k)){
      node.textContent=form.elements[k].value;
      node.dataset.endpoint=k;
    }
    return node;
  }
  for (const [i,step] of steps.entries()) {
    const row=element('li');
    const heading=element('div',undefined,'leg-title');
    const walk=step.mode==='WALK';
    const via=walk && i>0 && i<steps.length-1;
    let title=step.line;
    if(via && step.line!=='国铁出站') title=internal(step)?(steps[i-1].mode==='METRO' && steps[i+1].mode==='METRO'?'站内换乘':'同站换乘'):'步行换乘';
    heading.append(element('b',title));
    if(walk && step.meters){
      heading.append(element('span',distance(step.meters)));
      if(step.shape.length>=2){
        const focus=element('button','放大此段','focus-walk');
        focus.type='button';
        focus.onclick=()=>focusWalk(step);
        heading.append(focus);
      }
    }
    if(step.mode==='TAXI')heading.append(element('span',distance(step.meters)));
    else if(step.direction)heading.append(element('span','往 '+step.direction));
    if(crs==='WGS84' && step.metroStopCount)
      heading.append(element('span',step.metroStopCount+' 站'));
    row.style.setProperty('--leg',routeLayer.colour(step));
    row.append(heading);
    const from=endpoint(step.from,i===0?'origin':null,step.mode);
    const to=endpoint(step.to,i===steps.length-1?'destination':null,step.mode);
    if(walk && from.textContent===to.textContent && !from.dataset.endpoint && !to.dataset.endpoint)
      row.append(i===steps.length-1?to:from);
    else row.append(from,' → ',to);
    const interval=clock(step.board)+'–'+clock(step.end);
    if(walk){
      for(const portal of step.portals){
        const access=portal.estimatedMeters>0;
        const text=access
          ? portal.action+' · '+portal.name+' · 内部步行约 '+portal.estimatedMeters+' 米，已计入。出入口请按现场指引。'
          : portal.name+' '+portal.action+(crs==='WGS84'?' · 站内距离估算':'');
        row.append(element('small',text));
      }
      if(!step.portals.length && crs==='WGS84' && step.meters &&
         (steps[i-1]?.mode==='METRO' || steps[i+1]?.mode==='METRO'))
        row.append(element('small','出入口资料缺失，按站点位置接入路网。'));
      row.append(element('small',interval+'　·　约 '+((Date.parse(step.end)-Date.parse(step.board))/60000).toFixed(1)+' 分钟'));
    }else{
      const waitLabel=step.railConnection?' 乘车　·　进站及候车约 ':step.mode==='TAXI'?' 乘车　·　等车约 ':' 乘车　·　候车约 ';
      row.append(element('small',interval+waitLabel+(step.waitSeconds/60).toFixed(1)+' 分钟'),
        element('small',step.waitSource+' · '+step.rideSource));
    }
    if(step.railConnection) {
      const rail=step.railConnection;
      const next=rail.followingDeparture?'同站下一班 '+rail.followingDeparture:'当日表中最后一班';
      const hint=element('p',next+' · 另购车票，开行情况以铁路 12306 为准。','coach-margin');
      row.append(hint);
    }
    const connection = step.coachConnection;
    if (connection) {
      const spare = Math.floor(connection.spareSeconds / 60);
      const following = connection.followingDeparture
        ? '同方向下一班 ' + connection.followingDeparture : '当日表中最后一班';
      const hint = element('p', '预留进站 10 分钟后余 ' + spare + ' 分钟 · ' + following, 'coach-margin');
      if (spare < 5) hint.classList.add('tight');
      const source = element('a', connection.referenceOnly ? '查看机场参考表' : '核对当日车票');
      source.href = connection.source;
      source.target = '_blank';
      source.rel = 'noopener noreferrer';
      hint.append('　', source);
      row.append(hint);
    }
    list.append(row);
  }
  card.append(detailBar,list); return card;
}
function displayResult(data,reference,previous=null,keepSide=false,offset=0,morning=false) {
    resetResults();
    select('stamp').textContent=(data.mode==='live'?'查询时刻 ':'预测出发 ')+new Date(data.asOf).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit',hour12:false});
    select('status').textContent=data.routes.length?'':data.notes.find(n=>n.includes('可达站点')||n.includes('未找到通路'))||'当前班表和搜索范围内未找到满足全部条件的路线。';
    if(data.dayLabel){
      select('context').hidden=false;
      select('context').textContent=data.dayLabel+'　'+(data.dayLabel.includes('假期')?'假期缺样时借用周末路况。':'')+'候车按班距、站点记录或默认值估算，未计拥挤排队。';
    }
    liveSubmitted=data.mode==='live' && !morning;
    scheduleRefresh();
    if(data.decision && data.mode==='live') {
      const d=data.decision;
      const precise = stamp => new Date(stamp).toLocaleTimeString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false});
      select('decision').textContent=(data.mode==='forecast'?'按预测耗时，':'按当前耗时，')+d.line+'在 '+precise(d.latestBoard)+' 前从'+d.station+'出发，可与'+d.alternate+'方案一样早或更早到达。'+d.source+'上车时刻 '+precise(d.expectedBoard)+'。';
      select('decision').hidden=false;
    }
    if(data.decision && data.mode==='forecast'){
      const d=data.decision;
      const delta=(Date.parse(d.expectedBoard)-Date.parse(d.latestBoard))/60000;
      select('context').textContent+=' '+d.line+'方案与'+d.alternate+'方案'+
        (Math.abs(delta)<1?'相差不到 1 分钟。':'相比，预计'+(delta>0?'慢':'快')+'约 '+Math.round(Math.abs(delta))+' 分钟。');
    }
    renderRoutes(data,previous,reference);
    if(keepSide&&chosen===previous){showSide(true);pane.scrollTop=offset}
    select('evidence').hidden=false;
    const calendarGap = data.notes.find(note => note.includes('暂缺城际客运售票班表'));
    const railGap = data.notes.find(n=>n.includes('超出国铁常规预售期') || n.includes('暂缺该方向的铁路时刻') || n.includes('未返回可匹配的直达') || n.includes('当日已无可赶上的国铁班次'));
    const train = data.routes[0]?.steps.find(s=>s.railConnection);
    if(railGap) {
      select('status').textContent=railGap+(data.routes.length?' 已比较其他交通方式。':'');
    } else if(train) {
      select('status').textContent=train.line+' · '+(train.railConnection.online?'12306 在线时刻':train.railConnection.source===''?'票面估算':'归档时刻')+
        (document.querySelector('.search-panel.is-leg')?'，请核对开行和检票要求。':'，需另购票，余票待核实。');
    } else if (calendarGap && !data.notes.some(note => note.includes('可达站点'))) {
      select('status').textContent = data.routes.length
        ? '该日缺少城际客车售票班表，已比较其余可用方案。'
        : '该日缺少城际客车售票班表，当前条件下也未找到其他接驳。';
    } else if (data.routes.length) {
      select('status').textContent = '悬停查看路线，点击固定方案。';
    }
    if(data.routes[0]?.taxi) {
      const fare=data.routes[0].taxi;
      select('status').textContent=taxiSide(fare)+' · 预算'+taxiPrice(fare)+'，车票另计。'+(train?(train.railConnection.online?'12306 在线时刻，请核对余票。':'请核对实际开行和余票。'):'');
    } else if(!data.routes.some(r=>r.taxi) && data.routes.length && data.notes.some(n=>n.includes('打车'))) {
      const notice=data.notes.find(n=>n.includes('打车')&&!n.includes('按本地道路估算'));
      select('status').textContent=notice||'按所选排序，公共交通更合适。';
    }
    for(const note of data.notes) select('notes').append(element('li',note));
    if(morning) {
      select('stamp').textContent='清晨出发 '+journeyTime(data.asOf,reference);
      select('status').textContent=data.routes.length
        ? '可留在起点至 '+journeyTime(data.asOf,reference)+'，行程耗时从离开起点算起。'
        : '清晨搜索时段内也没有找到符合条件的路线。';
    } else if(!data.routes.length && !railGap && isNight(reference)) {
      select('status').textContent='当前时段未找到可核实的路线。';
    }
}
async function plan(refresh=false) {
  busy(true);
  liveSubmitted=false;
  clearTimeout(refreshTimer);
  active?.abort(); const request = new AbortController(); active=request;
  if(!refresh){
    resetResults();
    select('status').textContent='正在查询路线与班次…';
  }
  try {
    const params = new URLSearchParams(new FormData(form));
    if(select('need-rail')?.checked)params.set('rail','only');
    for(const k of ['arriveBy','maxTransfers'])if(!params.get(k))params.delete(k);
    const cityLive=cityRouting && form.elements.mode.value==='live' &&
      !mapPicker.localStop('origin') && !mapPicker.localStop('destination') && mapPicker.cityOf('origin')===mapPicker.cityOf('destination');
    for(const k of ['origin','destination']) params.set(k,mapPicker.value(k,cityLive));
    const response = await fetch('/api/routes?'+params,{signal:request.signal});
    const data = await response.json();
    if(request.signal.aborted)return;
    if (!response.ok) throw Error(data.message || '查询失败，请检查输入或稍后重试。');
    const previous=refresh?chosen:null, keepSide=refresh&&!side.hidden&&pinned,offset=pane.scrollTop;
    const reference=data.asOf;
    displayResult(data,reference,previous,keepSide,offset);
    const noConnection=!data.routes.length && !data.notes.some(n=>n.includes('可达站点'));
    const overnight=data.routes.some(r=>r.overnightWaitSeconds>0);
    if (!params.has('arriveBy') && (isNight(reference) || noConnection || overnight)) {
      const button=select('morning');
      let dawn=null, showingMorning=false;
      const dawnParams = new URLSearchParams(params);
      dawnParams.set('mode','morning');
      dawnParams.set('departure',new Date(Date.parse(reference)+28800000).toISOString().slice(0,19));
      for(const k of ['origin','destination']) dawnParams.set(k,mapPicker.value(k,false));
      function offerMorning() {
        button.onclick=()=>toggleMorning();
        button.hidden=false;
        button.textContent=showingMorning?'返回原时段':'查看清晨出发方案';
      }
      async function toggleMorning(automatic=false) {
        clearTimeout(refreshTimer);
        button.disabled=true;
        if (!showingMorning && !dawn) select('status').textContent='正在核对清晨的班次和换乘…';
        try {
          if (!showingMorning && !dawn) {
            const response=await fetch('/api/routes?'+dawnParams,{signal:request.signal});
            const result=await response.json();
            if (!response.ok) throw Error(result.message || '清晨方案查询失败');
            dawn=result;
          }
          if(request.signal.aborted)return;
          if (automatic && data.routes.length && (!dawn.routes.length ||
              Date.parse(dawn.routes[0].arrival)>Math.min(...data.routes.map(r=>Date.parse(r.arrival))))) {
            select('status').textContent=dawn.routes.length
              ? '当前方案途中要跨夜候车。清晨 '+time(dawn.asOf)+' 出发，预计 '+journeyTime(dawn.routes[0].arrival,reference)+' 到达。'
              : '当前方案途中要跨夜候车，清晨也未查到其他接续。';
            scheduleRefresh();
            return;
          }
          showingMorning=!showingMorning;
          displayResult(showingMorning?dawn:data,reference,null,false,0,showingMorning);
          if(showingMorning && !data.routes.length && dawn.routes.length)
            select('status').textContent='当前时段未找到可核实的路线。'+select('status').textContent;
          offerMorning();
        } catch(error) {
          if (!request.signal.aborted) {
            select('status').textContent='清晨方案查询失败，可重试。';
            scheduleRefresh();
          }
        } finally {if(!request.signal.aborted)button.disabled=false;}
      }
      offerMorning();
      if ((isNight(reference) && noConnection) ||
          (overnight && data.routes.every(r=>r.overnightWaitSeconds>0))) await toggleMorning(true);
    }
  } catch(e) {
    if(request.signal.aborted)return;
    const message=refresh?'刷新失败，仍显示上次结果。':e instanceof TypeError?'查询失败，请检查网络后重试。':e.message;
    select('status').textContent=message;
    select('query-error').hidden=false;
    select('query-error').textContent=message;
    if(refresh){liveSubmitted=true;scheduleRefresh();}
  } finally {
    if(active===request)busy(false);
  }
}
form.addEventListener('submit',e=>{e.preventDefault();plan();select("map-panel").scrollIntoView({block:"nearest"});});
form.addEventListener('change',e=>{
  if(['rail','taxi'].includes(e.target.name))optionsChanged();
  if(e.target.name==='mode') {optionsChanged();plan();}
  else if((['departure','preference','maxWalk','rail','taxi','arriveBy','maxTransfers'].includes(e.target.name)
          || e.target.id==='need-rail') && form.checkValidity())plan();
});
function invalidate(){
  liveSubmitted=false;
  clearTimeout(refreshTimer);
  active?.abort();
  busy(false);
  resetResults();
  select('status').textContent='行程已更改，可重新查询。';
}
form.addEventListener('input',e=>{
  if(['origin','destination','departure','arriveBy','maxTransfers'].includes(e.target.name))invalidate();
});
select('swap').onclick=()=>{
  const replan=!!chosen || select('submit').disabled;
  invalidate();
  mapPicker.swap();
  if(replan && form.checkValidity())plan();
};
// The desktop replay uses a frozen clock. It must not send a "live" query
// to the archive server. Android already provides its own in-app exit.
function showReplayMode(){
  form.querySelector('.modes').hidden=true;
  if(select('phone-example'))return;
  const bar=select('archive-mode'),leave=select('archive-exit'),help=select('archive-help');
  bar.hidden=false;
  leave.onclick=async()=>{
    help.hidden=true;
    const url='http://127.0.0.1:8765/';
    leave.disabled=true;
    try{
      const response=await fetch(url+'api/status',{cache:'no-store',credentials:'omit',
          referrerPolicy:'no-referrer',signal:AbortSignal.timeout(2500)});
      if(!response.ok)throw Error();
      const state=await response.json();
      if(state.demo!==false||state.city!=='南京'||state.status!=='UP'||!state.rail)throw Error();
      location.replace(url);
    }catch{
      help.hidden=false;
    }finally{leave.disabled=false}
  };
}

// Initialize synchronously before status returns. In particular a restored
// form must not bring back an old prediction or a disabled live input.
form.elements.mode.value='live';
form.elements.taxi.value='off';
form.querySelector('[name=mode][value=live]').disabled=false;
optionsChanged();
fetch('/api/status',{cache:'no-store'}).then(r=>{
  if(!r.ok)throw Error();
  return r.json();
}).then(s=>{
  cityRouting=s.cityRoutingConfigured;
  refreshFailed=s.coachRefreshFailed;
  demo=s.demo;
  if(demo){
    form.elements.mode.value='forecast';
    showReplayMode();
    form.elements.origin.value='扬州市图书馆';
    form.elements.destination.value='总统府';
    form.elements.departure.value='2026-12-14T15:44';
    document.querySelector('.release').textContent+=' · 历史演示';
  }
  optionsChanged();
  if(demo)plan();
}).catch(()=>{
  select('availability').textContent='服务未连接。请启动南京通勤后刷新页面。';
});
