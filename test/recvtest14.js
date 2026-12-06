const http=require('http'),fs=require('fs'),puppeteer=require('puppeteer');
const HTML=fs.readFileSync(process.env.RECV,'utf8');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
(async()=>{
 const b=await puppeteer.launch({headless:'new',args:['--no-sandbox']});
 const gen=await b.newPage(); await gen.setViewport({width:720,height:1280});
 await gen.setContent(`<body style="margin:0;background:linear-gradient(160deg,#12233f,#0a1120);height:1280px">
   <div style="font:600 92px sans-serif;color:#fff;padding:70px 60px">9:41</div>
   <div style="margin:110px 60px;height:640px;border-radius:26px;background:linear-gradient(120deg,#3b7dff,#38d39f)"></div></body>`);
 const jpeg=await gen.screenshot({type:'jpeg',quality:80});

 let running=false, streamMode='ok';
 const server=http.createServer((req,res)=>{
   const u=req.url.split('?')[0];
   if(u==='/api/status'||u==='/stats'){
     res.writeHead(200,{'Content-Type':'application/json'});
     res.end(JSON.stringify({running,w:720,h:1280,fps:15,kbps:1800,clients:running?1:0,port:8080,version:'1.4.0',error:null}));return;}
   if(u==='/frame.jpg'){
     if(!running){res.writeHead(204);res.end();return;}
     res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':jpeg.length,'Cache-Control':'no-store'});res.end(jpeg);return;}
   if(u==='/stream'){
     if(streamMode==='404'){res.writeHead(404);res.end();return;}
     if(!running){res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe'});return;} // 挂起模拟无帧
     res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe','Cache-Control':'no-store'});
     const t=setInterval(()=>{res.write('--carcastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+jpeg.length+'\r\n\r\n');res.write(jpeg);res.write('\r\n');},120);
     req.on('close',()=>clearInterval(t));return;}
   res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);
 });
 await new Promise(r=>server.listen(8131,'127.0.0.1',r));

 const p=await b.newPage(); await p.setViewport({width:1440,height:900});
 const errs=[]; p.on('pageerror',e=>errs.push(e.message));
 await p.goto('http://127.0.0.1:8131/',{waitUntil:'load'});
 await sleep(2600);
 const s1=await p.evaluate(()=>({state:document.querySelector('#cStateText').textContent,
   tip:getComputedStyle(document.querySelector('#tip')).display!=='none',
   visible:document.querySelector('#screen').classList.contains('on')}));
 running=true;                       // 手机开始采集
 await sleep(3200);
 const s2=await p.evaluate(()=>{const i=document.querySelector('#screen');
   const bar=document.querySelector('#bar').getBoundingClientRect();
   const btn=document.querySelector('#bContain').getBoundingClientRect();
   return {visible:i.classList.contains('on'),nw:i.naturalWidth,nh:i.naturalHeight,
     state:document.querySelector('#cStateText').textContent,
     barRight:Math.round(window.innerWidth-bar.right),barBottom:Math.round(window.innerHeight-bar.bottom),
     btnW:Math.round(btn.width),btnH:Math.round(btn.height)};});
 await p.screenshot({path:'../out/v14_stream.png'});
 streamMode='404';                   // 模拟内核不支持 multipart
 await p.evaluate(()=>document.querySelector('#bReconnect').click());
 await sleep(4000);
 const s3=await p.evaluate(()=>({visible:document.querySelector('#screen').classList.contains('on'),
   state:document.querySelector('#cStateText').textContent,nw:document.querySelector('#screen').naturalWidth}));
 await p.screenshot({path:'../out/v14_poll.png'});
 running=false;                      // 手机停止采集
 await sleep(3200);
 const s4=await p.evaluate(()=>({state:document.querySelector('#cStateText').textContent,
   tip:getComputedStyle(document.querySelector('#tip')).display!=='none'}));
 console.log(JSON.stringify({s1,s2,s3,s4,errs},null,1));
 await b.close(); server.close();
})().catch(e=>{console.error('ERR',e);process.exit(1)});
