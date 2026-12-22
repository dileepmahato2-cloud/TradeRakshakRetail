/* Short Selling Strategy Backtesting - server job.
   Loads the prototype's engine (assets/fno-short-backtest/engine.js, passed as argv[2]) unchanged, runs
   runBacktest on the candles the server sends, and streams progress and results as JSON lines.
   stdin: one JSON object {cfg, stocks:[{s,n,lot,from,to,series:{"1440":[[time,o,h,l,c,v],...],"60":[...]}}], stopFile}
   stdout: {"progress":p,"text":m} ... {"meta":{...}} {"combo":{...}} ... {"done":true}  or {"error":"..."} */
'use strict';
const fs=require('fs');
const E=require(process.argv[2]);
const {runBacktest,rowsToSeries,parseTime,dayOf,isoDay,isoTime,T,WHY,REASONS}=E;
let res=null;
/* ----- copied unchanged from the prototype: names and the trade report ----- */
const OPN={xb:'crosses below',xa:'crosses above',gt:'>',lt:'<'},LN={K:'%K',D:'%D'};
const condName=c=>c.name||(c.rules.map((r,i)=>(i?(r.j==='OR'?' or ':' and '):'')+LN[r.a]+' '+OPN[r.op]+' '+(r.b==='L'?r.lv:LN[r.b])).join('')||'Empty condition');
const comboName=c=>condName(c.e)+' → '+condName(c.x);
const net=(t,i)=>t[i+T.gross]-t[i+T.chg];
function tradeIdx(c,by=T.xt){const a=[];for(let i=0;i<c.tr.length;i+=T.W)a.push(i);return a.sort((x,y)=>c.tr[x+by]-c.tr[y+by]);}
const TH=['Stock symbol','Stock name','Trading date','Entry date','Entry time','Entry price','Entry %K','Entry %D','Entry condition','Exit date','Exit time','Exit price','Exit %K','Exit %D','Exit condition','Holding period','Quantity','Gross P&L','Transaction charges','Net P&L','Status'];
const r2=x=>Math.round(x*100)/100;
function tradeRow(c,i){const t=c.tr,P=res.tfs[c.tf],s=P.st[t[i+T.si]],g=t[i+T.sig],x=t[i+T.x],w=WHY[t[i+T.why]],e=t[i+T.et],q=t[i+T.xt],D=c.tf===1440,kx=(w==='ST'||w==='MH')&&t[i+T.xt]===s.B.t[x]?x-1:x;
  return[s.s,s.u.n,isoDay(e),isoDay(e),D?(res.cfg.exec==='open'?'Open':'Close'):isoTime(e),r2(t[i+T.ep]),r2(s.K[g]),r2(s.D[g]),condName(c.e),isoDay(q),D?(q===s.B.t[x]?'Open':w==='SL'||w==='TP'?'Intraday':'Close'):isoTime(q),r2(t[i+T.xp]),r2(s.K[kx]),r2(s.D[kx]),w==='ST'?condName(c.x):REASONS[w],t[i+T.bars]+(t[i+T.bars]===1?' candle':' candles'),t[i+T.q],r2(t[i+T.gross]),r2(t[i+T.chg]),r2(net(t,i)),net(t,i)>0?'Win':'Loss'];}
function addSeries(u,s){u.data=u.data||{};const p=u.data[s.base];const m=p?rowsToSeries(p.rows.concat(s.rows)):s;u.data[m.base]=m;}
/* ----- end of copied code ----- */
const out=o=>process.stdout.write(JSON.stringify(o,(k,v)=>typeof v==='number'?(v===Infinity?'inf':v===-Infinity?'-inf':isNaN(v)?null:v):v)+'\n');
let input='';
process.stdin.setEncoding('utf8');
process.stdin.on('data',d=>input+=d);
process.stdin.on('end',async()=>{
  try{
    const req=JSON.parse(input);input='';
    const cfg=req.cfg,stocks=[];
    for(const st of req.stocks){
      const u={s:st.s,n:st.n||st.s,lot:st.lot>0?+st.lot:null,from:st.from||'',to:st.to||'',data:{}};
      for(const k in (st.series||{})){
        // exactly as the prototype's fromAdapter turns adapter rows into a series
        const rows=st.series[k].map(x=>[parseTime(x[0]),+x[1],+x[2],+x[3],+x[4],+x[5],x[6]?dayOf(parseTime(x[6])):NaN]).filter(x=>!isNaN(x[0])&&x[4]>0);
        if(rows.length)addSeries(u,rowsToSeries(rows));
      }
      if(Object.keys(u.data).length)stocks.push(u);
    }
    req.stocks=null;
    let lastStop=0,stop=false,lastP=0;
    const hooks={
      stopped:()=>{const n=Date.now();if(!stop&&req.stopFile&&n-lastStop>300){lastStop=n;stop=fs.existsSync(req.stopFile);}return stop;},
      progress:(p,m)=>{const n=Date.now();if(n-lastP>500){lastP=n;out({progress:p,text:m});}}
    };
    res=await runBacktest(cfg,stocks,hooks);
    res.cfg=cfg;
    const tfs={};for(const tf in res.tfs){const P=res.tfs[tf];tfs[tf]={lo:P.lo,hi:P.hi,split:P.split,nDays:P.nDays};}
    out({meta:{screen:res.screen,noData:res.noData,stopped:!!res.stopped,tfs,nStocks:stocks.length,at:res.at}});
    for(const c of res.combos){
      const trades=tradeIdx(c,T.et).map(i=>tradeRow(c,i).concat([c.tr[i+T.et],c.tr[i+T.xt]]));
      out({combo:{key:c.id,tf:c.tf,e:c.e,x:c.x,score:c.score,robust:c.robust,few:c.few,sigs:c.sigs,skip:c.skip,all:c.all,is:c.is,oos:c.oos,trades}});
      c.tr=null;
    }
    out({done:true});
  }catch(err){out({error:String(err&&err.message||err)});process.exitCode=1;}
});
