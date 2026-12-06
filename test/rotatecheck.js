// 旋转回归：帧从横屏 1080x498 中途切成竖屏 1080x2340（模拟手机旋转），
// 要求 1.5s 内自动变回"等比铺满且不变形"，不需要点「适应」
const http=require('http'),fs=require('fs'),puppeteer=require('puppeteer');
const HTML=fs.readFileSync(process.env.RECV,'utf8');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
(async()=>{
 const b=await puppeteer.launch({headless:'new',args:['--no-sandbox']});
 const mk=async(w,h,txt,bg)=>{const p=await b.newPage();await p.setViewport({width:w,height:h});
   await p.setContent(`<body style="margin:0;background:${bg};width:${w}px;height:${h}px"><div style="font:700 56px sans-serif;color:#fff;padding:30px">${txt}</div></body>`);
   const j=await p.screenshot({type:'jpeg',quality:80,clip:{x:0,y:0,width:w,height:h}});await p.close();return j;};
 const LAND=await mk(1080,498,'LAND','#10233d');        // 手机横屏
 const PORT=await mk(1080,2340,'PORTRAIT','#123');      // 手机竖屏
 const cases=[
   {tag:'rot_to_portrait', vp:{width:2880,height:1620}, from:{j:LAND,w:1080,h:498}, to:{j:PORT,w:1080,h:2340}},
   {tag:'rot_to_landscape',vp:{width:1440,height:900},  from:{j:PORT,w:1080,h:2340},to:{j:LAND,w:1080,h:498}}
 ];
 const out={};
 for(const c of cases){
   let cur=c.from, seq=0;
   const server=http.createServer((req,res)=>{
     const u=req.url.split('?')[0];
     if(u==='/api/status'||u==='/stats'){res.writeHead(200,{'Content-Type':'application/json'});
       res.end(JSON.stringify({running:true,w:cur.w,h:cur.h,fps:20,kbps:2000,clients:1,port:8080,sslPort:8080,seq:++seq,version:'1.7.7',error:null}));return;}
     if(u==='/frame.jpg'){res.writeHead(200,{'Content-Type':'image/jpeg','Content-Length':cur.j.length});res.end(cur.j);return;}
     if(u==='/stream'){res.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--carcastframe'});
       const t=setInterval(()=>{res.write('--carcastframe\r\nContent-Type: image/jpeg\r\nContent-Length: '+cur.j.length+'\r\n\r\n');res.write(cur.j);res.write('\r\n');},100);
       req.on('close',()=>clearInterval(t));return;}
     res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'});res.end(HTML);});
   await new Promise(r=>server.listen(0,'127.0.0.1',r));
   const port=server.address().port, p=await b.newPage(); await p.setViewport(c.vp);
   const errs=[]; p.on('pageerror',e=>errs.push(e.message));
   await p.goto('http://127.0.0.1:'+port+'/',{waitUntil:'load'});
   const measure=()=>p.evaluate(()=>{const st=document.querySelector('#stage'),im=document.querySelector('#screen');
     const r=st.getBoundingClientRect(),q=im.getBoundingClientRect();
     const bC=document.querySelector('#bCover'), bA=document.querySelector('#bContain');
     return {stage:[Math.round(r.width),Math.round(r.height)],img:[Math.round(q.width),Math.round(q.height)],
             nw:im.naturalWidth,nh:im.naturalHeight,objectFit:im.style.objectFit,
             mode:(bC&&bC.className==='act')?'cover':'contain',
             act:(bA&&bA.className==='act')?'适应':((bC&&bC.className==='act')?'填充':'?')};});
   await sleep(2600);
   const before=await measure();                       // 旋转前（横屏帧）
   cur=c.to;                                           // ← 手机旋转：帧与状态尺寸同时变
   await sleep(1200);                                  // 不点任何按钮，等自动跟上
   const after=await measure();
   const chk=(m,fw,fh)=>{const ar=m.img[0]/m.img[1],far=fw/fh;
     const fitW=Math.abs(m.img[0]-m.stage[0])<=1, fitH=Math.abs(m.img[1]-m.stage[1])<=1;
     const fits=m.mode==='contain'?((fitW||fitH)&&m.img[0]<=m.stage[0]+1&&m.img[1]<=m.stage[1]+1)
                                 :(m.img[0]>=m.stage[0]-1&&m.img[1]>=m.stage[1]-1);
     return {mode:m.mode, fits,
             undistorted:Math.abs(ar-far)/far<0.01, ar:+ar.toFixed(3), frameAR:+far.toFixed(3)};};
   out[c.tag]={before:{...before,...chk(before,c.from.w,c.from.h)},
               after:{...after,...chk(after,c.to.w,c.to.h)},errorsInPage:errs};
   await p.close(); server.close();
 }
 console.log(JSON.stringify(out,null,1));
 await b.close();
})().catch(e=>{console.error('FAIL',e);process.exit(1)});
