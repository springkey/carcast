// 闪烁回归：模拟"只能逐帧轮询"的车机（/stream 404），采样显示层亮度，
// 统计中途出现"黑屏"（画面不可见）的次数。同时跑一次"流中断→看门狗重连"场景。
const http=require('http'),fs=require('fs'),puppeteer=require('puppeteer');
const HTML=fs.readFileSync(process.env.RECV,'utf8');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
(async()=>{
 const b=await puppeteer.launch({headless:'new',args:['--no-sandbox']});
 const mk=async(w,h,bg,txt)=>{const p=await b.newPage();await p.setViewport({width:w,height:h});
   await p.setContent(`<body style="margin:0;background:${bg};width:${w}px;height:${h}px"><div style="font:700 60px sans-serif;color:#fff;padding:40px">${txt}</div></body>`);
   const j=await p.screenshot({type:'jpeg',quality:80,clip:{x:0,y:0,width:w,height:h}});await p.close();return j;};
 const FRAME=await mk(1080,498,'#f2f2f2','LIVE');   // 亮底，便于区分"黑屏"
 const out={};
 // 采样器：把显示层画进 8x8 canvas 读平均亮度（黑屏≈0）
 const sampler=()=>{window.__s=[];const c=document.createElement('canvas');c.width=c.height=8;const x=c.getContext('2d');
   setInterval(()=>{const im=document.querySelector('#screen');let lum=-1;
     try{x.clearRect(0,0,8,8);x.drawImage(im,0,0,8,8);const d=x.getImageData(0,0,8,8).data;let s=0;
       for(let i=0;i<d.length;i+=4)s+=d[i]*0.3+d[i+1]*0.6+d[i+2]*0.1;lum=s/(d.length/4);}catch(e){lum=-2}
     window.__s.push({t:Date.now(),lum:Math.round(lum),on:im.classList.contains('on'),
                      op:+getComputedStyle(im).opacity,nw:im.naturalWidth});},80);};

 const run=async(tag,{streamMode,call}={})=>{
   let seq=0, callState=call;
   const server=http.createServer((req,res)=>{
     const u=req.url.split('?')[0];
     if(u==='/api/status'||u==='/stats'){res.writeHead(200,{'Content-Type':'application/json'});
       res.end(JSON.stringify({running:callState===false?false:true,w:1080,h:498,fps:20,kbps:2000,clients:1,port:8080,sslPort:8080,seq:++seq,version:'1.7.9',error:null}));return;}
     if(u==='/frame.jpg'){res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':FRAME.length});res.end(FRAME);return;}
     if(u==='/stream'){
       if(streamMode==='404'){res.writeHead(404);res.end();return;}
       if(streamMode==='stall'){res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe'});
         setTimeout(()=>{try{res.end();}catch(e){}},300);return;}   // 立刻收尾，逼出看门狗/降级
       res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe'});
       const t=setInterval(()=>{res.write('--carcastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+FRAME.length+'\r\n\r\n');res.write(FRAME);res.write('\r\n');},80);
       req.on('close',()=>clearInterval(t));return;}
     res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);});
   await new Promise(r=>server.listen(0,'127.0.0.1',r));
   const p=await b.newPage(); await p.setViewport({width:2880,height:1620});
   const errs=[]; p.on('pageerror',e=>errs.push(e.message));
   await p.goto('http://127.0.0.1:'+server.address().port+'/',{waitUntil:'load'});
   await p.evaluate(sampler);
   await sleep(1600);                       // 预热：等首帧出现
   await p.evaluate(()=>{window.__s=[];});  // 只统计稳定播放之后
   await sleep(4200);
   if(call) { callState = call; }           // 可选：中途把手机停掉
   await sleep(1600);
   const s=await p.evaluate(()=>window.__s);
   const dark=s.filter(v=>v.lum>=0 && v.lum<25);
   const invisible=s.filter(v=>!v.on || v.op<0.9);
   out[tag]={samples:s.length,darkFrames:dark.length,invisibleSamples:invisible.length,
             minLum:Math.min.apply(null,s.map(v=>v.lum<0?-1:v.lum)),errs,
             darkWindows:dark.length?[dark[0].t-s[0].t,dark[dark.length-1].t-s[0].t]:[]};
   await p.close(); server.close();
 };
 await run('polling_only',{streamMode:'404'});
 await run('stream_ok',{streamMode:'ok'});
 await run('stream_stall_recover',{streamMode:'stall'});
 console.log(JSON.stringify(out,null,1));
 await b.close();
})().catch(e=>{console.error('FAIL',e);process.exit(1)});
