const puppeteer=require('puppeteer');
const BASE='http://127.0.0.1:8080/';
const ROOM='900166';
const clickBtn=async(p,word)=>{const r=await p.evaluate((w)=>{
  const btns=Array.from(document.querySelectorAll('button,a,[role=button]'));
  const cand=btns.filter(b=>(b.innerText||'').includes(w)&&b.getBoundingClientRect().width>0)
                 .sort((a,b)=>a.innerText.length-b.innerText.length);
  if(!cand.length) return null; const t=cand[0].innerText.trim().slice(0,40); cand[0].click(); return t;},word); return r;};
(async()=>{
const b=await puppeteer.launch({headless:'new',args:['--no-sandbox','--autoplay-policy=no-user-gesture-required',
 '--use-fake-ui-for-media-stream','--enable-usermedia-screen-capturing',
 '--auto-select-desktop-capture-source=Entire screen','--window-size=1280,800']});
const errs=[];
const car=await b.newPage(); await car.setViewport({width:1440,height:900});
car.on('pageerror',e=>errs.push('car:'+e.message));
await car.goto(BASE+'#/car?room='+ROOM,{waitUntil:'networkidle2'});
await new Promise(r=>setTimeout(r,3500));
const snd=await b.newPage(); await snd.setViewport({width:430,height:920});
snd.on('pageerror',e=>errs.push('send:'+e.message));
await snd.goto(BASE+'#/send?room='+ROOM,{waitUntil:'networkidle2'});
await new Promise(r=>setTimeout(r,2500));
await snd.evaluate((r)=>{const ins=Array.from(document.querySelectorAll('input'));
 ins.forEach((i,k)=>{i.focus();i.value=r[k]||'';i.dispatchEvent(new Event('input',{bubbles:true}));});},ROOM);
await new Promise(r=>setTimeout(r,2500));
console.log('click 采集整屏 ->', await clickBtn(snd,'采集整屏'));
await new Promise(r=>setTimeout(r,9000));
const st=await car.evaluate(()=>{const v=document.querySelector('video');
 return {videos:document.querySelectorAll('video').length,ready:v?v.readyState:0,w:v?v.videoWidth:0,h:v?v.videoHeight:0,
  status:(document.body.innerText.match(/投屏中|等待手机接入|连接断开/g)||[]).join(','),
  stat:(document.body.innerText.match(/\d+×\d+ · \d+ fps[^\n]{0,20}/)||[])[0]||null};});
console.log('CAR-CAPTURE', JSON.stringify(st));
await car.screenshot({path:'../out/cap_car.png'});
console.log('ERR', JSON.stringify(errs.slice(0,4)));
await b.close();})();
