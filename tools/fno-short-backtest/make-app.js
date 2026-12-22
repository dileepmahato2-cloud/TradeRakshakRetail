/* Builds the Short Selling Strategy Backtesting screen from the owner's prototype.
   Run: node tools/fno-short-backtest/make-app.js
   Input : docs/design/fno-short-selling-backtest-prototype.html (the prototype, unchanged)
   Output: frontend/src/assets/fno-short-backtest/{engine.js, app.js, index.html}
   engine.js is the prototype's calculation code word for word. app.js is its screen code with the
   named changes below; each change must find its exact prototype text or the build stops. */
'use strict';
const fs=require('fs'),path=require('path');
const root=path.resolve(__dirname,'../..');
const src=fs.readFileSync(path.join(root,'docs/design/fno-short-selling-backtest-prototype.html'),'utf8').replace(/\r\n/g,'\n');
const L=src.split('\n');
const lines=(a,b)=>L.slice(a-1,b).join('\n');           // 1-based, inclusive
const at=(n,t)=>{if(!L[n-1].startsWith(t))throw new Error('Prototype line '+n+' is not "'+t+'"');};
at(84,'/* ===== ENGINE');at(332,'/* ===== DATA');at(378,'function makeDemo');at(392,'/* ===== XLSX');at(415,'/* NSE F&O stock list');at(881,'</script>');
const out=path.join(root,'frontend/src/assets/fno-short-backtest');
fs.mkdirSync(out,{recursive:true});

// ── engine.js: word for word ──────────────────────────────────────────────────────────────
const engine=['/* Short Selling Strategy Backtesting - calculation engine.',
'   Copied WORD FOR WORD from the owner\'s prototype (docs/design/fno-short-selling-backtest-prototype.html, lines 84-331 and 333-377)',
'   by tools/fno-short-backtest/make-app.js. Do not edit: the screen and the server job both load this one file. */',
lines(84,331),lines(333,377),
'/* Server use (Node): export the same functions. Not part of the prototype\'s logic. */',
"if(typeof module!=='undefined')module.exports={runBacktest,buildCombos,condSignals,stochRsi,rsiWilder,sma,screenAll,buildBars,metrics,simulate,findExit,chargesFor,rowsToSeries,parseTime,dayOf,isoDay,isoTime,tfName,T,WHY,REASONS,DAYMS};",''].join('\n');
fs.writeFileSync(path.join(out,'engine.js'),engine);

// ── app.js: the screen, with named changes ────────────────────────────────────────────────
let app=[lines(392,414),lines(418,880)].join('\n');
const changes=[];
function change(name,from,to){
  const n=typeof from==='string'?app.split(from).length-1:(app.match(from)||[]).length;
  if(n!==1)throw new Error('Change "'+name+'": the prototype text was found '+n+' times, expected once');
  app=app.replace(from,typeof to==='string'?()=>to:to);changes.push(name);
}
change('F&O list comes from the server, not a built-in list',
  "let uni=UNI,",
  "const UNI=[]; /* the F&O list comes from TradeRakshakAdapter.getUniverse */\nlet uni=UNI,");
