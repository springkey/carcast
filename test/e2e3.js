const puppeteer=require('puppeteer');
const BASE='http://127.0.0.1:8080/';
const ROOM='900112';
const clickBtn=async(p,w)=>{const r=await p.evaluate((w)=>{
  const btns=Array.from(document.querySelectorAll('button,a,[role=button]'));
  const c=btns.filter(b=>(b.innerText||'').includes(w)&&b.getBoundingClientRect().width>0).sort((a,b)=>a.innerText.length-b.innerText.length);
  if(!c.length) return null; const t=c[0].innerText.trim().slice(0,30); c[0].click(); return t;},w);return r;};
(async()=>{
const b=await puppeteer.launch({headless:'new',args:['--no-sandbox','--autoplay-policy=no-user-gesture-required','--use-fake-ui-for-media-stream']});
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
await new Promise(r=>setTimeout(r,2000));
console.log('demo ->', await clickBtn(snd,'用演示画面'));
await new Promise(r=>setTimeout(r,13000));
const play=await car.evaluate(()=>{
 const v=document.querySelector('video'); const r=v?v.getBoundingClientRect():null;
 const t=document.body.innerText;
 return {videos:document.querySelectorAll('video').length, ready:v?v.readyState:0, w:v?v.videoWidth:0, h:v?v.videoHeight:0,
  rect:r?{x:Math.round(r.x),y:Math.round(r.y),w:Math.round(r.width),h:Math.round(r.height)}:null,
  waitVisible:/房间码|三步极速投屏/.test(t), status:(t.match(/投屏中|等待手机接入|连接断开/g)||[]).join(','),
  stat:(t.match(/\d+×\d+ · \d+ fps · [^\n]{0,12}/)||[])[0]||null,
  dupChip:(t.match(/投屏中/g)||[]).length};
});
console.log('PLAY', JSON.stringify(play));
await car.screenshot({path:'../out/v3_car_play.png'});
console.log('rotate ->', await clickBtn(car,'旋转 90'));
await new Promise(r=>setTimeout(r,1200));
const rot=await car.evaluate(()=>{const v=document.querySelector('video');const r=v.getBoundingClientRect();
 return {rect:{w:Math.round(r.width),h:Math.round(r.height)},transform:getComputedStyle(v).transform.slice(0,40)};});
console.log('ROTATE', JSON.stringify(rot));
await car.screenshot({path:'../out/v3_car_rotate.png'});
await snd.screenshot({path:'../out/v3_send.png',fullPage:false});
console.log('ERR', JSON.stringify(errs.slice(0,4)));
await b.close();})();
