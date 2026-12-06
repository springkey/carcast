const http=require('http'),fs=require('fs'),puppeteer=require('puppeteer');
const HTML=fs.readFileSync(process.env.RECV,'utf8');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
(async()=>{
 const b=await puppeteer.launch({headless:'new',args:['--no-sandbox']});
 // 手机横屏帧 1080x498（比例 2.169）
 const gen=await b.newPage(); await gen.setViewport({width:1080,height:498});
 await gen.setContent('<body style="margin:0;background:#10233d;width:1080px;height:498px"><div style="font:700 58px sans-serif;color:#fff;padding:36px">LANDSCAPE</div></body>');
 const jpeg=await gen.screenshot({type:'jpeg',quality:80,clip:{x:0,y:0,width:1080,height:498}});
 // 手机竖屏帧 1080x2340（比例 0.462），模拟"采集画布还没转过来"
 const gen2=await b.newPage(); await gen2.setViewport({width:540,height:1170});
 await gen2.setContent('<body style="margin:0;background:#123;width:540px;height:1170px"><div style="font:700 40px sans-serif;color:#fff;padding:30px">PORTRAIT</div></body>');
 const jpegP=await gen2.screenshot({type:'jpeg',quality:80,clip:{x:0,y:0,width:540,height:1170}});
 const cases=[
  {tag:'land_frames_on_fullscreen_2880x1620', vp:{width:2880,height:1620}, jpeg, fw:1080, fh:498},
  {tag:'land_frames_on_window_1440x900',      vp:{width:1440,height:900},  jpeg, fw:1080, fh:498},
  {tag:'portrait_frames_on_fullscreen',       vp:{width:2880,height:1620}, jpeg: jpegP, fw:1080, fh:2340}
 ];
 const out={};
 for(const c of cases){
   let seq=0;
   const server=http.createServer((req,res)=>{
     const u=req.url.split('?')[0];
     if(u==='/api/status'||u==='/stats'){
       res.writeHead(200,{'Content-Type':'application/json'});
       res.end(JSON.stringify({running:true,w:c.fw,h:c.fh,fps:20,kbps:2000,clients:1,port:8080,sslPort:8080,seq:++seq,version:'1.7.6',error:null}));return;}
     if(u==='/frame.jpg'){res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':c.jpeg.length});res.end(c.jpeg);return;}
     if(u==='/stream'){
       res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe','Cache-Control':'no-store'});
       const t=setInterval(()=>{res.write('--carcastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+c.jpeg.length+'\r\n\r\n');res.write(c.jpeg);res.write('\r\n');},100);
       req.on('close',()=>clearInterval(t));return;}
     res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);
   });
   await new Promise(r=>server.listen(0,'127.0.0.1',r));
   const port=server.address().port;
   const p=await b.newPage(); await p.setViewport(c.vp);
   const errs=[]; p.on('pageerror',e=>errs.push(e.message));
   await p.goto('http://127.0.0.1:'+port+'/',{waitUntil:'load'});
   await sleep(2600);
   const m=await p.evaluate(()=>{
     const st=document.querySelector('#stage'), im=document.querySelector('#screen');
     const r=st.getBoundingClientRect(), q=im.getBoundingClientRect();
     return {stage:[Math.round(r.width),Math.round(r.height)],
             img:[Math.round(q.width),Math.round(q.height)],
             objectFit:im.style.objectFit,
             mode:(document.querySelector('#bCover').className==='act'?'cover':'contain')};
   });
   const imgAR=m.img[0]/m.img[1];
   const frameAR=c.fw/c.fh;
   const fitW = Math.abs(m.img[0]-m.stage[0])<=1, fitH = Math.abs(m.img[1]-m.stage[1])<=1;
   // 模式对应关系：contain 应至少一边贴合且不超出；cover 应两边都覆盖
   const fits = m.mode==='contain' ? ((fitW||fitH) && m.img[0]<=m.stage[0]+1 && m.img[1]<=m.stage[1]+1)
                                   : (m.img[0]>=m.stage[0]-1 && m.img[1]>=m.stage[1]-1);
   const undistorted = Math.abs(imgAR-frameAR)/frameAR < 0.01;
   out[c.tag]={...m, frame:[c.fw,c.fh], defaultIsContain:(m.mode==='contain'), fits, undistorted, errs};
   await p.close(); server.close();
 }
 console.log(JSON.stringify(out,null,1));
 await b.close();
})().catch(e=>{console.error('FAIL',e);process.exit(1)});
