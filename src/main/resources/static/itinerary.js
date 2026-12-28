// Local itinerary workspace. Only typed fields from an explicit confirmation are persisted.
(() => {
  const $=id=>document.getElementById(id);
  const nav=$('travel-nav'), app=$('travel-app'), edit=$('travel-edit'), panel=document.querySelector('.search-panel');
  if(!nav || !app)return;
  const report=$('trip-report'), dialog=$('import-dialog'), tickets=$('ticket-fields'), visits=$('visit-fields');
  const guide=$('trip-guide'),example=$('trip-sample');
  dateFields.mount($('trip-start'),'留空自动倒推');
  const prompts={date:'选择乘车日期',departure:'选择发车时间',arrival:'选择到达时间'};
  for(const input of tickets.querySelectorAll('[data-ticket]')){
    if(prompts[input.dataset.ticket])dateFields.mount(input,prompts[input.dataset.ticket]);
  }
  const server='/api/itineraries';
  const state={config:null,view:'route',archive:false,id:null,rev:null,dirty:false,change:0,
    dialogSeq:0,busy:false,preview:null,saved:[],load:0};
  const labels={number:'车次',date:'乘车日',from:'上车站',to:'下车站',departure:'发车时间',arrival:'到达时间',
    name:'活动名称',place:'地点',at:'活动时间',advance:'提前到场',duration:'持续时长'};
  const samples={
    ticket:'【铁路购票通知】您已购买2026年12月14日16:45扬州站至南京站C3868次列车车票。',
    notice:'【面试通知】请于2026年12月14日18:15抵达总统府，请提前15分钟签到，面试持续30分钟。',
    change:'原定面试时间提前半小时，地点改为南京南站，其他安排不变。'
  };
  let token;
  try {
    token=localStorage.getItem('nj.itinerary.workspace');
    if(!/^[a-f0-9]{32}$/.test(token||'')){
      token=crypto.randomUUID().replaceAll('-','');
      localStorage.setItem('nj.itinerary.workspace',token);
    }
  } catch { token=crypto.randomUUID().replaceAll('-',''); }
  const node=(tag,text,cls)=>element(tag,text,cls);
  const hint=(text)=>node('p',text,'trip-muted');
  const actions=()=>node('div',undefined,'trip-actions');
  const card=()=>node('section',undefined,'trip-section');
  const num=(value,fallback)=>value===''?fallback:Number(value);
  const localTime=iso=>!iso?'—':iso.slice(11,16)+(iso.slice(16,19)&&iso.slice(16,19)!==':00'?iso.slice(16,19):'');
  const localDate=iso=>!iso?'—':iso.slice(5,10)+' '+localTime(iso);
  const beijing=stamp=>new Date(Date.parse(stamp)+28800000).toISOString().slice(0,19);
  const interval=raw=>{
    const s=Math.abs(raw);
    return (s>=3600?Math.floor(s/3600)+' 小时 ':'')+(s%3600>=60?Math.floor(s%3600/60)+' 分 ':'')+
      (s%60||!s?s%60+' 秒':'');
  };
  const short=value=>String(value??'').replace(/^(\d{4}-\d\d-\d\d)T/,'$1 ').replace(/^((?:\d{4}-\d\d-\d\d )?\d\d:\d\d):00$/,'$1');
  const scope=()=>'?archive='+state.archive;
  async function api(path,body,method=body===undefined?'GET':'POST',signal){
    const image=body instanceof Blob;
    const headers={'X-Itinerary-Key':token};
    if(body!==undefined)headers['Content-Type']=image?body.type:'application/json';
    const res=await fetch(server+path,{method,headers,body:image?body:JSON.stringify(body),signal,cache:'no-store'});
    if(res.status===204)return null;
    const data=await res.json().catch(()=>null);
    if(!res.ok)throw Error(data?.message||'请求未完成，请检查输入并重试。');
    return data;
  }
  const msg=error=>error instanceof TypeError?'暂时无法连接行程服务，请确认本机服务已启动。':error.message;
  function failure(error){
    const field=$('trip-error');field.textContent=error?msg(error):'';field.hidden=!error;
    if(error)field.scrollIntoView({block:'nearest'});
  }
  function button(title,handler,cls='soft'){
    const b=node('button',title,cls);b.type='button';
    b.addEventListener('click',()=>{if(!state.busy)Promise.resolve().then(handler).catch(failure)});
    return b;
  }
  function on(id,handler){$(id).onclick=()=>{if(!state.busy)Promise.resolve().then(handler).catch(failure)}}
  function lock(value){
    state.busy=value;app.setAttribute('aria-busy',String(value));
    for(const el of app.querySelectorAll('button:not(dialog button)')){
      if(value && !el.disabled){el.dataset.locked='1';el.disabled=true}
      if(!value && el.dataset.locked){delete el.dataset.locked;el.disabled=false}
    }
  }
  function header(){
    const saved=state.view==='saved';
    $('trip-heading').textContent=saved?'我的行程':state.id?'编辑行程':'行程规划';
    $('trip-context').textContent=saved?'按本机浏览器工作区保存，可查看历史版本。':
      state.id?'已存版本 '+state.rev+' · 修改后请重新核对接驳':'车票和通知可单独导入，时间均为北京时间。';
    $('trip-archive').hidden=!state.archive;
    $('trip-beta').hidden=saved;
    example.hidden=!!(state.config?.demo||state.archive||state.id);
    $('trip-leave-example').hidden=!!state.config?.demo;
    if(state.config?.demo)$('trip-archive').querySelector('span').textContent='历史演示 · 仅使用归档班次，记录在关闭服务后清除';
    $('trip-new').textContent=state.archive && !state.config?.demo?'新建日常行程':'新建行程';
  }
  function view(next) {
    state.load++;failure(null);
    if(state.view==='leg' && next!=='leg'){
      if($('map-panel').classList.contains('expanded'))$('expand-map').click();
      panel.classList.remove('is-leg');resetResults();mapPicker.restorePicks();
      $('close-side').textContent='返回查询 ×';
      $('status').textContent='请选择起终点后查询。';optionsChanged();
    }
    state.view=next;
    nav.querySelectorAll('[data-view]').forEach(b=>{
      if(b.dataset.view===(next==='leg'?'edit':next))b.setAttribute('aria-current','page');
      else b.removeAttribute('aria-current');
    });
    const writing=next==='edit'||next==='saved';
    if(next!=='route'){
      if($('ask-send')?.disabled)document.dispatchEvent(new Event('leave-dialogue'));
      if(active)active.abort();
      busy(false);clearTimeout(refreshTimer);liveSubmitted=false;
      $('assistant').open=false;hideSide();
    }
    $('chat-toggle').hidden=next!=='route';
    panel.classList.toggle('is-trips',writing);
    panel.classList.toggle('is-leg',next==='leg');
    form.hidden=writing; app.hidden=!writing;
    $('ticket-map-caption').hidden=next!=='leg';
    edit.hidden=next!=='edit';$('travel-saved').hidden=next!=='saved';
    header();
    if(next==='saved')loadSaved().catch(failure);
    else if(!writing)window.dispatchEvent(new Event('resize'));
  }
  nav.querySelectorAll('[data-view]').forEach(tab=>tab.onclick=()=>{if(!state.busy)view(tab.dataset.view)});
  $('chat-toggle').onclick=()=>{
    const chat=$('assistant');
    chat.open=!chat.open;
    if(chat.open)$('ask-text').focus();
  };
  $('assistant').addEventListener('toggle',()=>$('chat-toggle').setAttribute('aria-expanded',String($('assistant').open)));
  function routeMap(segment){
    view('leg');
    $('ticket-map-title').textContent=(state.archive?'归档回放 · ':'')+segment.origin+' → '+segment.destination+
      (state.preview?.analysis?.rail?' · 已锁定 '+state.preview.analysis.rail.ticket.number:'');
    $('close-side').textContent=matchMedia('(min-width:881px)').matches?'返回行程 ×':'收起详情 ×';
    displayResult(segment.routes,segment.routes.asOf);
    if(matchMedia('(min-width:881px)').matches)showSide(true);
    $('ticket-map-caption').scrollIntoView({block:'nearest'});
  }
  on('back-to-ticket',()=>view('edit'));
  let suggestions=0;
  app.addEventListener('input',e=>{
    const field=e.target;
    if(!field.hasAttribute('data-place'))return;
    const seq=++suggestions;
    const q=field.value.trim();
    if(!q)return;
    setTimeout(async()=>{
      if(seq!==suggestions)return;
      try {
        const r=await fetch('/api/map/names?'+new URLSearchParams({q,details:true}));
        const rows=await r.json();
        if(seq===suggestions && r.ok)$('travel-stops').replaceChildren(...rows.map(row=>new Option(row.label,row.label)));
      }catch{}
    },180);
  });
  function ticketValues(){
    if(tickets.hidden)return null;
    const t=Object.fromEntries(Array.from(tickets.querySelectorAll('[data-ticket]'),f=>[f.dataset.ticket,f.value.trim()||null]));
    return {...t,usePrintedTimes:$('trip-printed').checked};
  }
  function fillTicket(t) {
    tickets.hidden=!t;$('no-ticket').hidden=!!t;$('edit-ticket').textContent=t?'移除':'手动填写';
    for(const f of tickets.querySelectorAll('[data-ticket]')){
      f.value=t?.[f.dataset.ticket]??'';
      dateFields.sync(f);
    }
    $('trip-printed').checked=!!t?.usePrintedTimes;
  }
  function visitValues(row){
    return {...Object.fromEntries(Array.from(row.querySelectorAll('[data-visit]'),f=>[f.dataset.visit,
      f.type==='number'?num(f.value,0):f.value.trim()||null])),sourceRef:row.dataset.source||null};
  }
  function field(parent,label,key,type,value,props={}) {
    const holder=node('label',label);
    const input=node('input');input.type=type;input.dataset.visit=key;
    Object.entries(props).forEach(([key,val])=>input.setAttribute(key,val));
    input.value=value??'';holder.append(input);parent.append(holder);return input;
  }
  function numberVisits() {
    const n=visits.children.length;
    Array.from(visits.children).forEach((row,i)=>row.querySelector('.visit-num').textContent='活动 '+(i+1));
    $('no-visit').hidden=n>0;
    $('add-visit').hidden=$('read-notice').hidden=n>=6;
  }
  function addVisit(v={}) {
    if(visits.children.length>=6)throw Error('每个行程最多添加六项活动。');
    const row=node('div',undefined,'visit');row.dataset.source=v.sourceRef||'';
    const cap=node('div',undefined,'trip-caption');
    cap.append(node('span','','visit-num'),button('用查询终点',()=>{
      row.querySelector('[data-visit=place]').value=mapPicker.picked('destination')?mapPicker.value('destination',false):form.elements.destination.value;
      changed();
    },'link'),button('导入变更',()=>openImport('change',row),'link'),
      button('移除',()=>{row.remove();numberVisits();changed()},'link danger'));
    const grid=node('div',undefined,'trip-grid');
    field(grid,'活动名称','name','text',v.name,{maxlength:60,placeholder:'如 面试、会议'});
    field(grid,'活动地点','place','text',v.place,{maxlength:80,placeholder:'地标或附近站点',list:'travel-stops','data-place':''});
    const when=field(grid,'开始时间','at','datetime-local',v.at);when.parentElement.classList.add('wide');
    dateFields.mount(when,'选择活动开始时间');
    field(grid,'提前到场（分钟）','advance','number',v.advance??0,{min:0,max:720});
    field(grid,'持续时长（分钟）','duration','number',v.duration??0,{min:0,max:1440});
    row.append(cap,grid);visits.append(row);numberVisits();return row;
  }
  function collect() {
    return {title:$('trip-title').value.trim(),origin:$('trip-origin').value.trim(),startAt:$('trip-start').value||null,
      maxWalk:num($('trip-walk').value,5000),maxTransfers:num($('trip-transfers').value,null),
      taxi:$('trip-taxi').value,ticket:ticketValues(),visits:Array.from(visits.children,visitValues)};
  }
  function setTaxi(mode) {
    $('trip-taxi').value=mode||'off';
    $('trip-taxi-help').textContent=$('trip-taxi').value==='off'?'仅限往返车站':'每次预留 5 分钟等车';
  }
  $('trip-taxi').addEventListener('change',()=>setTaxi($('trip-taxi').value));
  function draft(plan={},stored=null) {
    state.id=stored?.id||null;state.rev=stored?.revision||null;
    $('trip-title').value=plan.title||'';$('trip-origin').value=plan.origin||'';
    $('trip-start').value=plan.startAt||'';dateFields.sync($('trip-start'));
    setTaxi(plan.taxi);
    $('trip-walk').value=plan.maxWalk??5000;
    $('trip-transfers').value=plan.maxTransfers??'';$('trip-limits').open=false;
    fillTicket(plan.ticket);visits.replaceChildren();(plan.visits||[]).forEach(addVisit);numberVisits();
    state.preview=null;state.change++;state.dirty=false;header();emptyReport();
  }
  function changed(){
    state.change++;state.dirty=true;failure(null);
    if(state.busy && !state.preview)emptyReport("条件已修改，请重新核对。");
    if(state.preview){state.preview=null;emptyReport('条件已修改，原核对结果已失效。')}
  }
  edit.querySelector('.trip-inputs').addEventListener('input',e=>{
    if(e.target.closest('#ticket-fields') && e.target.id!=='trip-printed')$('trip-printed').checked=false;
    changed();
  });
  function abandon(){return !state.dirty || confirm('当前草稿尚未保存，确定放弃这些修改？')}
  function createNew(){
    if(!abandon())return;
    state.archive=state.config.demo;draft();view('edit');
  }
  on('trip-new',createNew);on('trip-leave-example',createNew);
  on('use-origin',()=>{
    $('trip-origin').value=mapPicker.picked('origin')?mapPicker.value('origin',false):form.elements.origin.value;
    if(form.elements.mode.value==='forecast'){
      $('trip-start').value=form.elements.departure.value;
      dateFields.sync($('trip-start'));
    }
    changed();
  });
  on('edit-ticket',()=>{
    if(!tickets.hidden&&!confirm('从当前草稿移除车票？已保存的版本不会改变。'))return;
    fillTicket(tickets.hidden?{}:null);changed();
  });
  on('add-visit',()=>{addVisit();changed()});

  // Review is deliberately separate from applying a draft and saving a plan.
  let importing={};
  function importStatus(text,error=false){
    $('import-status').textContent=text;$('import-status').classList.toggle('alert',error);
  }
  function sourceMode(){
    $('import-source').hidden=$('import-parse').hidden=false;
    $('import-review').hidden=$('import-back').hidden=$('import-apply').hidden=true;
    $('import-review').replaceChildren();importStatus('');
  }
  function importBusy(on){
    for(const f of dialog.querySelectorAll('button:not(.close-dialog),input,textarea'))f.disabled=on;
  }
  function openImport(kind,row) {
    const previous=row?visitValues(row):null;
    if(kind==='change'&&!previous.at)throw Error('请先填写原活动时间，再导入变更。');
    state.dialogSeq++;importing={kind,row,previous};
    $('import-title').textContent=({ticket:'导入已购车票',notice:'导入活动通知',change:'更新活动安排'})[kind];
    $('import-description').textContent=kind==='ticket'?'粘贴一张车票或购票短信。核对乘车日、车次和上下车站。':
      kind==='notice'?'一次导入一项活动，注意区分开始时间和签到要求。':
      '只修改「'+(previous.name||'活动')+'」的变更项，未提及的条件保持不变。';
    $('import-ai-label').hidden=!state.config.ai||kind==='ticket';
    $('import-text').value='';$('import-text').placeholder=kind==='ticket'?'乘车日期、车次、发车站、到达站…':
      kind==='notice'?'粘贴会议、面试、报到等通知…':'例如：面试提前半小时，地点改为南京南站。';
    $('import-file').textContent=state.config.ocr?'选择截图或 TXT':'选择 TXT 文件';
    $('trip-file').accept=state.config.ocr?'.txt,.png,.jpg,.jpeg,image/png,image/jpeg,text/plain':'.txt,text/plain';
    $('import-privacy').textContent=(state.config.ocr?'可粘贴截图或拖入文件。':'本机未启用截图识别。')+
      '内容仅在本机处理，请先遮盖姓名、证件号和二维码。';
    sourceMode();importBusy(false);dialog.showModal();$('import-text').focus();
  }
  on('read-ticket',()=>openImport('ticket'));on('read-notice',()=>openImport('notice'));
  on('import-file',()=>$('trip-file').click());
  on('import-example',()=>{
    let sample=samples[importing.kind];
    if(!state.archive && importing.kind!=='change')sample=sample.replace('2026年12月14日',state.config.today+' ');
    $('import-text').value=sample;
    importStatus(state.archive?'示例内容，可编辑。':'这是格式示例。完整行程请点击“归档示例”。');
  });
  for(const button of app.querySelectorAll('.close-dialog'))button.onclick=()=>button.closest('dialog').close();
  dialog.addEventListener('close',()=>{
    state.dialogSeq++;importing={};$('import-text').value='';$('trip-file').value='';
    $('import-review').replaceChildren();
  });
  async function readFile(file){
    if(!file||!dialog.open||$('import-source').hidden||$('import-text').disabled)return;
    const seq=++state.dialogSeq;
    importBusy(true);
    try{
      let text;
      if(file.type==='text/plain'||file.name?.toLowerCase().endsWith('.txt')){
        if(file.size>24000)throw Error('文件过大，请仅导入单条通知。');
        text=await file.text();
      }else{
        if(!state.config.ocr)throw Error('当前主机未启用 OCR，请粘贴文字。');
        if(!['image/png','image/jpeg'].includes(file.type))throw Error('请选择 PNG、JPEG 或 UTF-8 文本。');
        if(file.size>6291456)throw Error('图片最大 6 MB，请先裁剪。');
        importStatus('正在用本机 OCR 读取截图…');
        text=(await api('/image',file)).text;
      }
      if(text.length>4000)throw Error('请将文字控制在 4000 字以内。');
      if(seq===state.dialogSeq){
        $('import-text').value=text;
        importStatus('已读取文字，请核对车次和时刻，再识别字段。');
      }
    }catch(e){if(seq===state.dialogSeq)importStatus(msg(e),true)}
    finally{if(seq===state.dialogSeq)importBusy(false)}
  }
  $('trip-file').onchange=e=>{readFile(e.target.files[0]);e.target.value=''};
  dialog.addEventListener('paste',e=>{
    const file=e.clipboardData?.files[0];if(file){e.preventDefault();readFile(file)}
  });
  dialog.ondragover=e=>{e.preventDefault();dialog.classList.add('drag')};
  dialog.ondragleave=()=>dialog.classList.remove('drag');
  dialog.ondrop=e=>{e.preventDefault();dialog.classList.remove('drag');readFile(e.dataTransfer.files[0])};
  function parse(kind,text,previous,useAi){
    return api('/import',{kind,text,previous,useAi,archive:state.archive,
      referenceDate:kind==='ticket'?null:ticketValues()?.date||null});
  }
  on('import-parse',async()=>{
    const text=$('import-text').value.trim();
    if(!text){importStatus('请先粘贴文字或导入文件。',true);return}
    const seq=++state.dialogSeq;
    importBusy(true);importStatus('正在识别…');
    try {
      const d=await parse(importing.kind,text,importing.previous,!$('import-ai-label').hidden&&$('import-ai').checked);
      if(seq!==state.dialogSeq)return;
      const items=Object.entries(d.fields);
      if(!items.length){importStatus(d.warnings.join(' ')||'没有识别到可应用的字段。',true);return}
      importing.draft=d;
      $('import-source').hidden=$('import-parse').hidden=true;
      const review=$('import-review');review.hidden=$('import-apply').hidden=$('import-back').hidden=false;
      review.replaceChildren();
      const old=importing.previous||(d.kind==='ticket'?ticketValues():null);
      for(const [key,f] of items){
        const label=node('label',undefined,'import-field'),box=node('input');
        box.type='checkbox';box.checked=true;box.value=key;
        const value=node('strong');
        if(old?.[key]!=null && short(old[key])!==short(f.value))value.append(node('del',short(old[key])),' → ');
        value.append(short(f.value)+(['duration','advance'].includes(key)?' 分钟':''));
        label.append(box,node('b',labels[key]||key),value,
          node('small',(f.source==='model'?'Qwen 选取':'规则提取')+' · '+f.evidence));
        review.append(label);
      }
      if(d.kind==='ticket'&&old)review.append(node('p','应用后整张替换草稿车票，未勾选的车票字段留空。','import-warn'));
      for(const warning of d.warnings)review.append(node('p',warning,'import-warn'));
      importStatus((d.usedAi?'本机 Qwen + Java':'Java 规则')+' · 取消勾选可跳过字段。应用后仍可编辑。');
      dialog.scrollTop=0;
    }catch(e){if(seq===state.dialogSeq)importStatus(msg(e),true)}
    finally{if(seq===state.dialogSeq)importBusy(false)}
  });
  on('import-back',sourceMode);
  on('import-apply',()=>{
    const d=importing.draft;
    const values={};
    for(const box of $('import-review').querySelectorAll('input:checked'))values[box.value]=d.fields[box.value].value;
    if(!Object.keys(values).length){importStatus('请至少选择一项。',true);return}
    if(d.kind==='ticket')fillTicket(values);
    else if(d.kind==='notice')addVisit(values);
    else {
      const row=importing.row;
      for(const f of row.querySelectorAll('[data-visit]'))if(f.dataset.visit in values){
        f.value=values[f.dataset.visit];
        dateFields.sync(f);
      }
      row.dataset.source=d.sourceRef;
    }
    dialog.close();changed();failure(null);
    emptyReport(d.kind==='change'?'已应用变更，请重新检查接驳和冲突。':'已放入草稿，请核对字段后规划。');
  });
  function heroTicket(t,tag){
    const hero=node('section',undefined,'trip-hero');
    hero.append(node('small',tag+'  /  '+t.date));
    const line=node('div',undefined,'route-pair');
    function station(time,name) {
      const city=node('div',undefined,'city-time');city.append(node('strong',time),node('span',name));return city;
    }
    const arrive=(t.arrival?.slice(0,10)>t.date?'次日 ':'')+(t.arrival?.slice(11,16)||'待核对');
    line.append(station(t.departure?.slice(0,5)||'待核对',t.from),node('div',t.number,'rail-line'),station(arrive,t.to));
    hero.append(line);return hero;
  }
  function emptyReport(message) {
    report.replaceChildren();
    if(message)report.append(node('p',message,'trip-muted'));
    report.append(guide);
  }
  function timeline(t,title,detail,cls=''){
    const row=node('div',undefined,'trip-line '+cls),body=node('div',undefined,'line-main');
    body.append(node('strong',title),node('small',detail));row.append(node('time',t),body);return row;
  }

  function render(output){
    const a=output.analysis,t=a.rail?.ticket;
    const titles={ok:'接驳可行',warning:'有条件需要确认',conflict:'行程存在冲突',unverified:'车票待核实'};
    const status=node('section',undefined,'trip-outcome '+a.status);
    const missed=a.issues.some(i=>i.code==='MISSED_ENTRY');
    status.append(node('h3',(a.delayMinutes?'晚到站 '+a.delayMinutes+' 分钟 · ':'')+titles[a.status]));
    const firstLeg=a.segments[0];
    const fare=firstLeg?.routes?.routes?.[0]?.taxi;
    if(fare && !missed) {
      const caption=node('p',taxiSide(fare)+' · 预算'+taxiPrice(fare),'cab-verdict');
      if(firstLeg.feeder)caption.append(node('span',firstLeg.feeder.message));
      status.append(caption);
    } else if(a.status==='ok')status.append(node('p','按当前班表和接驳估算，未发现时间冲突。'));
    for(const issue of a.issues)status.append(node('p',issue.message));
    for(const leg of a.segments)if(!missed && leg.deadline) {
      const name=a.plan.visits[leg.visitIndex].name;
      const caption=name+' · 最晚 '+localDate(leg.deadline)+' 到场，预计 '+localDate(leg.arrival)+' 到达。';
      status.append(node('p',caption));
    }
    if(t && !missed && a.issues.some(i=>i.code==='LATE' && i.visitIndex===0))
      status.append(node('p','提早出门不会改变已购车次的到站时刻。请考虑调整到站后的接驳或签到安排。'));
    const recoverable=t && a.issues.some(i=>['MISSED_ENTRY','START_LATE','NO_CONNECTION'].includes(i.code) ||
      i.code==='LATE' && i.visitIndex===0);
    if(recoverable && a.plan.taxi!=='both'){
      const tryCab=button('允许打车接驳并重算',()=>{
        setTaxi('both');changed();return preview(a.delayMinutes||0);
      },'soft try-cab');
      tryCab.id='try-taxi';status.append(tryCab);
    }
    if(recoverable && a.plan.taxi==='both' && !a.segments.length)
      status.append(node('p','已尝试两端接驳，没有找到满足原票和出行限制的路线。'));
    report.replaceChildren(status);
    if(t){
      const method=({online:'在线时刻已核对',archive:'归档时刻已核对',printed:'按票面估算'})[a.rail.source]||'待核对';
      const hero=heroTicket(t,a.status==='unverified'?'票面草稿':('车次锁定 · '+method));
      if(a.status!=='unverified') {
        hero.append(node('div','进站预留 '+a.rail.entryMinutes+' 分钟，出站预留 '+a.rail.exitMinutes+
          ' 分钟。请另行确认检票时间及实际开行。','ticket-stub'));
      }
      report.append(hero);
    }
    if(a.status==='unverified')return;
    const box=card();
    box.append(node('h3',t?'赶车时间':'出发与赴约'));
    const kpis=node('div',undefined,'trip-kpis');
    function stat(k,v){
      const item=node('div');item.append(node('span',k),node('strong',v));kpis.append(item);
    }
    stat(t?'预计最晚出门':'建议最晚出门',a.latestStart?localDate(a.latestStart):'待核对');
    if(t) {
      stat('到站截止',localTime(a.stationDeadline));
      stat(a.spareSeconds<0?'进站缺口':'进站余量',a.spareSeconds==null?'待核对':interval(a.spareSeconds));
    }else{
      stat('步行',a.segments.length?a.walked+' 米':'—');
      stat('换乘',a.segments.length?a.transfers+' 次':'—');
    }
    box.append(kpis);
    if(t && a.stationArrival) box.append(hint('预计 '+localDate(a.stationArrival)+' 到达'+t.from+(a.delayMinutes?'（计入试算晚点）':'')+'。'));
    if(a.latestStart) {
      if(a.latestTaxi && (!t || a.latestTaxi.toStation))
        box.append(hint('最晚出门时间按'+(t?'打车到站':taxiSide(a.latestTaxi))+'估算，已预留等车时间。'));
      box.append(hint('从截止时间向前最多查 4 小时，按分钟复核可行路线。'+(t?'这里指按计划赶上列车，不保证后续活动准时。':'')));
      if(!a.delayMinutes && a.latestStart.slice(0,16)!==$('trip-start').value.slice(0,16))
        box.append(button('用这个时间重新规划',()=>{$('trip-start').value=a.latestStart;dateFields.sync($('trip-start'));changed();return preview()},'link'));
    }
    if(t && a.stationArrival) {
      const sim=node('div',undefined,'simulator');
      const label=node('label','预计晚到站（分钟）'),mins=node('input');
      mins.type='number';mins.id='sim-minutes';mins.min='1';mins.max='360';mins.value=a.delayMinutes||10;
      label.append(mins);
      sim.append(label,button('晚点试算',()=>{
        if(!mins.value || !mins.reportValidity())return;
        return preview(Number(mins.value));
      }));
      if(a.delayMinutes)sim.append(button('恢复原行程',()=>preview(),'link'));
      box.append(sim);
    }
    report.append(box);
    if(a.alternatives.length) {
      const choices=card();choices.append(node('h3','可核对的其他车次 · 需另行改签'),
        hint('仅比较相同上下车站的班次。未核对余票和后续接驳，原票未改变。'));
      for(const alt of a.alternatives){
        const line=actions(),result=hint('');
        line.append(node('b',alt.number),node('span',localDate(alt.departure)+' → '+localDate(alt.arrival)),
          button('试算 '+alt.number,async()=>{
            const index=state.change;
            const alternate={...a.plan,ticket:{date:t.date,number:alt.number,from:alt.from,to:alt.to,
              departure:alt.departure.slice(11,16),arrival:alt.arrival,usePrintedTimes:false}};
            lock(true);result.textContent='按同一行程条件重新检查…';
            try{
              const trial=await api('/preview',{plan:alternate,archive:state.archive,id:state.id,delayMinutes:a.delayMinutes,trial:true});
              if(index!==state.change)return;
              const test=trial.analysis;
              const valid=test.segments.length&&!test.issues.some(i=>i.code==='MISSED_ENTRY');
              result.textContent=(valid?'试算预计 '+localDate(test.segments[0].arrival)+' 到达'+test.segments[0].destination+'。':'')+
                test.issues.map(i=>i.message).join(' ')+(test.status==='ok'?'接驳可行。':'')+'仍保留原票 '+t.number+'。';
            } catch(e){result.textContent=msg(e)} finally {lock(false)}
          },'link'));
        choices.append(line,result);
      }
      report.append(choices);
    }
    for(const leg of a.segments){
      const section=card(),cap=node('div',undefined,'trip-caption');
      const opt=leg.routes.routes[0];
      const visit=a.plan.visits[leg.visitIndex];
      cap.append(node('h3',missed?'原行程对照 · 不可按此乘车':leg.origin+' → '+leg.destination));
      if(opt.steps.length&&!missed)cap.append(button('查看地图',()=>routeMap(leg),'link'));
      section.append(cap);
      if(leg.feeder){
        const check=leg.feeder;
        const shownAbove=leg===firstLeg && fare && !missed;
        const comparison=node('p',shownAbove?'':check.message,'feeder-result'+(['ON_TIME','ENTRY'].includes(check.status)?' solved':''));
        if(check.publicArrival && opt.taxi && !missed)
          comparison.append(node('span','公共交通预计 '+localTime(check.publicArrival)+' 到达，打车接驳预计 '+localTime(leg.arrival)+' 到达。'));
        if(comparison.textContent)section.append(comparison);
      }
      if(opt.taxi)section.append(taxiDetails(opt.taxi));
      const body=node('div',undefined,'trip-timeline');
      body.append(timeline(localTime(leg.departure),leg.origin+' 出发',localDate(leg.departure).slice(0,5)+' · 该段步行 '+opt.walkMeters+' 米，换乘 '+opt.transfers+' 次'));
      for(const step of opt.steps){
        if(step.mode==='WALK')continue;
        if(step.mode==='TAXI'){
          const detail=step.from+' → '+step.to+' · '+distance(step.meters)+'，'+localTime(beijing(step.end))+' 下车';
          body.append(timeline(localTime(beijing(step.board)),step.line+' · 等车约 '+Math.round(step.waitSeconds/60)+' 分钟',detail,'taxi'));
          continue;
        }
        if(step.mode==='RAIL')body.append(timeline(localTime(a.stationArrival),step.from+' · 进站',missed?'未满足进站预留':'计划最晚 '+localTime(a.stationDeadline)+' 到站','rail'));
        body.append(timeline(localTime(beijing(step.board)),step.line+(step.mode==='RAIL'?' · 已锁定':''),
          step.from+' → '+step.to+' · '+localTime(beijing(step.end))+' 到达',step.mode==='RAIL'?'rail':''));
      }
      const end=timeline(localTime(leg.arrival),'到达'+leg.destination,localDate(leg.arrival)+(missed?' · 原计划预计时间':' · 预计到达'),'visit-step');
      if(visit&&!missed){
        const due=timeline(localTime(leg.deadline),visit.name+' · 最晚到场',
          localDate(visit.at)+' 开始，提前 '+visit.advance+' 分钟，持续 '+visit.duration+' 分钟','visit-step');
        if(leg.arrival>leg.deadline)body.append(due,end);else body.append(end,due);
      }else body.append(end);
      section.append(body);report.append(section);
    }
    if(output.previewId){
      const save=card();save.classList.add('save-box');
      save.append(hint(state.id?'保存后生成新版本，原版本可查看。':'确认后保存到'+(state.archive?'示例行程':'我的行程')+'。'));
      const saveButton=button(a.status==='conflict'?'保留冲突并保存':state.id?'保存新版本':'确认保存',async()=>{
        if(a.status==='conflict'&&!confirm('存在时间冲突。确定保留这些条件并保存？这不会购票或改签。'))return;
        lock(true);failure(null);
        const before=state.change;
        try {
          const saved=await api('/confirm',{previewId:output.previewId,revision:state.rev,acceptConflict:a.status==='conflict'});
          if(before!==state.change){failure(Error('已保存核对时的版本。当前编辑内容需重新核对。'));return}
          state.id=saved.id;state.rev=saved.revision;state.dirty=false;header();
          save.replaceChildren(hint('已保存 · 版本 '+saved.revision),button('查看行程',()=>view('saved'),'soft'));
        }finally{lock(false)}
      },'solid'); saveButton.id='save-itinerary';save.append(saveButton);report.append(save);
    } else if(a.delayMinutes)report.append(hint('晚点是临时试算，恢复后才可保存原行程。'));
    report.append(hint('行程使用班表和分时预测，非实时正晚点。'+(a.plan.taxi!=='off'?
      '打车仅接驳国铁或城际客车，不会下单。未计排队和临时管制。':'未绑定车票的路段按步行、公交、地铁及城际客运计算。')));
  }

  async function preview(delayMinutes=0){
    if(state.busy)return;
    for(const f of edit.querySelectorAll('.trip-inputs input')){
      if(f.closest('[hidden]'))continue;
      if(!f.checkValidity()){
        if(f.closest('details'))f.closest('details').open=true;
        f.reportValidity();return;
      }
    }
    const plan=collect();
    if(!plan.origin)throw Error('请先填写出发地或沿用路线查询的起点。');
    if(!plan.ticket&&!plan.visits.length)throw Error('请先导入车票或活动通知，也可手动填写。');
    failure(null);lock(true);state.preview=null;
    const current=state.change;
    const loading=card();loading.append(node('h3','正在核对行程…'),hint('按站点和日期匹配车次，计算接驳、到场和进站时间。'));
    report.replaceChildren(loading);
    try{
      const data=await api('/preview',{plan,id:state.id,delayMinutes,archive:state.archive});
      if(state.change!==current)return;
      state.preview=data;
      if(data.analysis.rail?.status==='VERIFIED')fillTicket(data.analysis.rail.ticket);
      render(data);
      if(matchMedia('(max-width:850px)').matches)report.scrollIntoView({block:'start'});
    }catch(e){
      if(current===state.change){emptyReport('本次核对未完成，草稿已保留。');failure(e)}
    }finally{lock(false)}
  }
  on('trip-preview',()=>preview());

  async function sampleTrip(){
    if(!abandon())return;
    state.archive=true;draft();view('edit');
    lock(true);
    try {
      const values=d=>Object.fromEntries(Object.entries(d.fields).map(([k,v])=>[k,v.value]));
      const a=await parse('ticket',samples.ticket,null,false);
      const b=await parse('notice',samples.notice,null,false);
      draft({origin:'扬州市图书馆',startAt:'2026-12-14T15:44',ticket:values(a),visits:[values(b)]});
      state.dirty=false;
    }finally{lock(false)}
    await preview();
  }
  example.onclick=()=>{if(!state.busy)sampleTrip().catch(failure)};

  function describeSaved(row){
    const p=row.plan;
    const details=node('div');
    details.append(node('h3',p.title),hint(p.origin+' · '+(p.startAt?localDate(p.startAt)+' 出发':'自动倒推出发时间')+' · 版本 '+row.revision));
    if(p.taxi && p.taxi!=='off')details.append(hint('打车接驳 · '+({start:'仅去车站',end:'仅出站后',both:'两端均可'})[p.taxi]));
    if(p.ticket)details.append(node('p',p.ticket.date+' '+p.ticket.number+'　'+p.ticket.from+' → '+p.ticket.to+'　'+p.ticket.departure.slice(0,5)+' 开'));
    for(const v of p.visits)details.append(node('p',localDate(v.at)+'　'+v.name+' · '+v.place+' · 提前 '+v.advance+' 分钟'));
    return details;
  }
  function openSaved(row,current=row){
    if(!abandon())return;
    $('saved-history').close();
    draft(row.plan,current);view('edit');
    if(current.revision!==row.revision){
      state.dirty=true;emptyReport('已载入第 '+row.revision+' 版。核对并保存后会生成新版本。');
    }else emptyReport('已载入保存的条件，点击“核对车票并规划接驳”检查最新班表。');
  }
  async function versions(item){
    const list=await api('/'+item.id+'/history'+scope());
    const box=$('history-list');box.replaceChildren();
    for(const row of list){
      const el=card();el.classList.add('trip-list-row');
      el.append(describeSaved(row),button(row.revision===item.revision?'打开':'载入此版本',()=>openSaved(row,list[0])));box.append(el);
    }
    $('saved-history').showModal();
  }
  async function loadSaved(){
    const box=$('travel-saved'),seq=++state.load;
    box.replaceChildren(hint('正在读取行程…'));
    const records=await api(scope());
    if(seq!==state.load)return;
    state.saved=records;box.replaceChildren();
    const mode=actions();
    if(!state.config.demo)mode.append(button(state.archive?'查看日常行程':'查看示例行程',async()=>{
      if(!abandon())return;
      state.archive=!state.archive;draft();await loadSaved();
    },'link'));
    const storage={sqlite:'本地 SQLite',mysql:'MySQL',temporary:'临时内存'}[state.config.storage];
    mode.append(hint((state.archive?'示例行程':'日常行程')+' · '+records.length+' 条 · '+storage));box.append(mode);
    if(!records.length){const empty=card();empty.append(node('h3','还没有保存的行程'),hint('导入后先检查票面和时间，确认保存后就能在这里继续编辑。'),
      button('去规划',()=>view('edit'),'link'));box.append(empty)}
    for(const row of records){
      const el=card();el.classList.add('trip-list-row');
      const tools=actions();
      tools.append(button('打开',()=>openSaved(row),'solid'),button('版本记录',()=>versions(row)),
        button('删除',async()=>{
          if(!confirm('删除「'+row.plan.title+'」及其所有历史版本？此操作无法撤销。'))return;
          await api('/'+row.id+scope()+'&revision='+row.revision,undefined,'DELETE');
          if(state.id===row.id)draft();
          await loadSaved();
        },'link danger'));
      el.append(describeSaved(row),tools);box.append(el);
    }
  }

  async function start(){
    try {
      state.config=await api('/config');
      state.archive=state.config.demo;
      $('import-ai').checked=state.config.ai;
      $('travel-rail').replaceChildren(...state.config.stations.map(v=>new Option(v,v)));
      draft();nav.hidden=false;
      const anchor=async()=>{
        if(state.busy || dialog.open || $('saved-history').open)return;
        if(location.hash==='#itinerary')view('edit');
        else if(location.hash==='#itinerary-example')await sampleTrip();
        else if(location.hash==='#saved')view('saved');
        else if(!location.hash)view('route');
      };
      window.addEventListener('hashchange',()=>anchor().catch(failure));
      await anchor();
    }catch(e){
      if(!state.config)return;
      failure(e);
    }
  }
  start();
})();
