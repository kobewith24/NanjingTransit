// Optional web client. The standard form never passes through the language model.
(() => {
  const panel=select('assistant');
  if (!panel) return;
  const input=select('ask-text'),reply=select('ask-reply'),send=select('ask-send');
  const choices=select('ask-choices'),chips=select('ask-chips'),history=select('ask-history');
  const ai=select('ask-ai'),fields=form.elements,needRail=select('need-rail');
  const toolNames={compareTime:'耗时对比',interpret:'语义解析',resolvePlaces:'地点核对',planRoutes:'路线规划',trains:'国铁时刻',
    explainDeadline:'核对时限',checkConnection:'进站余量',replan:'重算后程'};
  const prompt='说出起终点，也可以途中改计划';
  let session={},request=null,config={},firstTrip=false,baseOption=0,displayingBase=false;
  function badge() {
    const tags=[];
    if(fields.arriveBy.value)tags.push(fields.arriveBy.value.slice(11,16)+' 前到');
    if(fields.maxTransfers.value!=='')tags.push('最多 '+fields.maxTransfers.value+' 次');
    if(needRail.checked)tags.push('含国铁');
    select('limit-badge').textContent=tags.join(' · ');
  }
  form.addEventListener('input',badge);
  form.addEventListener('change',e=>{
    if(e.target.classList.contains('date-text'))return;
    if(e.target===needRail&&needRail.checked)fields.rail.value='auto';
    if(e.target.name==='rail'&&fields.rail.value==='off')needRail.checked=false;
    badge();optionsChanged();
  },true);
  function button(holder,label,handler){
    const b=element('button',label);b.type='button';b.onclick=handler;holder.append(b);
  }
  function quick(label,message) { button(chips,label,()=>ask(message)); }
  function starters(){
    chips.replaceChildren();
    button(chips,'沿用表单',()=>{
      if(!form.reportValidity())return;
      const source=k=>mapPicker.picked(k)?mapPicker.value(k,false):fields[k].value.trim();
      const seed={origin:source('origin'),destination:source('destination'),
        departure:fields.mode.value==='forecast'?fields.departure.value:null,arriveBy:fields.arriveBy.value||null,
        maxWalk:Number(fields.maxWalk.value),maxTransfers:fields.maxTransfers.value===''?null:Number(fields.maxTransfers.value),
        preference:fields.preference.value,rail:needRail.checked?'only':fields.rail.value,taxi:fields.taxi.value};
      forget();ask(null,null,seed);
    });
    if(config.demo)quick('扬州到南京','12月14日15:44 从扬州市图书馆到总统府，18:15前到，步行不超过5公里');
    else quick('示例路线','从明故宫到总统府，少换乘');
    quick('查列车','查扬州到南京的列车时刻表');
    quick('同名站点','从扬州人民医院到总统府');
  }
  function busyChat(on){
    send.disabled=on;input.disabled=on;
    send.textContent=on?'查询中':'发送';
    for(const b of panel.querySelectorAll('#ask-chips button,#ask-choices button'))b.disabled=on;
    select('ask-reset').hidden=!on&&!session.session;
    select('ask-form').setAttribute('aria-busy',String(on));
  }
  function forget(){
    request?.abort();request=null;
    if(session.session)fetch('/api/assistant',{method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify({...session,text:'清空行程'})}).catch(()=>{});
    session={};firstTrip=false;displayingBase=false;baseOption=0;
    choices.replaceChildren();reply.replaceChildren();reply.dataset.error='false';
    history.hidden=true;history.open=false;history.querySelector('ol').replaceChildren();
    input.value='';input.placeholder='从明故宫到总统府，少换乘';select('assistant-lead').textContent=prompt;starters();busyChat(false);
  }
  document.addEventListener('leave-dialogue',()=>{if(request)forget()});
  select('ask-reset').onclick=()=>{forget();input.focus()};
  // A manual edit invalidates chat context. An old asynchronous reply must
  // never repaint the map over an edited route.
  for(const event of ['submit','input','change'])form.addEventListener(event,e=>{
    if((session.session||request) && e.target.id!=='refresh' && (event==='submit'||e.target.name||e.target===needRail)){
      forget();
      select('assistant-lead').textContent='已切回常规查询，输入新路线即可重新开始';
    }
  },true);
  function showFields(q) {
    mapPicker.applyJourney(q);
    fields.mode.value=q.departure?'forecast':'live';
    fields.departure.step='1';
    fields.departure.value=q.departure||'';
    fields.rail.value=q.rail==='off'?'off':'auto';needRail.checked=q.rail==='only';
    fields.preference.value=q.preference;
    fields.taxi.value=q.taxi||'off';
    if(!Array.from(fields.maxWalk.options).some(o=>Number(o.value)===q.maxWalk))
      fields.maxWalk.add(new Option(q.maxWalk+' 米',String(q.maxWalk)));
    fields.maxWalk.value=String(q.maxWalk);
    fields.arriveBy.value=q.arriveBy||'';
    dateFields.sync(fields.arriveBy);
    fields.maxTransfers.value=q.maxTransfers??'';
    select('refresh').checked=false;
    optionsChanged();badge();
  }
  function describe(q){
    if(!q?.origin || !q.destination)return '';
    const parts=[q.originLabel+' → '+q.destinationLabel,q.departure?q.departure.slice(5,q.departure.endsWith(':00')?16:19).replace('T',' ')+' 出发':'现在出发'];
    if(q.arriveBy)parts.push(q.arriveBy.slice(5,16).replace('T',' ')+' 前到');
    if(q.maxTransfers!=null)parts.push('最多换乘 '+q.maxTransfers+' 次');
    parts.push('步行 ≤ '+q.maxWalk+' 米',{auto:'可乘国铁',off:'排除国铁',only:'须含国铁'}[q.rail],
      {fast:'最早到达',walk:'少走路',transfers:'少换乘'}[q.preference]);
    if(q.taxi && q.taxi!=='off')parts.push({start:'可打车到站',end:'可出站打车',both:'两端可打车'}[q.taxi]);
    return parts.join(' · ');
  }
  function trains(t){
    const box=element('div',undefined,'schedules'),table=element('table');
    const head=table.createTHead().insertRow();
    for (const label of ['车次','出发站','发车','到达站','到达'])head.append(element('th',label));
    const body=table.createTBody();
    for(const trip of t.trains) {
      const r=body.insertRow();
      for(const s of [trip.trainNumber,trip.from,trip.departure.slice(11,16),trip.to,
          (trip.arrival.slice(0,10)!==t.date?'次日 ':'')+trip.arrival.slice(11,16)])
        r.insertCell().textContent=s;
    }
    if(t.trains.length){box.append(table);choices.append(box)}
    reply.append(element('small',[(t.source==='archive'?'归档时刻':t.source==='online'?'在线时刻':'暂无当日数据'),...t.notes].join(' · ')));
  }
  function show(data,label){
    const a=data.answer;
    choices.replaceChildren();reply.replaceChildren();reply.dataset.error='false';
    if(a.result) {
      showFields(a.query);displayResult(a.result,a.result.asOf);
      if(!a.result.routes.length)select('status').textContent=a.message;
      displayingBase=a.kind==='plan';
      if(displayingBase){baseOption=0;firstTrip=true;}
    }
    if(a.query && a.kind!=='timetable')reply.append(element('p',describe(a.query),'ask-summary'));
    if(data.usedAi && a.kind==='plan')reply.append(element('small','已按上方条件计算。如需更正，可直接选择其他排序。'));
    reply.append(element('p',a.message));
    const chain=data.tools.map(t=>toolNames[t]).filter(Boolean);
    reply.append(element('small',[(data.usedAi?'本机 Qwen':'本地规则'),...chain].join(' → ')));
    if(a.timetable)trains(a.timetable);
    for(const place of a.choices)button(choices,place.label,()=>ask(null,place));
    const item=element('li',label);item.append(element('span',a.message));
    const log=history.querySelector('ol');log.prepend(item);if(log.children.length>12)log.lastChild.remove();
    history.querySelector('summary').textContent='最近对话（'+log.children.length+'）';history.hidden=false;
    if(a.kind==='plan')select('assistant-lead').textContent=a.query.originLabel+' → '+a.query.destinationLabel;
    if(a.kind==='clarify') select('assistant-lead').textContent='请确认地点';
    chips.replaceChildren();
    if(a.canAdopt)quick('采用备选','采用备选');
    if(firstTrip) {
      if(a.kind!=='plan')quick('恢复原方案','恢复原方案');
      if(a.kind==='plan' && a.query.rail!=='off')quick('不坐火车呢','如果不坐火车呢？');
      if(a.kind==='plan' && a.result.routes.some(r=>r.steps.some(s=>s.railConnection))){
        quick('晚到站 10 分钟','晚10分钟到站还能赶上吗？');quick('查车次','查车次');
      }
      if(a.kind==='plan' && a.query.preference!=='fast') quick('最早到达','最早到达');
      if(a.kind==='plan' && a.query.preference!=='transfers')quick('少换乘','少换乘');
      if(a.kind==='plan' && a.query.preference!=='walk')quick('少走路','少走路');
      if(a.query?.arriveBy)quick('去掉时限','取消最晚到达时间');
    } else if(a.kind!=='clarify')starters();
    input.placeholder=firstTrip?'例如「最多走800米」':'请给出起点和终点';
  }
  async function ask(text,choice=null,seed=null){
    if(request||(!text&&!choice&&!seed))return;
    if(displayingBase){
      const selected=Array.from(tabs.children).findIndex(t=>t.getAttribute('aria-pressed')==='true');
      if(selected>=0)baseOption=selected;
    }
    active?.abort();busy(false);liveSubmitted=false;clearTimeout(refreshTimer);
    const ticket=new AbortController();request=ticket;
    const payload={...session,text,choice:choice?.id,useAi:ai.checked,option:baseOption,form:seed};
    busyChat(true);reply.dataset.error='false';reply.textContent='正在核对行程…';
    try {
      const res=await fetch('/api/assistant',{method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify(payload),signal:ticket.signal});
      if(res.status===204){forget();return}
      const data=await res.json();if(request!==ticket)return;
      if(!res.ok){
        if(res.status===409){session={};firstTrip=false;displayingBase=false;baseOption=0;starters();choices.replaceChildren()}
        throw Error(data.message||'未完成查询，请重试。');
      }
      session={session:data.session,revision:data.revision};
      show(data,seed?'沿用表单中的条件':text||choice.label);input.value='';
    } catch(error) {
      if(ticket.signal.aborted)return;
      reply.dataset.error='true';
      reply.textContent=error instanceof TypeError?'查询失败，检查连接后重试。':error.message;
    } finally {
      if(request===ticket){request=null;busyChat(false)}
    }
  }
  select('ask-form').onsubmit=e=>{e.preventDefault();ask(input.value.trim())};
  fetch('/api/assistant').then(r=>r.ok?r.json():null).then(s=>{
    if(!s?.enabled)return;config=s;
    select('ask-ai-label').hidden=!s.aiEnabled;ai.checked=s.aiEnabled;
    starters();panel.hidden=false;
  }).catch(()=>{});
})();
