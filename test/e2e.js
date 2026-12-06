const puppeteer=require('puppeteer');
const URL='http://127.0.0.1:8080/';
const clickText=async(p,words)=>{const ok=await p.evaluate((ws)=>{
  const els=Array.from(document.querySelectorAll('button,a,[role=button],div'));
  for(const w of ws){ for(const e of els){ const t=(e.innerText||'').trim();
    if(t && t.length<60 && t.includes(w)){ const r=e.getBoundingClientRect(); if(r.width>0&&r.height>0){ e.click(); return t; } } } }
  return null;},words); return ok;};
(async()=>{
const b=await puppeteer.launch({headless:'new',args:['--no-sandbox','--autoplay-policy=no-user-gesture-required','--use-fake-ui-for-media-stream','--use-fake-device-for-media-stream']});
const errs=[];
// 车机端
const car=await b.newPage(); await car.setViewport({width:1440,height:900});
car.on('pageerror',e=>errs.push('car:'+e.message));
await car.goto(URL,{waitUntil:'networkidle2',timeout:60000});
await new Promise(r=>setTimeout(r,1500));
console.log('car click ->', await clickText(car,['我是车机']));
await new Promise(r=>setTimeout(r,3500));
const carInfo=await car.evaluate(()=>({hash:location.hash,text:document.body.innerText.slice(0,500)}));
const room=(carInfo.text.match(/\d{6}/)||[])[0];
console.log('ROOM', room, 'hash', carInfo.hash);
await car.screenshot({path:'../out/e2e_car_wait.png'});
// 发送端
const snd=await b.newPage(); await snd.setViewport({width:430,height:920});
snd.on('pageerror',e=>errs.push('send:'+e.message));
await snd.goto(URL,{waitUntil:'networkidle2',timeout:60000});
await new Promise(r=>setTimeout(r,1200));
console.log('send click ->', await clickText(snd,['我是手机']));
await new Promise(r=>setTimeout(r,2500));
const inputs=await snd.evaluate(()=>Array.from(document.querySelectorAll('input')).map(i=>({type:i.type,max:i.maxLength})));
console.log('inputs', JSON.stringify(inputs));
if(room){ await snd.evaluate((r)=>{const ins=Array.from(document.querySelectorAll('input'));
  if(ins.length>=6){ ins.forEach((i,k)=>{i.focus(); i.value=r[k]||''; i.dispatchEvent(new Event('input',{bubbles:true}));}); }
  else if(ins.length>=1){ const i=ins[0]; i.focus(); i.value=r; i.dispatchEvent(new Event('input',{bubbles:true})); i.dispatchEvent(new Event('change',{bubbles:true})); }}, room); }
await new Promise(r=>setTimeout(r,1500));
console.log('click connect ->', await clickText(snd,['连接','开始投屏']));
await new Promise(r=>setTimeout(r,4000));
console.log('click demo ->', await clickText(snd,['演示']));
await new Promise(r=>setTimeout(r,12000));
const st=await car.evaluate(()=>{const v=document.querySelector('video');
  return {videos:document.querySelectorAll('video').length, ready:v?v.readyState:null, w:v?v.videoWidth:0, h:v?v.videoHeight:0,
   paused:v?v.paused:null, text:document.body.innerText.slice(0,300)};});
console.log('CAR-VIDEO', JSON.stringify(st));
await car.screenshot({path:'../out/e2e_car_play.png'});
await snd.screenshot({path:'../out/e2e_send.png',fullPage:true});
console.log('ERRORS', JSON.stringify(errs.slice(0,6)));
await b.close();})();
