// 交互回归：默认不碰投屏（不开控制时不发 /input），开控制后 tap/swipe 坐标正确，
// 旋转 90° 后坐标反向映射正确；顺带确认画面仍在正常播放。
const http=require('http'),fs=require('fs'),puppeteer=require('puppeteer');
const HTML=fs.readFileSync(process.env.RECV,'utf8');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
(async()=>{
 const b=await puppeteer.launch({headless:'new',args:['--no-sandbox']});
 const mk=async(w,h,bg,txt)=>{const p=await b.newPage();await p.setViewport({width:w,height:h});
   await p.setContent(`<body style="margin:0;background:${bg};width:${w}px;height:${h}px"><div style="font:700 60px sans-serif;color:#fff;padding:40px">${txt}</div></body>`);
   const j=await p.screenshot({type:'jpeg',quality:80,clip:{x:0,y:0,width:w,height:h}});await p.close();return j;};
 const FRAME=await mk(1080,498,'#20406a','LIVE');
 let inputs=[], seq=0, ctrlOn=true;
 const server=http.createServer((req,res)=>{
   const u=req.url.split('?')[0];
   if(u==='/api/status'||u==='/stats'){res.writeHead(200,{'Content-Type':'application/json'});
     res.end(JSON.stringify({running:true,w:1080,h:498,fps:20,kbps:2000,clients:1,port:8080,sslPort:8080,
       seq:++seq,version:'1.8.0',error:null,ctrl:ctrlOn,inputs:inputs.length,shotW:1080,shotH:2340}));return;}
   if(u==='/input'){
     let body='';
     req.on('data',c=>body+=c);
     req.on('end',()=>{
       let j={}; try{j=JSON.parse(body);}catch(e){j={k:'bad'};}
       inputs.push({j, at:Date.now(), ctrl:ctrlOn});
       res.writeHead(200,{'Content-Type':'application/json'});
       res.end(JSON.stringify(ctrlOn?{ok:true}:{ok:false,err:'noctrl'}));
     });
     return;
   }
   if(u==='/frame.jpg'){res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':FRAME.length});res.end(FRAME);return;}
   if(u==='/stream'){res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe'});
     const t=setInterval(()=>{res.write('--carcastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+FRAME.length+'\r\n\r\n');res.write(FRAME);res.write('\r\n');},80);
     req.on('close',()=>clearInterval(t));return;}
   res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);
 });
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const p=await b.newPage(); await p.setViewport({width:1440,height:900});
 const errs=[]; p.on('pageerror',e=>errs.push(e.message));
 await p.goto('http://127.0.0.1:'+server.address().port+'/',{waitUntil:'load'});
 await sleep(2200);

 const out={};
 const drag=async (x0,y0,x1,y1)=>{await p.evaluate(async (x0,y0,x1,y1)=>{
   const st=document.getElementById('stage');
   const fire=(type,x,y)=>{const ev=new PointerEvent(type,{pointerId:1,pointerType:'touch',clientX:x,clientY:y,bubbles:true,cancelable:true,isPrimary:true});st.dispatchEvent(ev);};
   fire('pointerdown',x0,y0);
   for(let i=1;i<=8;i++){fire('pointermove',x0+(x1-x0)*i/8,y0+(y1-y0)*i/8);await new Promise(r=>setTimeout(r,20));}
   fire('pointerup',x1,y1);
 },x0,y0,x1,y1);await sleep(350);};

 const stageBox=await p.evaluate(()=>{const r=document.getElementById('stage').getBoundingClientRect();
   return {x:r.left,y:r.top,w:r.width,h:r.height};});
 const before=inputs.length;

 // ① 不开控制：点一下点 + 拖动，都不应发 /input
 await p.mouse.click(stageBox.x+stageBox.w*0.5, stageBox.y+stageBox.h*0.5);
 await sleep(200);
 await p.mouse.move(stageBox.x+300, stageBox.y+300);
 await p.mouse.down();
 await p.mouse.move(stageBox.x+420, stageBox.y+340,{steps:6});
 await p.mouse.up();
 await sleep(300);
 out.noCtrlInputs=inputs.length-before;

 // ② 开控制后 tap（点在画面正中）
 await p.evaluate(()=>document.getElementById('bCtrl').click());
 await sleep(300);
 await p.mouse.click(stageBox.x+stageBox.w*0.5, stageBox.y+stageBox.h*0.5);
 await sleep(350);
 const lastTap=inputs[inputs.length-1];
 out.tap={sent:!!lastTap, body:lastTap&&lastTap.j};

 // ③ 开控制后 swipe
 const n0=inputs.length;
 await drag(stageBox.x+stageBox.w*0.3, stageBox.y+stageBox.h*0.35,
            stageBox.x+stageBox.w*0.7, stageBox.y+stageBox.h*0.6);
 out.swipe={sent:inputs.length>n0, body:inputs[inputs.length-1]&&inputs[inputs.length-1].j};

 // ④ 旋转 90° 后再 tap：坐标应做反向旋转
 await p.evaluate(()=>document.getElementById('bRotate').click());
 await sleep(500);
 const n1=inputs.length;
 await drag(stageBox.x+stageBox.w*0.5, stageBox.y+stageBox.h*0.5,
            stageBox.x+stageBox.w*0.5, stageBox.y+stageBox.h*0.5);
 out.rotTap={sent:inputs.length>n1, body:inputs[inputs.length-1]&&inputs[inputs.length-1].j};
 out.rotRect=await p.evaluate(()=>{const im=document.getElementById('screen');const r=im.getBoundingClientRect();
   return {l:Math.round(r.left),t:Math.round(r.top),w:Math.round(r.width),h:Math.round(r.height),nw:im.naturalWidth,nh:im.naturalHeight};});

 // ⑤ 画面仍在播放（未开控制时的双击只缩放，不影响投屏）
 const vis=await p.evaluate(()=>{const im=document.getElementById('screen');
   return {on:im.classList.contains('on'), nw:im.naturalWidth, ctrl:document.getElementById('bCtrl').textContent};});
 out.screen=vis; out.errs=errs;
 console.log(JSON.stringify(out,null,1));
 await b.close(); server.close();
})().catch(e=>{console.error('FAIL',e);process.exit(1)});
