const http=require('http'),fs=require('fs'),puppeteer=require('puppeteer');
const HTML=fs.readFileSync(process.env.RECV,'utf8');
(async()=>{
 const b=await puppeteer.launch({headless:'new',args:['--no-sandbox','--autoplay-policy=no-user-gesture-required']});
 const gen=await b.newPage(); await gen.setViewport({width:720,height:1280});
 await gen.setContent(`<body style="margin:0;background:linear-gradient(160deg,#12233f,#0a1120);height:1280px;overflow:hidden">
   <div style="font:600 92px -apple-system,sans-serif;color:#fff;padding:70px 60px">9:41</div>
   <div style="font:400 32px sans-serif;color:#9fb3d0;padding:0 60px">模拟手机屏 720x1280</div>
   <div style="margin:110px 60px;height:640px;border-radius:26px;background:linear-gradient(120deg,#3b7dff,#38d39f)"></div>
   <div style="font:400 30px sans-serif;color:#7f8ea6;padding:20px 60px">Home · Weather · Maps</div></body>`);
 const jpeg=await gen.screenshot({type:'jpeg',quality:80});
 let mode='stream';
 const server=http.createServer((req,res)=>{
   const u=req.url.split('?')[0];
   if(u==='/stats'){res.writeHead(200,{'Content-Type':'application/json'});res.end(JSON.stringify({running:true,w:720,h:1280,fps:15,kbps:1800,clients:1,error:null}));return;}
   if(u==='/frame.jpg'){res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':jpeg.length,'Cache-Control':'no-store'});res.end(jpeg);return;}
   if(u==='/stream'){
     if(mode!=='stream'){res.writeHead(404);res.end();return;}
     res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--licastframe','Cache-Control':'no-store'});
     const t=setInterval(()=>{res.write('--licastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+jpeg.length+'\r\n\r\n');res.write(jpeg);res.write('\r\n');},120);
     req.on('close',()=>clearInterval(t));return;
   }
   res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);
 });
 await new Promise(r=>server.listen(8123,'127.0.0.1',r));
 async function check(name){
   const p=await b.newPage(); await p.setViewport({width:1440,height:900});
   const errs=[]; p.on('pageerror',e=>errs.push(e.message));
   await p.goto('http://127.0.0.1:8123/',{waitUntil:'load'});
   await new Promise(r=>setTimeout(r,3500));
   const s1=await p.evaluate(()=>{const i=document.getElementById('screen');return{visible:i.classList.contains('on'),nw:i.naturalWidth,nh:i.naturalHeight,
     state:document.getElementById('cStateText').textContent,stat:document.getElementById('cStat').textContent,
     tip:getComputedStyle(document.getElementById('tip')).display}});
   await p.screenshot({path:'../out/recv_'+name+'_contain.png'});
   await p.click('#bRotate'); await new Promise(r=>setTimeout(r,700));
   const s2=await p.evaluate(()=>{const i=document.getElementById('screen');const r=i.getBoundingClientRect();
     return{transform:getComputedStyle(i).transform,w:Math.round(r.width),h:Math.round(r.height)}});
   await p.screenshot({path:'../out/recv_'+name+'_rotate.png'});
   console.log(name,JSON.stringify({s1,s2,errs}));
   await p.close();
 }
 await check('stream');
 mode='poll';
 await check('poll');
 await b.close(); server.close();
})().catch(e=>{console.error('ERR',e);process.exit(1)});
