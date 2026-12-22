/* Short Selling Strategy Backtesting - the connection between the prototype's screen and TradeRakshak.
   Loaded before engine.js and app.js. Defines window.TradeRakshakAdapter (the prototype's own hook for
   market data) and SRV, which keeps configurations, the draft and backtest runs on the server in place
   of the prototype's browser storage. No calculation happens here. */
'use strict';
(function(){
  const BASE='/api/fno/short-backtest';
  const parentWin=(()=>{try{return window.parent!==window?window.parent:null;}catch(e){return null;}})();
  async function call(method,path,body,retried){
    const token=localStorage.getItem('tr_token');
    const r=await fetch(BASE+path,{method,headers:Object.assign({'Content-Type':'application/json'},token?{Authorization:'Bearer '+token}:{}),body:body===undefined?undefined:JSON.stringify(body)});
    if(r.status===401&&!retried&&parentWin&&parentWin.trRefreshSession){await parentWin.trRefreshSession();return call(method,path,body,true);}
    let j=null;try{j=await r.json();}catch(e){}
    if(!r.ok||!j||j.success===false)throw new Error((j&&j.message)||('The server answered '+r.status));
    return j.data;
  }
  const cache={};
  window.TradeRakshakAdapter={
    // [{symbol, name, lot, from, to}] from the broker's contract list
    getUniverse:()=>call('GET','/universe'),
    // rows [["2026-12-21 09:15", open, high, low, close, volume], ...] in IST; one request per interval for all stocks
    getCandles:async({symbol,interval})=>{const k=String(interval);if(!cache[k])cache[k]=call('GET','/candles?interval='+k).catch(e=>{delete cache[k];throw e;});const all=await cache[k];return all[symbol]||[];}
  };
  const inf=v=>v==='inf'?Infinity:v==='-inf'?-Infinity:v;
  const fixM=m=>{if(m)for(const k in m)m[k]=inf(m[k]);return m;};
  const parse=x=>typeof x==='string'?JSON.parse(x):x;
  const sleep=ms=>new Promise(r=>setTimeout(r,ms));
  let draftT=null;
  window.SRV={
    call,sleep,
    draft(cfg,id){clearTimeout(draftT);const body={cfg,id:id||null};draftT=setTimeout(()=>call('PUT','/draft',body).catch(()=>{}),600);},
    async loadDraft(){const d=await call('GET','/draft');return d?{cfg:parse(d.cfg),id:d.id==null?null:String(d.id)}:null;},
    async loadConfigs(){const L=await call('GET','/configs');DB.configs=L.map(c=>({id:String(c.id),name:c.name,cfg:merge(defaults(),parse(c.cfg)),at:+c.at}));},
    createCfg:(name,cfg)=>call('POST','/configs',{name,cfg}).then(r=>({id:String(r.id),name:r.name})),
    updateCfg:(id,name,cfg)=>call('PUT','/configs/'+id,{name,cfg}),
    deleteCfg:id=>call('DELETE','/configs/'+id),
    deleteRun:id=>call('DELETE','/runs/'+id),
    stop:id=>call('POST','/runs/'+id+'/stop').catch(()=>{}),
    start:(name,configId,cfg,stocks)=>call('POST','/runs',{name,configId,cfg,stocks}).then(r=>r.id),
    status:id=>call('GET','/runs/'+id+'/status'),
    /* One stored run, in the shape the prototype's result screens read. */
    async openRun(id){
      const r=await call('GET','/runs/'+id),meta=parse(r.result)||{},cfg=merge(defaults(),parse(r.cfg)),tfs={};
      for(const tf in (meta.tfs||{}))tfs[tf]=Object.assign({},meta.tfs[tf],{st:[],ix:{}});
      const combos=r.combos.map(c=>({id:c.key,rid:c.rid,tf:+c.tf,e:parse(c.e),x:parse(c.x),score:c.score,robust:!!c.robust,few:!!c.few,sigs:c.sigs,skip:parse(c.skip)||{},all:fixM(parse(c.all)),is:fixM(parse(c.is)),oos:fixM(parse(c.oos))}));
      return{combos,cfg,at:+r.at,screen:meta.screen||{},noData:meta.noData||[],stopped:!!meta.stopped||r.status==='STOPPED',tfs,saved:String(r.id),nStocks:r.nStocks,status:r.status,message:r.message};
    },
    async loadRuns(){
      const L=await call('GET','/runs'),out=[];
      for(const r of L){if(r.status==='RUNNING'||!+r.combos)continue;try{const x=await SRV.openRun(r.id);out.push({id:String(r.id),name:r.name,at:+r.at,cfg:x.cfg,nStocks:x.nStocks,screen:x.screen,rows:x.combos,demo:false});}catch(e){}}
      DB.runs=out;return L;
    },
    /* A combination's stored trades, laid out like the engine's trade record so the prototype's charts read them. */
    trades(c){
      if(c.tr)return Promise.resolve();
      if(c._load)return c._load;
      const P=res.tfs[c.tf]||(res.tfs[c.tf]={st:[],ix:{}});P.ix=P.ix||{};
      return c._load=call('GET','/runs/'+res.saved+'/results/'+c.rid+'/trades').then(rows=>{
        const t=new Float64Array(rows.length*T.W);
        rows.forEach((r,k)=>{const o=k*T.W;let si=P.ix[r[0]];if(si===undefined){si=P.ix[r[0]]=P.st.length;P.st.push({s:r[0]});}
          t[o+T.si]=si;t[o+T.ep]=+r[5];t[o+T.xp]=+r[11];t[o+T.q]=+r[16];t[o+T.gross]=+r[17];t[o+T.chg]=+r[18];t[o+T.et]=+r[21];t[o+T.xt]=+r[22];t[o+T.bars]=parseInt(r[15])||0;});
        c.rows=rows.map(r=>r.slice(0,21).map(v=>v==null?NaN:v));c.tr=t;
      }).catch(e=>{c.rows=[];c.tr=new Float64Array(0);toast('Trades could not be loaded: '+e.message);});
    }
  };
  /* Follow the application's theme (dark by default, light when the app is light). */
  function theme(){
    let light=false,css=null;
    try{const d=parentWin.document.documentElement;light=d.getAttribute('data-theme')==='light';css=getComputedStyle(d);}catch(e){}
    const root=document.documentElement;root.dataset.theme=light?'light':'dark';
    if(!css)return;
    const v=n=>css.getPropertyValue(n).trim(),set=(k,x)=>{if(x)root.style.setProperty(k,x);};
    set('--bg',v('--bg'));set('--card',light?'#fff':v('--surface'));set('--ink',v('--text'));set('--ink2',v('--text-muted'));
    set('--line',v('--border'));set('--line2',v('--border-strong'));set('--acc',v('--primary'));set('--acc-ink','#fff');
    set('--acc-soft',v('--primary-soft'));set('--good',v('--success-text'));set('--bad',v('--danger-text'));
    set('--warn-bg',v('--warning-soft'));set('--warn-ink',v('--warning-text'));
  }
  theme();
  try{new MutationObserver(()=>{theme();if(typeof render==='function')render();}).observe(parentWin.document.documentElement,{attributes:true,attributeFilter:['data-theme','class']});}catch(e){}
})();
