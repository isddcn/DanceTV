'use strict';
(() => {
  const list=document.querySelector('#versionOrder'), status=document.querySelector('#versionOrderStatus');
  if(!list||!status)return;
  const enabled=()=>Array.from(list.querySelectorAll(':scope > .version-item[data-enabled="1"]'));
  let dragged=null, original=[], moved=false, touched=false, lastSave=Promise.resolve();
  function say(message,error=false){status.textContent=message;status.classList.toggle('is-error',error)}
  function snapshot(){return enabled().map(e=>e.dataset.versionId)}
  function restore(ids){const items=new Map(enabled().map(e=>[e.dataset.versionId,e]));const firstPending=list.querySelector(':scope > .version-item[data-enabled="0"]');for(const id of ids){const node=items.get(id);if(node)list.insertBefore(node,firstPending)}}
  function save(){const ids=snapshot();say('正在保存顺序…');lastSave=lastSave.catch(()=>{}).then(async()=>{const body=new URLSearchParams({op:'versions_reorder',csrf:list.dataset.csrf,version_order:JSON.stringify(ids)});const r=await fetch('?action=admin',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded;charset=UTF-8'},body});let data;try{data=await r.json()}catch(_){throw new Error('保存失败，请刷新后重试');}if(!r.ok||!data.ok)throw new Error(data.error||'保存失败，请重试');const nodes=new Map(enabled().map(e=>[e.dataset.versionId,e]));ids.forEach((id,i)=>{const field=nodes.get(id)?.querySelector('input[name=version_sort]');if(field)field.value=String(i+1)});say('顺序已保存');}).catch(err=>{say(err.message,true)});}
  function moveNear(target,y){if(!dragged||!target||target===dragged||target.dataset.enabled!=='1')return;const rect=target.getBoundingClientRect();list.insertBefore(dragged,y<rect.top+rect.height/2?target:target.nextSibling);moved=true;}
  list.addEventListener('click',event=>{const btn=event.target.closest('[data-move]');if(!btn)return;event.preventDefault();event.stopPropagation();const row=btn.closest('.version-item');const items=enabled();const i=items.indexOf(row), j=btn.dataset.move==='up'?i-1:i+1;if(i<0||j<0||j>=items.length)return;list.insertBefore(row,j<i?items[j]:items[j].nextSibling);save();});
  list.addEventListener('dragstart',event=>{const handle=event.target.closest('.version-drag-handle');if(!handle)return;dragged=handle.closest('.version-item');original=snapshot();moved=false;touched=false;dragged.classList.add('is-dragging');event.dataTransfer.effectAllowed='move';event.dataTransfer.setData('text/plain',dragged.dataset.versionId);});
  list.addEventListener('dragover',event=>{if(!dragged||touched)return;event.preventDefault();moveNear(event.target.closest('.version-item'),event.clientY);});
  list.addEventListener('drop',event=>{if(!dragged||touched)return;event.preventDefault();dragged.classList.remove('is-dragging');dragged=null;if(moved)save();});
  list.addEventListener('dragend',()=>{if(!dragged||touched)return;dragged.classList.remove('is-dragging');dragged=null;if(moved)restore(original);});
  list.addEventListener('pointerdown',event=>{if(event.pointerType==='mouse')return;const handle=event.target.closest('.version-drag-handle');if(!handle)return;event.preventDefault();dragged=handle.closest('.version-item');original=snapshot();moved=false;touched=true;dragged.classList.add('is-dragging');handle.setPointerCapture(event.pointerId);});
  list.addEventListener('pointermove',event=>{if(!dragged||!touched)return;event.preventDefault();const target=document.elementFromPoint(event.clientX,event.clientY)?.closest('.version-item');moveNear(target,event.clientY);});
  function finishTouch(){if(!dragged||!touched)return;dragged.classList.remove('is-dragging');dragged=null;touched=false;if(moved)save();}
  list.addEventListener('pointerup',finishTouch);list.addEventListener('pointercancel',()=>{if(!dragged||!touched)return;dragged.classList.remove('is-dragging');dragged=null;touched=false;if(moved)restore(original);});
})();
