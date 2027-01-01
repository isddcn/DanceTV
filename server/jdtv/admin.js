'use strict';
try { document.documentElement.dataset.mode=localStorage.getItem('jdtv-mode')||'light'; } catch (_) {}
const tabs=Array.from(document.querySelectorAll('[data-admin-tab]'));
const groups=Array.from(document.querySelectorAll('[data-admin-group]'));
if(tabs.length){
 const valid=new Set(tabs.map(button=>button.dataset.adminTab));
 let current='home';
 try { const saved=sessionStorage.getItem('jdtv-admin-section');if(valid.has(saved))current=saved; } catch (_) {}
 function activate(group){
  if(!valid.has(group))return;
  tabs.forEach(button=>{const active=button.dataset.adminTab===group;button.classList.toggle('is-active',active);button.setAttribute('aria-pressed',String(active));});
  groups.forEach(panel=>{panel.hidden=panel.dataset.adminGroup!==group;});
  try { sessionStorage.setItem('jdtv-admin-section',group); } catch (_) {}
 }
 tabs.forEach(button=>button.addEventListener('click',()=>activate(button.dataset.adminTab)));
 activate(current);
}

// Keep each visible card in the earliest available column, including after expansion.
(function(){
 const grid=document.querySelector('.admin-grid');if(!grid||!('ResizeObserver' in window))return;
 const cards=Array.from(grid.querySelectorAll(':scope > .panel'));
 const desktop=window.matchMedia('(min-width: 761px)');let scheduled=0;
 function layout(){scheduled=0;if(!desktop.matches){grid.classList.remove('is-masonry');cards.forEach(card=>card.style.removeProperty('grid-row-end'));return;}
  grid.classList.add('is-masonry');
  for(const card of cards){if(card.hidden)continue;const height=card.getBoundingClientRect().height;const span=Math.max(1,Math.ceil((height+18)/4));if(card.style.gridRowEnd!=='span '+span)card.style.gridRowEnd='span '+span;}
 }
 function schedule(){if(!scheduled)scheduled=requestAnimationFrame(layout)}
 const observer=new ResizeObserver(schedule);cards.forEach(card=>observer.observe(card));
 tabs.forEach(tab=>tab.addEventListener('click',schedule));window.addEventListener('resize',schedule);grid.addEventListener('toggle',schedule,true);schedule();
})();
