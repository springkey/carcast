const puppeteer=require('puppeteer');
const URL='http://127.0.0.1:8080/';
(async()=>{
const b=await puppeteer.launch({headless:'new',args:['--no-sandbox','--autoplay-policy=no-user-gesture-required','--use-fake-ui-for-media-stream']});
const p=await b.newPage(); await p.setViewport({width:1440,height:900});
const errs=[]; p.on('pageerror',e=>errs.push(e.message)); p.on('console',m=>{if(m.type()==='error')errs.push('console:'+m.text())});
await p.goto(URL,{waitUntil:'networkidle2',timeout:60000}).catch(e=>errs.push('goto:'+e.message));
await new Promise(r=>setTimeout(r,3000));
const info=await p.evaluate(()=>({
  title:document.title,
  hash:location.hash,
  text:document.body.innerText.slice(0,700),
  buttons:Array.from(document.querySelectorAll('button,a,[role=button],.role,.card')).map(e=>e.innerText.trim()).filter(Boolean).slice(0,20),
  inputs:Array.from(document.querySelectorAll('input')).length
}));
console.log(JSON.stringify({info,errs:errs.slice(0,8)},null,1));
await p.screenshot({path:'../out/probe_home.png'});
await b.close();})();
