// The application serves these assets and JSON responses on its own private origin.
(() => {
  if(!Array.prototype.at)Object.defineProperty(Array.prototype,'at',{
    value:function(i){return this[i<0 ? this.length+i : i];}
  });
  if(!CanvasRenderingContext2D.prototype.roundRect)
    CanvasRenderingContext2D.prototype.roundRect=CanvasRenderingContext2D.prototype.rect;
  if(!Element.prototype.replaceChildren)Element.prototype.replaceChildren=function(...items){
    this.textContent='';this.append(...items);
  };

  const demo=location.pathname==='/demo';
  const fetchResource=window.fetch.bind(window);
  window.fetch=(url,options)=>{
    if(demo && typeof url==='string' && url.startsWith('/api/'))
      url+=(url.includes('?')?'&':'?')+'archive=1';
    return fetchResource(url,options);
  };

  const example=document.getElementById('phone-example');
  if(!example)return;
  example.textContent=demo?'返回查询':'体验示例';
  example.href=demo?'/':'/demo';
  example.addEventListener('click',event=>{
    event.preventDefault();
    location.replace(example.href);
  });

  const inputs=[...document.querySelectorAll('.places input')];
  const datalist=document.getElementById('place-names');
  const tray=document.createElement('div');
  tray.className='phone-suggestions';
  tray.hidden=true;
  document.querySelector('.places').append(tray);
  const hide=()=>{tray.hidden=true;};
  for (const field of inputs) {
    field.removeAttribute('list');
    field.autocomplete='off';
    field.addEventListener('focus',hide);
    field.addEventListener('input',hide);
    field.addEventListener('keydown',e=>{if(e.key==='Escape'||e.key==='Enter')hide();});
  }
  document.addEventListener('pointerdown',e=>{if(!tray.contains(e.target))hide();});
  new MutationObserver(()=>{
    const field=document.activeElement;
    if(!inputs.includes(field) || !field.value.trim() || !datalist.options.length){hide();return;}
    const items=[...datalist.options].slice(0,12).map(opt=>{
      const b=document.createElement('button');
      b.type='button';b.textContent=opt.value;
      b.onclick=()=>{
        field.value=opt.value;
        field.dispatchEvent(new Event('input',{bubbles:true}));
        field.blur();hide();
      };
      return b;
    });
    tray.replaceChildren(...items);
    tray.style.top=(field.getBoundingClientRect().bottom-tray.parentElement.getBoundingClientRect().top+4)+'px';
    tray.hidden=false;
  }).observe(datalist,{childList:true});
  window.closeTransitPanel=()=>{
    if(!tray.hidden){hide();return true;}
    if(!document.getElementById('itinerary').hidden){document.getElementById('close-side').click();return true;}
    if(document.getElementById('map-panel').classList.contains('expanded')){
      document.getElementById('expand-map').click();return true;
    }
    if(demo){location.replace('/');return true;}
    return false;
  };
  const map=document.getElementById('map-panel');
  if(demo){
    const line=document.createElement('div');
    line.className='phone-archive';
    line.textContent='历史演示 · 归档班次';
    const leave=document.createElement('button');
    leave.type='button';leave.textContent='退出示例';
    leave.onclick=()=>location.replace('/');
    line.append(leave);
    map.prepend(line);
  }
  const stamp=document.getElementById('stamp');
  const phoneTime=document.createElement('strong');
  phoneTime.className='phone-time';
  document.getElementById('route-tabs').before(phoneTime);
  new MutationObserver(()=>{phoneTime.textContent=stamp.textContent;}).observe(stamp,{childList:true,subtree:true});
  new MutationObserver(()=>{
    if(map.querySelector('#route-tabs button') && !document.getElementById('route-tabs').hidden &&
       !document.body.classList.contains('map-open')){
      requestAnimationFrame(()=>map.scrollIntoView({block:'start'}));
    }
  }).observe(document.getElementById('route-tabs'),{childList:true});
})();
