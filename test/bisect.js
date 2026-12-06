const http=require('http'),fs=require('fs'),path=require('path'),puppeteer=require('puppeteer');
const ROOT=path.join(__dirname,'..','app');
const server=http.createServer((req,res)=>{let p=req.url.split('?')[0];if(p==='/')p='/index.html';fs.readFile(path.join(ROOT,decodeURIComponent(p)),(e,b)=>{if(e){res.writeHead(404);res.end('nf');return;}const ext=path.extname(p);res.writeHead(200,{'Content-Type':ext==='.html'?'text/html; charset=utf-8':ext==='.js'?'text/javascript; charset=utf-8':'application/octet-stream'});res.end(b);});});
(async()=>{await new Promise(r=>server.listen(8097,'127.0.0.1',r));
const b=await puppeteer.launch({headless:'new',args:['--no-sandbox']});
for(const f of ['src.html','index.html']){
  const p=await b.newPage(); const errs=[];
  p.on('pageerror',e=>errs.push(e.message+' | '+(e.stack||'').split('\n')[0]));
  await p.goto('http://127.0.0.1:8097/'+f+'#/car?room=111222',{waitUntil:'load'});
  await new Promise(r=>setTimeout(r,4000));
  console.log(f,'=>',errs.length?errs.join(' ;; '):'no pageerror');
  await p.close();
}
await b.close();server.close();})();
