const puppeteer=require('puppeteer');
const BASE='http://127.0.0.1:8080/';
const ROOM='900112';
const clickBtn=async(p,word)=>{const r=await p.evaluate((w)=>{
  const btns=Array.from(document.querySelectorAll('button,a,[role=button]'));
  const cand=btns.filter(b=>(b.innerText||'').includes(w) && b.getBoundingClientRect().width>0)
                 .sort((a,b)=>a.innerText.length-b.innerText.length);
  if(!cand.length) return null; cand[0].click(); return cand[0].innerText.trim().slice(0,40);},word); return r;};
(async()=>{
const b=await puppeteer.launch({headless:'new',args:['--no-sandbox','--autoplay-policy=no-user-gesture-required','--use-fake-ui-for-media-stream']});
const errs=[];
const car=await b.newPage(); await car.setViewport({width:1440,height:900});
car.on('pageerror',e=>errs.push('car:'+e.message));
await car.goto(BASE+'#/car?room='+ROOM,{waitUntil:'networkidle2',timeout:60000});
await new Promise(r=>setTimeout(r,4000));
console.log('CAR hash:', await car.evaluate(()=>location.hash));
console.log('CAR wait text:', (await car.evaluate(()=>document.body.innerText)).match(/等待手机接入|投屏中|连接断开/)?.[0]);

const snd=await b.newPage(); await snd.setViewport({width:430,height:920});
snd.on('pageerror',e=>errs.push('send:'+e.message));
await snd.goto(BASE+'#/send?room='+ROOM,{waitUntil:'networkidle2',timeout:60000});
await new Promise(r=>setTimeout(r,3000));
const filled=await snd.evaluate((r)=>{const ins=Array.from(document.querySelectorAll('input'));
  if(ins.length>=6){ins.forEach((i,k)=>{i.focus();i.value=r[k]||'';i.dispatchEvent(new Event('input',{bubbles:true}));});}
  else if(ins.length){const i=ins[0];i.focus();i.value=r;i.dispatchEvent(new Event('input',{bubbles:true}));}
  return Array.from(document.querySelectorAll('input')).map(i=>i.value).join('');},ROOM);
console.log('SEND inputs =', filled);
await new Promise(r=>setTimeout(r,2500));
console.log('SEND status:', (await snd.evaluate(()=>document.body.innerText)).match(/等待车机端上线|车机在线[^\n]*/)?.[0]);
console.log('click demo ->', await clickBtn(snd,'用演示画面'));
await new Promise(r=>setTimeout(r,14000));
const st=await car.evaluate(()=>{const v=document.querySelector('video');
  return {hash:location.hash, videos:document.querySelectorAll('video').length, ready:v?v.readyState:null,
    w:v?v.videoWidth:0,h:v?v.videoHeight:0,paused:v?v.paused:null,
    status:(document.body.innerText.match(/投屏中|等待手机接入|连接断开|已连接/g)||[]).join(','),
    stats:(document.body.innerText.match(/\d+×\d+[^\n]{0,40}/)||[]).slice(0,2)};});
console.log('CAR', JSON.stringify(st));
const ss=await snd.evaluate(()=>{const v=document.querySelector('video');return{conn:(window.__pc&&window.__pc.connectionState)||null, txt:(document.body.innerText.match(/码率[^\n]{0,30}|帧率[^\n]{0,20}|延迟[^\n]{0,20}/g)||[]).slice(0,4)}});
console.log('SEND-STATE', JSON.stringify(ss));
await car.screenshot({path:'../out/e2e_car_play.png'});
await snd.screenshot({path:'../out/e2e_send.png',fullPage:false});
console.log('ERRORS', JSON.stringify(errs.slice(0,6)));
await b.close();})();
