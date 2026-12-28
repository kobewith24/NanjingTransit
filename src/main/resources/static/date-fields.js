// Keep the browser's date picker and the original ISO value for submission.
// The text editor owns the visible placeholder, including while it has focus.
const dateFields = (() => {
  const fields=new WeakMap();
  let seq=0;
  const two=value=>String(value).padStart(2,'0');
  function canonical(kind,raw){
    const cleaned=raw.normalize('NFKC').trim().replace(/[年./]/g,'-').replace('月','-')
      .replace('日',' ').replace('时',':').replace('分','').replace(/\s+/g,' ');
    const parts=kind==='time' ? ['',cleaned] : cleaned.trim().split(/[T ]/);
    const [day,clock]=parts;
    if(parts.length!==(kind==='date'?1:2))return null;
    const d=kind==='time'?null:/^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec(day);
    const t=kind==='date'?null:/^(\d{1,2}):(\d{1,2})(?::(\d{1,2}))?$/.exec(clock);
    if(kind!=='time'&&!d || kind!=='date'&&!t)return null;
    const date=d?[d[1],two(d[2]),two(d[3])].join('-'):'';
    const time=t?two(t[1])+':'+two(t[2])+(t[3]?':'+two(t[3]):''):'';
    return [date,time].filter(Boolean).join('T');
  }
  function sync(input){
    const text=fields.get(input);
    if(!text)return;
    text.disabled=input.disabled;
    text.required=input.required;
    text.value=input.value.replace('T',' ');
    text.setCustomValidity('');
  }
  function mount(input,prompt){
    if(fields.has(input))return;
    const label=input.parentElement;
    const title=label.firstChild.textContent.trim();
    const row=document.createElement('div'),box=document.createElement('div');
    row.className='date-row '+label.className;
    if(label.id){row.id=label.id;label.removeAttribute('id')}
    row.hidden=label.hidden;label.hidden=false;label.className='';
    const display=document.createElement('input');
    display.type='text';display.id='local-date-'+(++seq);
    display.placeholder=prompt;display.className='date-text';display.maxLength=32;
    display.autocomplete='off';display.spellcheck=false;
    display.title=input.type==='date'?'选择日期，或输入如 2026-12-14':
      input.type==='time'?'选择时间，或输入如 16:45':'选择日期和时间，或输入如 2026-12-14 15:44';
    const icon=document.createElementNS('http://www.w3.org/2000/svg','svg');
    icon.setAttribute('viewBox','0 0 24 24');icon.setAttribute('aria-hidden','true');
    const path=document.createElementNS(icon.namespaceURI,'path');
    path.setAttribute('d',input.type==='time'?'M12 3a9 9 0 1 0 .1 0 M12 7v5l3 2':
      'M7 3v4m10-4v4M3 10h18M5 5h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2M8 14h1m3 0h1m3 0h.1M8 17h1m3 0h1');
    icon.append(path);
    label.before(row);row.append(label,box);label.htmlFor=display.id;
    box.className='date-box';box.append(display,icon,input);
    input.classList.add('date-picker');input.setAttribute('aria-label','选择'+title);
    input.title='选择'+title;
    if(typeof input.showPicker==='function'){
      input.tabIndex=-1;
      display.setAttribute('aria-keyshortcuts','Alt+ArrowDown F4');
    }
    fields.set(input,display);
    sync(input);
    const picker=()=>{
      if(input.disabled||typeof input.showPicker!=='function')return false;
      try { input.showPicker();return true }catch{return false}
    };
    input.addEventListener('click',e=>{if(picker())e.preventDefault()});
    display.addEventListener('click',()=>{if(!display.value)picker()});
    display.addEventListener('keydown',e=>{
      if((e.key==='ArrowDown'&&e.altKey||e.key==='F4')&&picker())e.preventDefault();
    });
    let typing=false;
    input.addEventListener('input',()=>{if(!typing)sync(input)});
    input.addEventListener('change',()=>sync(input));
    display.addEventListener('input',e=>{
      e.stopPropagation();
      const raw=display.value.trim();
      input.value=canonical(input.type,raw)||'';
      display.setCustomValidity(raw&&(!input.value||input.validity.stepMismatch)?'请核对日期和时间，或点击右侧图标选择。':'');
      // Notify existing code without changing what the person is typing.
      typing=true;
      try{input.dispatchEvent(new Event('input',{bubbles:true}))}
      finally{typing=false}
    });
    display.addEventListener('change',e=>{
      e.stopPropagation();
      if(typing||!display.validity.valid)return;
      sync(input);
      input.dispatchEvent(new Event('change',{bubbles:true}));
    });
    input.addEventListener('invalid',e=>{
      e.preventDefault();
      display.setCustomValidity('请核对时间精度，或点击右侧图标选择。');
      display.reportValidity();
    });
  }
  return {mount,sync};
})();
