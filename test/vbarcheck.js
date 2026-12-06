// 竖屏/横屏工具条布局回归：
//  竖屏画面 → 工具条竖排贴右，且与画面不相交；横屏画面 → 保持底部横排
//  另验证「复位」会把缩放/旋转/模式一起还原（不再是无反应的按钮）
const http=require('http'),fs=require('fs'),puppeteer=require('puppeteer');
const HTML=fs.readFileSync(process.env.RECV,'utf8');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
(async()=>{
 const b=await puppeteer.launch({headless:'new',args:['--no-sandbox']});
 const mk=async(w,h,bg,txt)=>{const p=await b.newPage();await p.setViewport({width:w,height:h});
   await p.setContent(`<body style="margin:0;background:${bg};width:${w}px;height:${h}px"><div style="font:700 60px sans-serif;color:#fff;padding:40px">${txt}</div></body>`);
   const j=await p.screenshot({type:'jpeg',quality:80,clip:{x:0,y:0,width:w,height:h}});await p.close();return j;};
 const PORT=await mk(1080,2340,'#1a3550','PORTRAIT');
 const LAND=await mk(1080,498,'#20406a','LAND');
 const out={};
 const run=async(tag,frame,fw,fh,vp)=>{
   let seq=0;
   const server=http.createServer((req,res)=>{
     const u=req.url.split('?')[0];
     if(u==='/api/status'||u==='/stats'){res.writeHead(200,{'Content-Type':'application/json'});
       res.end(JSON.stringify({running:true,w:fw,h:fh,fps:20,kbps:2000,clients:1,port:8080,sslPort:8080,
         seq:++seq,version:'1.8.3',error:null,ctrl:true,inputs:0,shotW:fw,shotH:fh}));return;}
     if(u==='/frame.jpg'){res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':frame.length});res.end(frame);return;}
     if(u==='/stream'){res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe'});
       const t=setInterval(()=>{res.write('--carcastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+frame.length+'\r\n\r\n');res.write(frame);res.write('\r\n');},80);
       req.on('close',()=>clearInterval(t));return;}
     res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);});
   await new Promise(r=>server.listen(0,'127.0.0.1',r));
   const p=await b.newPage(); await p.setViewport(vp);
   const errs=[]; p.on('pageerror',e=>errs.push(e.message));
   await p.goto('http://127.0.0.1:'+server.address().port+'/',{waitUntil:'load'});
   await sleep(2600);
   const m=await p.evaluate(()=>{
     const bar=document.getElementById('bar'), im=document.getElementById('screen');
     const br=bar.getBoundingClientRect(), ir=im.getBoundingClientRect();
     const cs=getComputedStyle(bar);
     const overlap = !(br.right<=ir.left || br.left>=ir.right || br.bottom<=ir.top || br.top>=ir.bottom);
     const st=document.getElementById('stage').getBoundingClientRect();
     return {vbar:document.body.classList.contains('vbar'),
             dir:cs.flexDirection, inlineDir:bar.style.flexDirection||'(none)',
             gapCss:cs.gap, btnH:Math.round((document.querySelectorAll('#bar button')[0]||{getBoundingClientRect:()=>({height:0})}).getBoundingClientRect().height),
             btnGaps:(function(){var bs=[].slice.call(document.querySelectorAll('#bar button'));
                       return bs.slice(1).map(function(b,i){return +(b.getBoundingClientRect().top-bs[i].getBoundingClientRect().bottom).toFixed(1);});})(),
             barBottom:Math.round(br.bottom), stageH:Math.round(st.height),
             topRatio:+(br.top/st.height).toFixed(3),
             buttons:Array.prototype.slice.call(document.querySelectorAll('#bar button')).map(function(b){return b.textContent.trim();}),
             bar:{x:Math.round(br.left),y:Math.round(br.top),w:Math.round(br.width),h:Math.round(br.height)},
             img:{x:Math.round(ir.left),y:Math.round(ir.top),w:Math.round(ir.width),h:Math.round(ir.height)},
             overlap:overlap};
   });
   out[tag]=m; out[tag].errs=errs;
   await p.close(); server.close();
 };
 await run('portrait_frame',PORT,1080,2340,{width:2880,height:1620});
 await run('landscape_frame',LAND,1080,498,{width:2880,height:1620});

 // 复位按钮：先放大 + 旋转，再点复位，应全部回到默认
 let seq2=0;
 const server=http.createServer((req,res)=>{
   const u=req.url.split('?')[0];
   if(u==='/api/status'||u==='/stats'){res.writeHead(200,{'Content-Type':'application/json'});
     res.end(JSON.stringify({running:true,w:1080,h:498,fps:20,kbps:2000,clients:1,port:8080,sslPort:8080,
       seq:++seq2,version:'1.8.3',error:null,ctrl:true,inputs:0,shotW:1080,shotH:2340}));return;}
   if(u==='/frame.jpg'){res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':LAND.length});res.end(LAND);return;}
   if(u==='/stream'){res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe'});
     const t=setInterval(()=>{res.write('--carcastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+LAND.length+'\r\n\r\n');res.write(LAND);res.write('\r\n');},80);
     req.on('close',()=>clearInterval(t));return;}
   res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);});
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const p=await b.newPage(); await p.setViewport({width:1440,height:900});
 await p.goto('http://127.0.0.1:'+server.address().port+'/',{waitUntil:'load'});
 await sleep(2400);
 await p.evaluate(()=>{document.getElementById('bRotate').click();});
 await sleep(300);
 await p.evaluate(()=>{document.getElementById('bCover').click();});
 await sleep(300);
 // 双击放大
 const box=await p.evaluate(()=>{const r=document.getElementById('stage').getBoundingClientRect();return {x:r.left+r.width/2,y:r.top+r.height/2};});
 await p.mouse.click(box.x,box.y); await sleep(120); await p.mouse.click(box.x,box.y);
 await sleep(400);
 const mid=await p.evaluate(()=>({zoom:document.getElementById('zoom').style.transform,
   rot:document.getElementById('screen').style.transform, mode:document.getElementById('bCover').className==='act'?'cover':'contain'}));
 await p.evaluate(()=>{document.getElementById('bReset').click();});
 await sleep(600);
 const after=await p.evaluate(()=>({zoom:document.getElementById('zoom').style.transform,
   rot:document.getElementById('screen').style.transform, mode:document.getElementById('bCover').className==='act'?'cover':'contain',
   act:document.getElementById('bContain').className==='act'}));
 out.reset={before:mid, after:after};
 await p.close(); server.close();
 console.log(JSON.stringify(out,null,1));
 await b.close();
})().catch(e=>{console.error('FAIL',e);process.exit(1)});