change('No browser storage: configurations, draft and runs are kept on the server',
  /const KEY='tradeRakshak\.shortBacktest\.v1';let memOnly=false;\nlet DB=\{configs:\[\],runs:\[\],draft:null\};\ntry\{[^\n]*\nfunction persist\(\)\{[^\n]*\n/,
  "let memOnly=false;\nlet DB={configs:[],runs:[],draft:null};\nfunction persist(){} /* see SRV in bridge.js */\n");
change('The draft is saved to the server',
  "function saveDraft(){DB.draft={cfg,id:cfgId};persist();}",
  "function saveDraft(){DB.draft={cfg,id:cfgId};SRV.draft(cfg,cfgId);}");
change('No CSV upload, F&O list upload, template or demo data: data comes from TradeRakshak only',
  /<h3>Load candles<\/h3><p class="mut">CSV with symbol[^\n]*\n  <div class="row">\$\{btn\('Load candle CSV files'[^\n]*\n/,
  "<div class=\"row\">${A?btn('Reload data from TradeRakshak','adapter','p'):''}</div>\n");
change('Say where the F&O list comes from',
  /<p class="mut" style="margin-top:8px">Built-in list: 218 NSE F&amp;O stocks[^\n]*<\/p>`;/,
  "<p class=\"mut\" style=\"margin-top:8px\">The F&amp;O list and lot sizes come from the broker's contract list (lot of the nearest expiry). Lot sizes change over time; edit a lot here for an older test period. F&amp;O start and end dates are not stored, so every listed stock is treated as eligible throughout. Candles are the ones stored in TradeRakshak (daily and hourly, IST).</p>`;");
change('Timeframe note matches the stored data',
  "Larger candles are built from the smallest interval you load. Loading 1-minute data unlocks every timeframe.",
  "Only daily and hourly candles are stored, so timeframes without stored candles show (no data).");
change('Every run is saved on the server, so there is no Save results button',
  "${res.saved?'':btn('Save results','saveRun','p')}","");
change('A stored run keeps its trades',
  "Saved summary from ${new Date(res.at).toLocaleString('en-IN')}. Trades and equity curves are not stored; load the same data and run it again to see them.",
  "Backtest run on ${new Date(res.at).toLocaleString('en-IN')}.");
change('Stock level: Total qualify, Win count and Loss count',
  "const S=Object.values(res.screen||{});if(!S.length)return'';",
  "const S=Object.values(res.screen||{});if(!S.length)return'';const WL=stockWL();");
change('Stock level: column headers',
  "<th>Stock</th><th>Sessions</th><th>Qualified</th>",
  "<th>Stock</th><th>Sessions</th><th>Total qualify</th><th>Win count</th><th>Loss count</th>");
change('Stock level: columns',
  "<td>${r.sess}</td><td>${r.q}</td>",
  "<td>${r.sess}</td><td>${r.q}</td><td>${WL&&WL.w?WL.w[r.s]||0:'…'}</td><td>${WL&&WL.w?WL.l[r.s]||0:'…'}</td>");
change('Stock level: say which strategy the win and loss counts are for',
  "<p class=\"mut\">Counted at each session's close, inside the tested dates.</p>",
  "<p class=\"mut\">Counted at each session's close, inside the tested dates.${WL?` Win and loss counts are trades of ${esc(comboName(WL.c))}, ${tfName(WL.c.tf)}; pick another strategy to see its counts.`:''}</p>");
change('Strategy: stock summary above the trades (Symbol, last price, change, Total qualify, wins, losses)',
  "  <h2>Trades</h2><div class=\"row\">${btn('Export to Excel','xT','p')}",
  "  ${stockSummary(c)}<h2>Trades</h2><div class=\"row\">${btn('Export to Excel','xT','p')}");
change('Stock summary exports',
  "cT:()=>{",
  "xS:()=>{const c=res.combos.find(x=>x.id===ui.sel);download(pre()+'stocks_'+c.id+'.xlsx',makeXlsx([{name:'Stocks',rows:[SH,...stockRows(c)]}]),'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet');},\ncS:()=>{const c=res.combos.find(x=>x.id===ui.sel);download(pre()+'stocks_'+c.id+'.csv',[csvOut([SH,...stockRows(c)])],'text/csv');},\ncT:()=>{");
change('Stored trades are shown as stored',
  "function tradeRow(c,i){const t=c.tr,",
  "function tradeRow(c,i){if(c.rows)return c.rows[i/T.W];const t=c.tr,");
change('A strategy loads its trades from the server when opened',
  "const P=res.tfs&&res.tfs[c.tf],sk=c.skip||{};",
  "if(!c.tr)SRV.trades(c).then(()=>{if(ui.tab==='strategy')render();});const P=res.tfs&&res.tfs[c.tf],sk=c.skip||{};");
change('Loading message while trades load',
  "Try other levels, a looser screen or a longer period.</p></div>':''}",
  "Try other levels, a looser screen or a longer period.</p></div>':'<p class=\"mut\">Loading trades…</p>'}");
change('Run as a background job on the server, with progress and Stop',
  /async function run\(\)\{\n[\s\S]*?\n  running=null;render\(true\);\n\}\n/,
`async function run(resumeId){
  if(running)return;stopFlag=false;running={p:0,m:'Starting'};ui.toast='';drawBar();
  try{
    let id=(typeof resumeId==='number'||typeof resumeId==='string')?resumeId:null;
    if(!id){const c=clone(cfg),st=chosen().map(u=>({s:u.s,n:u.n,lot:u.lot,from:u.from,to:u.to}));id=await SRV.start(c.name,cfgId,c,st);}
    running.id=id;
    for(;;){const s=await SRV.status(id);running.p=+s.progress||0;running.m=s.progressText||'Running';const a=$('#pg');if(a){a.value=running.p;$('#pm').textContent=running.m;}else drawBar();
      if(s.status!=='RUNNING'){if(s.status==='FAILED')throw new Error(s.message||'the server could not finish it');break;}await SRV.sleep(1000);}
    const r=await SRV.openRun(id);
    if(!r.combos.length){toast('Stopped before any strategy finished');}
    else{res=r;ui.cmp=[];ui.sort='score';ui.tfF='all';ui.minF=0;ui.show=60;ui.hmTf=null;ui.tpage=0;const b=sorted()[0];ui.sel=b?b.id:null;ui.tab='results';}
    SRV.loadRuns().then(()=>{if(ui.tab==='saved')render();});
  }catch(err){console.error(err);toast('Backtest failed: '+err.message);}
  running=null;render(true);
}
`);
change('Stop asks the server job to stop',
  "stop:()=>{stopFlag=true;}",
  "stop:()=>{stopFlag=true;if(running&&running.id){running.m='Stopping';drawBar();SRV.stop(running.id);}}");
change('Compare loads the trades of the strategies it draws',
  "cmpGo:()=>goto('compare')",
  "cmpGo:()=>{Promise.all(ui.cmp.map(i=>res.combos.find(c=>c.id===i)).filter(Boolean).map(c=>SRV.trades(c))).then(()=>goto('compare'));}");
change('No demo data',
  "demo:()=>{useDemo();ui.msg='Demo data loaded.';ch();},","");
change('No demo data (function)',
  /function useDemo\(\)\{[^\n]*\n/,"");
change('Candles for both stored intervals, every stock; say "Historical data unavailable"',
  /async function fromAdapter\(\)\{\n[\s\S]*?\n\}\n/,
`async function fromAdapter(){
  const A=window.TradeRakshakAdapter,L=cfg.stockMode==='sel'&&cfg.sel.some(s=>uni.some(u=>u.s===s))?uni.filter(u=>cfg.sel.includes(u.s)):uni;let ok=0,fail=[];
  ui.msg='Loading candles from TradeRakshak…';render();
  for(const u of L){u.data={};
    try{let got=0;for(const iv of [1440,60]){const r=await A.getCandles({symbol:u.s,interval:iv,from:'',to:''});const rows=r.map(x=>[parseTime(x[0]),+x[1],+x[2],+x[3],+x[4],+x[5],x[6]?dayOf(parseTime(x[6])):NaN]).filter(x=>!isNaN(x[0])&&x[4]>0);if(rows.length){addSeries(u,rowsToSeries(rows));got++;}}if(!got)throw 0;ok++;}catch(e){fail.push(u.s);}}
  if(ok){demo=[];fitToData();}ui.msg=\`Loaded candles for \${ok} stocks.\${fail.length?\` Historical data unavailable for \${esc(fail.slice(0,10).join(', '))}\${fail.length>10?\` and \${fail.length-10} more\`:''}.\`:''}\`;render();
}
`);
change('Saving a configuration goes to the server',
  /function saveCfg\(asNew\)\{\n[\s\S]*?\n\}\n/,
`async function saveCfg(asNew){
  try{
    if(cfgId&&!asNew){await SRV.updateCfg(cfgId,cfg.name||'Untitled',clone(cfg));}
    else{const r=await SRV.createCfg(cfg.name||'Untitled',clone(cfg));cfgId=r.id;if(r.name!==cfg.name){cfg.name=r.name;await SRV.updateCfg(cfgId,cfg.name,clone(cfg));}}
    await SRV.loadConfigs();saveDraft();render();toast(\`Saved "\${cfg.name}"\`);
  }catch(e){toast('Could not save: '+e.message);}
}
`);
change('Duplicating a configuration goes to the server',
  /cfgDup:d=>\{[^\n]*?persist\(\);render\(\);\},/,
  "cfgDup:d=>{const c=clone(DB.configs.find(x=>x.id===d.id));c.cfg.name=c.name+' copy';SRV.createCfg(c.cfg.name,c.cfg).then(()=>SRV.loadConfigs()).then(()=>render());},");
change('Deleting goes to the server',
  /const\[t,i\]=d\.k\.split\(':'\);if\(t==='c'\)\{[^\n]*?ui\.del=null;saveDraft\(\);render\(\);\},/,
  "const[t,i]=d.k.split(':');ui.del=null;(t==='c'?SRV.deleteCfg(i).then(()=>{if(cfgId===i)cfgId=null;return SRV.loadConfigs();}):SRV.deleteRun(i).then(()=>{ui.runCmp=ui.runCmp.filter(x=>x!==i);return SRV.loadRuns();})).then(()=>{saveDraft();render();}).catch(e=>toast('Could not delete: '+e.message));},");
change('Viewing a previous backtest reads it from the server',
  /runView:d=>\{[^\n]*?goto\('results'\);\},/,
  "runView:d=>{SRV.openRun(d.id).then(r=>{res=r;ui.cmp=[];ui.sel=null;ui.hmTf=null;ui.tfF='all';ui.minF=0;goto('results');}).catch(e=>toast('Could not open: '+e.message));},");
change('Importing configurations saves them on the server',
  "DB.configs.unshift({id:nid(),name:String(c.name||'Imported'),cfg:merge(defaults(),c.cfg),at:Date.now()});n++;",
  "SRV.createCfg(String(c.name||'Imported'),merge(defaults(),c.cfg)).then(()=>SRV.loadConfigs()).then(()=>render());n++;");
change('Start-up: server draft, F&O list, candles, saved items, and a run still in progress',
  /\(async\(\)=>\{const d=DB\.draft&&clone\(cfg\);useDemo\(\);[\s\S]*$/,
`(async()=>{render(true);
  try{const d=await SRV.loadDraft();if(d&&d.cfg){cfg=merge(defaults(),d.cfg);cfgId=d.id;}}catch(e){}
  const keep=clone(cfg);
  const A=window.TradeRakshakAdapter;
  try{mergeUniverse(await A.getUniverse());}catch(e){ui.msg='<span class="err">The F&amp;O list could not be fetched: '+esc(e.message)+'</span>';render();return;}
  await fromAdapter();
  if(keep.from&&keep.to&&keep.from<=cfg.to&&keep.to>=cfg.from){cfg.from=keep.from;cfg.to=keep.to;}
  if(keep.tfs&&keep.tfs.some(tfOk))cfg.tfs=keep.tfs.filter(tfOk);
  render();
  try{await SRV.loadConfigs();const runs=await SRV.loadRuns();render();const live=runs.find(r=>r.status==='RUNNING');if(live)run(live.id);}catch(e){toast('Saved items could not be loaded: '+e.message);}
})();
/* Stock level: wins and losses of the selected strategy (the top-ranked one until another is picked). */
function stockWL(){
  const c=res.combos.find(x=>x.id===ui.sel)||res.combos.filter(x=>x.score!==null).sort((a,b)=>b.score-a.score)[0]||res.combos[0];
  if(!c)return null;
  if(!c.rows){SRV.trades(c).then(()=>render());return{c,w:null,l:null};}
  const w={},l={};for(const r of c.rows){if(r[20]==='Win')w[r[0]]=(w[r[0]]||0)+1;else l[r[0]]=(l[r[0]]||0)+1;}
  return{c,w,l};
}
`);
fs.writeFileSync(path.join(out,'app.js'),'/* Short Selling Strategy Backtesting - the screen. Built from the owner\'s prototype by tools/fno-short-backtest/make-app.js; do not edit by hand.\n   Changes from the prototype:\n'+changes.map(c=>'   - '+c).join('\n')+' */\n'+app+'\n');

// ── index.html: the prototype's page, without its own header (the app has one) ───────────
let head=lines(1,80).replace('<title>TradeRakshak: F&amp;O Short Selling Backtest</title>','<title>Short Selling Strategy Backtesting</title>');
if(!head.includes('<title>Short Selling Strategy Backtesting</title>'))throw new Error('title not found');
head=head.replace('body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.5 system-ui,','body{margin:0;background:var(--bg);color:var(--ink);font:14px/1.5 Inter,system-ui,');
fs.writeFileSync(path.join(out,'index.html'),head+'\n<nav><div id="nav" role="tablist"></div></nav><main id="main"></main><div class="bar" id="bar"></div><div id="tip"></div>\n<script src="bridge.js"></script><script src="engine.js"></script><script src="app.js"></script><script src="stock-summary.js"></script>\n</body></html>\n');
console.log('engine.js, app.js, index.html written; '+changes.length+' named changes');
