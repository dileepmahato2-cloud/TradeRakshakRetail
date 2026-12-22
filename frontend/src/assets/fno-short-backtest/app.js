/* Short Selling Strategy Backtesting - the screen. Built from the owner's prototype by tools/fno-short-backtest/make-app.js; do not edit by hand.
   Changes from the prototype:
   - F&O list comes from the server, not a built-in list
   - No browser storage: configurations, draft and runs are kept on the server
   - The draft is saved to the server
   - No CSV upload, F&O list upload, template or demo data: data comes from TradeRakshak only
   - Say where the F&O list comes from
   - Timeframe note matches the stored data
   - Every run is saved on the server, so there is no Save results button
   - A stored run keeps its trades
   - Stock level: Total qualify, Win count and Loss count
   - Stock level: column headers
   - Stock level: columns
   - Stock level: say which strategy the win and loss counts are for
   - Strategy: stock summary above the trades (Symbol, last price, change, Total qualify, wins, losses)
   - Stock summary exports
   - Stored trades are shown as stored
   - A strategy loads its trades from the server when opened
   - Loading message while trades load
   - Run as a background job on the server, with progress and Stop
   - Stop asks the server job to stop
   - Compare loads the trades of the strategies it draws
   - No demo data
   - No demo data (function)
   - Candles for both stored intervals, every stock; say "Historical data unavailable"
   - Saving a configuration goes to the server
   - Duplicating a configuration goes to the server
   - Deleting goes to the server
   - Viewing a previous backtest reads it from the server
   - Importing configurations saves them on the server
   - Start-up: server draft, F&O list, candles, saved items, and a run still in progress */
/* ===== XLSX writer (no library needed) ===== */
function crc32(b){let c,t=crc32.t;if(!t){t=crc32.t=new Uint32Array(256);for(let n=0;n<256;n++){c=n;for(let k=0;k<8;k++)c=c&1?0xEDB88320^c>>>1:c>>>1;t[n]=c;}}c=-1;for(let i=0;i<b.length;i++)c=t[(c^b[i])&255]^c>>>8;return(c^-1)>>>0;}
function zipStore(files){
  const E=new TextEncoder(),parts=[],cd=[];let off=0;
  for(const[n,s]of files){const nb=E.encode(n),b=E.encode(s),c=crc32(b);
    const h=new DataView(new ArrayBuffer(30));h.setUint32(0,0x04034b50,true);h.setUint16(4,20,true);h.setUint16(12,0x5C21,true);h.setUint32(14,c,true);h.setUint32(18,b.length,true);h.setUint32(22,b.length,true);h.setUint16(26,nb.length,true);
    const d=new DataView(new ArrayBuffer(46));d.setUint32(0,0x02014b50,true);d.setUint16(4,20,true);d.setUint16(6,20,true);d.setUint16(14,0x5C21,true);d.setUint32(16,c,true);d.setUint32(20,b.length,true);d.setUint32(24,b.length,true);d.setUint16(28,nb.length,true);d.setUint32(42,off,true);
    parts.push(new Uint8Array(h.buffer),nb,b);cd.push(new Uint8Array(d.buffer),nb);off+=30+nb.length+b.length;}
  const cs=cd.reduce((a,x)=>a+x.length,0),e=new DataView(new ArrayBuffer(22));e.setUint32(0,0x06054b50,true);e.setUint16(8,files.length,true);e.setUint16(10,files.length,true);e.setUint32(12,cs,true);e.setUint32(16,off,true);
  return[...parts,...cd,new Uint8Array(e.buffer)];
}
function makeXlsx(sheets){
  const x=s=>String(s).replace(/[&<>"]/g,m=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[m])).replace(/[\x00-\x08\x0b\x0c\x0e-\x1f]/g,'');
  const col=i=>{let s='';i++;while(i){s=String.fromCharCode(65+(i-1)%26)+s;i=(i-1)/26|0;}return s;};
  const H='<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n',M='http://schemas.openxmlformats.org/spreadsheetml/2006/main',R='http://schemas.openxmlformats.org/officeDocument/2006/relationships',PR='http://schemas.openxmlformats.org/package/2006/relationships';
  const f=[['[Content_Types].xml',H+'<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>'+sheets.map((_,i)=>`<Override PartName="/xl/worksheets/sheet${i+1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>`).join('')+'</Types>'],
  ['_rels/.rels',H+`<Relationships xmlns="${PR}"><Relationship Id="rId1" Type="${R}/officeDocument" Target="xl/workbook.xml"/></Relationships>`],
  ['xl/workbook.xml',H+`<workbook xmlns="${M}" xmlns:r="${R}"><sheets>`+sheets.map((s,i)=>`<sheet name="${x(s.name)}" sheetId="${i+1}" r:id="rId${i+1}"/>`).join('')+'</sheets></workbook>'],
  ['xl/_rels/workbook.xml.rels',H+`<Relationships xmlns="${PR}">`+sheets.map((_,i)=>`<Relationship Id="rId${i+1}" Type="${R}/worksheet" Target="worksheets/sheet${i+1}.xml"/>`).join('')+`<Relationship Id="rId99" Type="${R}/styles" Target="styles.xml"/></Relationships>`],
  ['xl/styles.xml',H+`<styleSheet xmlns="${M}"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="3"><xf/><xf fontId="1" applyFont="1"/><xf numFmtId="4" applyNumberFormat="1"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>`]];
  sheets.forEach((s,i)=>f.push([`xl/worksheets/sheet${i+1}.xml`,H+`<worksheet xmlns="${M}"><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><cols>`+s.rows[0].map((_,c)=>`<col min="${c+1}" max="${c+1}" width="${Math.min(46,Math.max(10,...s.rows.slice(0,60).map(r=>String(r[c]??'').length+2)))}" customWidth="1"/>`).join('')+'</cols><sheetData>'+s.rows.map((r,ri)=>`<row r="${ri+1}">`+r.map((v,ci)=>typeof v==='number'&&isFinite(v)?`<c r="${col(ci)}${ri+1}"${Number.isInteger(v)?'':' s="2"'}><v>${v}</v></c>`:`<c r="${col(ci)}${ri+1}" t="inlineStr"${ri?'':' s="1"'}><is><t xml:space="preserve">${x(v??'')}</t></is></c>`).join('')+'</row>').join('')+'</sheetData></worksheet>']));
  return zipStore(f);
}
/* ===== STATE & DEFAULTS ===== */
const $=(s,r=document)=>r.querySelector(s),$$=(s,r=document)=>[...r.querySelectorAll(s)];
const esc=s=>String(s??'').replace(/[&<>"']/g,m=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m]));
let uid=1;const nid=()=>'c'+Date.now().toString(36)+(uid++);
const R1=(a,op,b,lv,j='AND')=>({a,op,b,lv,j});
const LV=[80,70,60,50,40,30];
function defaults(){return{
  name:'Default short strategy',product:'fut',stockMode:'all',sel:[],useElig:true,from:'',to:'',lastN:0,isPct:70,minTrades:30,
  sess:{start:'09:15',end:'15:30'},
  screen:{timing:'live',carry:0,conds:[{on:true,j:'AND',a:'vol',op:'>',b:'avgVol',n:20,m:1},{on:true,j:'AND',a:'vol',op:'>',b:'prevVol',n:20,m:1},{on:true,j:'AND',a:'price',op:'<',b:'prevClose',n:20,m:1}]},
  ind:{rsi:14,stoch:28,k:3,d:3,extra:50},
  entry:[...LV.map(l=>({id:nid(),on:true,rules:[R1('K','xb','L',l)]})),...LV.map(l=>({id:nid(),on:true,name:`%K crosses below %D, both above ${l}`,rules:[R1('K','xb','D',50),R1('K','gt','L',l),R1('D','gt','L',l)]}))],
  exit:[...[20,30,40,50,60,70].map(l=>({id:nid(),on:true,rules:[R1('K','xa','L',l)]})),{id:nid(),on:true,rules:[R1('K','xa','D',50)]},{id:nid(),on:true,rules:[R1('K','xb','D',50)]}],
  risk:{sl:1,tp:2,maxSess:0,maxBars:0,eod:true,sq:'15:15',cut:'15:00'},
  priority:['SL','TP','ST','MH','EOD','CX','END'],tie:'worst',exec:'open',slip:.02,skipCross:false,tfs:[5,15],
  cap:{initial:2500000,method:'pct',pct:20,amount:500000,qty:100,lots:1,margin:20,maxOpen:5,maxDaily:10,multi:false},
  charges:{brkFlat:20,brkPct:.03,other:0,
    fut:[{from:'2020-07-01',stt:.01,exch:.0019,stamp:.002,sebi:.0001,gst:18},{from:'2023-04-01',stt:.0125,exch:.0019,stamp:.002,sebi:.0001,gst:18},{from:'2024-10-01',stt:.02,exch:.00173,stamp:.002,sebi:.0001,gst:18},{from:'2026-04-01',stt:.05,exch:.00183,stamp:.002,sebi:.0001,gst:18}],
    eq:[{from:'2020-07-01',stt:.025,exch:.00322,stamp:.003,sebi:.0001,gst:18},{from:'2024-10-01',stt:.025,exch:.00297,stamp:.003,sebi:.0001,gst:18},{from:'2026-04-01',stt:.025,exch:.00307,stamp:.003,sebi:.0001,gst:18}]}
}}
let memOnly=false;
let DB={configs:[],runs:[],draft:null};
function persist(){} /* see SRV in bridge.js */
const clone=o=>JSON.parse(JSON.stringify(o));
const merge=(d,s)=>{for(const k in s)if(s[k]&&typeof s[k]==='object'&&!Array.isArray(s[k])&&d[k])merge(d[k],s[k]);else d[k]=s[k];return d;};
let cfg=DB.draft?merge(defaults(),DB.draft.cfg):defaults(),cfgId=DB.draft?DB.draft.id:null;
const UNI=[]; /* the F&O list comes from TradeRakshakAdapter.getUniverse */
let uni=UNI,demo=[],res=null,running=null,stopFlag=false;
const ui={tab:'setup',open:new Set(['stocks']),edit:null,q:'',filt:'data',msg:'',sort:'score',tfF:'all',minF:0,show:60,hm:'net',hmTf:null,hmRow:'level',sel:null,cmp:[],cmpM:'net',tpage:0,runCmp:[],del:null,toast:''};
const hasD=u=>Object.keys(u.data||{}).length>0;
const stocksAll=()=>demo.concat(uni);
const chosen=()=>{const a=stocksAll().filter(hasD);return cfg.stockMode==='all'?a:a.filter(u=>cfg.sel.includes(u.s));};
const tfOk=tf=>chosen().some(u=>pickSeries(u.data,tf));
function saveDraft(){DB.draft={cfg,id:cfgId};SRV.draft(cfg,cfgId);}
function dataRange(){let a=Infinity,b=-Infinity;for(const u of chosen())for(const k in u.data){const t=u.data[k].t;if(t.length){a=Math.min(a,t[0]);b=Math.max(b,t[t.length-1]);}}return a<b?[isoDay(a),isoDay(b)]:null;}
function fitToData(){const r=dataRange();if(r){cfg.from=r[0];cfg.to=r[1];}
  const ok=TF_ALL.filter(tfOk);const k=cfg.tfs.filter(t=>ok.includes(t));cfg.tfs=k.length?k:ok.filter(t=>t>=15).slice(0,1).concat(ok.slice(-1)).slice(0,1);saveDraft();}

/* ===== FORMAT ===== */
const nf=(x,d=0)=>x.toLocaleString('en-IN',{minimumFractionDigits:d,maximumFractionDigits:d});
const sg=x=>x<0?'−':'';
const inr=x=>sg(x)+'₹'+nf(Math.abs(x));
const inrS=x=>{const a=Math.abs(x);return sg(x)+'₹'+(a>=1e7?nf(a/1e7,2)+' Cr':a>=1e5?nf(a/1e5,2)+' L':a>=1e3?nf(a/1e3,1)+'K':nf(a));};
const rat=x=>x===Infinity?'No losses':nf(x,2);
const pct=x=>nf(x,1)+'%';
const pnl=(x,f=inr)=>`<span class="${x<0?'negv':x>0?'pos':''}">${f(x)}</span>`;
const dur=ms=>{const m=Math.round(ms/6e4);return m<60?m+' min':m<1440?nf(m/60,1)+' h':nf(m/1440,1)+' days';};
const OPN={xb:'crosses below',xa:'crosses above',gt:'>',lt:'<'},LN={K:'%K',D:'%D'};
const condName=c=>c.name||(c.rules.map((r,i)=>(i?(r.j==='OR'?' or ':' and '):'')+LN[r.a]+' '+OPN[r.op]+' '+(r.b==='L'?r.lv:LN[r.b])).join('')||'Empty condition');
const comboName=c=>condName(c.e)+' → '+condName(c.x);
const OPR={vol:'Current volume',avgVol:'Average volume',prevVol:'Previous day volume',price:'Current price',prevClose:'Previous day close',prevHigh:'Previous day high',prevLow:'Previous day low',prevOpen:'Previous day open',dayOpen:"Today's open"};
const scrName=c=>`${OPR[c.a].replace('Average volume',c.n+'-day average volume')} ${c.op} ${+c.m!==1?c.m+' × ':''}${OPR[c.b].replace('Average volume',c.n+'-day average volume')}`;
const PRN={SL:'Stop loss',TP:'Target profit',ST:'Stoch RSI exit',MH:'Maximum holding period',EOD:'End-of-day square-off'};

/* ===== FORM HELPERS ===== */
const getP=p=>p.split('.').reduce((o,k)=>o[k],cfg);
function setP(p,v){const k=p.split('.'),l=k.pop();k.reduce((o,x)=>o[x],cfg)[l]=v;}
const num=(lab,p,a='')=>`<label class="l">${lab}<input type="number" inputmode="decimal" step="any" min="0" data-p="${p}" value="${esc(getP(p))}" ${a}></label>`;
const inp=(lab,p,type)=>`<label class="l">${lab}<input type="${type}" data-p="${p}" value="${esc(getP(p))}"></label>`;
const opts=(o,v)=>Object.entries(o).map(([k,t])=>`<option value="${esc(k)}"${String(v)===k?' selected':''}>${esc(t)}</option>`).join('');
const sel=(lab,p,o,a='')=>`<label class="l">${lab}<select data-p="${p}" ${a}>${opts(o,getP(p))}</select></label>`;
const chk=(lab,p,a='')=>`<label class="c"><input type="checkbox" data-p="${p}"${getP(p)?' checked':''} ${a}><span>${lab}</span></label>`;
const btn=(t,act,cls='',a='')=>`<button type="button" class="b ${cls}" data-act="${act}" ${a}>${t}</button>`;
const sec=(id,t,body,wide)=>`<details class="sec${wide?' wide':''}" data-sec="${id}"${ui.open.has(id)?' open':''}><summary><b>${t}</b><span data-sum="${id}">${esc(SUM[id]())}</span></summary><div class="body">${body}</div></details>`;

const SUM={
  stocks:()=>{const c=chosen(),a=stocksAll();return `${c.length} stock${c.length===1?'':'s'} will be tested${c.some(u=>u.demo)?' (simulated demo data)':''} · ${a.filter(u=>!u.demo&&!hasD(u)).length} of ${uni.length} F&O stocks have no data loaded`;},
  period:()=>`${cfg.from||'Start of data'} to ${cfg.to||'end of data'}${cfg.lastN>0?`, last ${cfg.lastN} sessions`:''} · first ${cfg.isPct}% in-sample`,
  screen:()=>{const c=cfg.screen.conds.filter(x=>x.on);return c.length?c.map((x,i)=>(i?' '+x.j+' ':'')+scrName(x)).join(''):'No conditions: every stock qualifies';},
  ind:()=>`Stoch RSI (${cfg.ind.rsi}, ${cfg.ind.stoch}, ${cfg.ind.k}, ${cfg.ind.d})`,
  tf:()=>cfg.tfs.map(tfName).join(', ')||'None selected',
  entry:()=>`${cfg.entry.filter(c=>c.on).length} of ${cfg.entry.length} conditions selected`,
  exit:()=>`${cfg.exit.filter(c=>c.on).length} of ${cfg.exit.length} conditions selected`,
  risk:()=>[cfg.risk.sl>0&&'Stop '+cfg.risk.sl+'%',cfg.risk.tp>0&&'Target '+cfg.risk.tp+'%',cfg.risk.maxSess>0&&cfg.risk.maxSess+' sessions max',cfg.risk.maxBars>0&&cfg.risk.maxBars+' candles max',(cfg.risk.eod||cfg.product==='eq')&&'Square-off '+cfg.risk.sq].filter(Boolean).join(' · ')||'No risk exits',
  cap:()=>`${inrS(+cfg.cap.initial)} · ${({pct:cfg.cap.pct+'% of equity per trade',amount:inrS(+cfg.cap.amount)+' per trade',qty:cfg.cap.qty+' shares',lots:cfg.cap.lots+' lot(s)'})[cfg.cap.method]} · up to ${cfg.cap.maxOpen||'unlimited'} open`,
  chg:()=>`${cfg.product==='fut'?'Stock futures':'Equity intraday (MIS)'} · ₹${cfg.charges.brkFlat} per order · slippage ${cfg.slip}%`
};

/* ===== SETUP ===== */
function vSetup(){
  const isDemo=chosen().some(u=>u.demo),A=window.TradeRakshakAdapter;
  return `${isDemo?`<div class="note"><p><b>You are looking at simulated demo data.</b> The 12 DEMO stocks are randomly generated so you can try every screen. Load your own NSE candles below before drawing any conclusion.</p></div>`:''}
  <div class="card"><div style="margin:0 0 10px;max-width:420px"><label class="l">Configuration name<input data-p="name" value="${esc(cfg.name)}"></label></div>
  <div class="row">${btn(cfgId?'Save changes':'Save configuration','cfgSave')}${cfgId?btn('Save as new','cfgSaveAs'):''}${btn(ui.del==='reset'?'Tap again to reset':'Reset to default','reset','t')}</div>${memOnly?'<p class="err">This browser is not letting the page store anything. Use Export in the Saved tab to keep your configurations.</p>':''}</div>
  <div class="secs">
  ${sec('stocks','F&amp;O stocks and market data',stocksBody(A),1)}
  ${sec('screen','Volume screening',screenBody(),1)}
  ${sec('entry','Short entry conditions',condBody('entry'))}
  ${sec('exit','Short exit conditions',condBody('exit'))}
  ${sec('ind','Stoch RSI settings',`<div class="f">${num('RSI period','ind.rsi','step="1"')}${num('Stochastic period','ind.stoch','step="1"')}${num('%K smoothing','ind.k','step="1"')}${num('%D smoothing','ind.d','step="1"')}${num('Extra warm-up candles','ind.extra','step="1"')}</div><p class="mut">Signals use completed candles only. No trade opens until the indicator has its full history plus the extra warm-up candles.</p>`)}
  ${sec('tf','Timeframes',`<div class="f">${TF_ALL.map(t=>`<label class="c"><input type="checkbox" data-tf="${t}"${cfg.tfs.includes(t)?' checked':''}${tfOk(t)?'':' disabled'}><span>${tfName(t)}${tfOk(t)?'':' <span class="mut">(no data)</span>'}</span></label>`).join('')}</div><p class="mut">Only daily and hourly candles are stored, so timeframes without stored candles show (no data).</p>`)}
  ${sec('risk','Risk exits and execution',riskBody())}
  ${sec('period','Dates and sample split',`<div class="f">${inp('From date','from','date')}${inp('To date','to','date')}${num('Use only the last N sessions (0 = all)','lastN','step="1"')}${num('In-sample share (%)','isPct')}${num('Minimum trades for ranking','minTrades','step="1"')}${inp('Session start','sess.start','time')}${inp('Session end','sess.end','time')}</div>${chk('Apply historical F&amp;O eligibility dates','useElig')}<p class="mut">A stock with a known F&amp;O start or end date is only traded inside that window. A stock with no date on record is treated as eligible throughout.</p>${btn('Use full data range','fit')}`)}
  ${sec('cap','Capital and position sizing',capBody())}
  ${sec('chg','Product and transaction charges',chgBody(),1)}
  </div>`;
}
function stocksBody(A){
  const all=stocksAll(),q=ui.q.trim().toLowerCase();
  const L=all.filter(u=>(ui.filt==='all'||(ui.filt==='data')===hasD(u))&&(!q||u.s.toLowerCase().includes(q)||u.n.toLowerCase().includes(q)));
  return `<div class="row">${A?btn('Reload data from TradeRakshak','adapter','p'):''}</div>
  ${ui.msg?`<p role="status">${ui.msg}</p>`:''}
  <h3>Choose stocks</h3>
  <label class="c"><input type="radio" name="sm" data-sm="all"${cfg.stockMode==='all'?' checked':''}><span>All F&amp;O stocks with data</span></label>
  <label class="c"><input type="radio" name="sm" data-sm="sel"${cfg.stockMode==='sel'?' checked':''}><span>Only the stocks I tick</span></label>
  <div class="row"><input id="q" type="search" placeholder="Search name or symbol" aria-label="Search stocks" value="${esc(ui.q)}" style="flex:1 1 180px;width:auto"><select data-ui="filt" aria-label="Filter by data">${opts({data:'With data',none:'Data unavailable',all:'All stocks'},ui.filt)}</select></div>
  ${cfg.stockMode==='sel'?`<div class="row">${btn('Select all shown','selAll')}${btn('Deselect all','selNone')}</div>`:''}
  <div class="stocks">${L.map(u=>{const d=Object.values(u.data||{});return `<div class="stk"><input type="checkbox" aria-label="Test ${esc(u.s)}" data-stk="${esc(u.s)}"${hasD(u)&&(cfg.stockMode==='all'||cfg.sel.includes(u.s))?' checked':''}${cfg.stockMode==='all'||!hasD(u)?' disabled':''}><div><b>${esc(u.s)}</b> <small>${esc(u.n)}${u.from?' · F&amp;O from '+u.from:''}${u.to?' · until '+u.to:''}</small><small>${d.length?d.map(s=>tfName(s.base)+', '+isoDay(s.t[0])+' to '+isoDay(s.t[s.t.length-1])).join(' · '):'Historical data unavailable'}</small></div><label class="l">Lot<input type="number" min="0" step="1" data-lot="${esc(u.s)}" value="${u.lot??''}" placeholder="Not set"></label></div>`;}).join('')||'<p style="padding:12px;margin:0" class="mut">No stocks match.</p>'}</div>
  <p class="mut" style="margin-top:8px">The F&amp;O list and lot sizes come from the broker's contract list (lot of the nearest expiry). Lot sizes change over time; edit a lot here for an older test period. F&amp;O start and end dates are not stored, so every listed stock is treated as eligible throughout. Candles are the ones stored in TradeRakshak (daily and hourly, IST).</p>`;
}
function screenBody(){
  const C=cfg.screen.conds;
  return `<div style="margin-top:8px">${C.map((c,i)=>`<div class="cond"><div class="h"><label class="c"><input type="checkbox" data-p="screen.conds.${i}.on" data-re="1"${c.on?' checked':''}><span>${i?'<span class="tag">'+c.j+'</span> ':''}${esc(scrName(c))}</span></label>${btn(ui.edit==='s'+i?'Done':'Edit','edit','t',`data-k="s${i}"`)}${btn('Remove','scrDel','t',`data-i="${i}" aria-label="Remove ${esc(scrName(c))}"`)}</div>
  ${ui.edit==='s'+i?`<div class="rules"><div class="f">${i?sel('Join with previous','screen.conds.'+i+'.j',{AND:'AND',OR:'OR'},'data-re="1"'):''}${sel('Compare','screen.conds.'+i+'.a',OPR,'data-re="1"')}${sel('Operator','screen.conds.'+i+'.op',{'>':'Greater than','>=':'Greater or equal','<':'Less than','<=':'Less or equal'},'data-re="1"')}${sel('With','screen.conds.'+i+'.b',OPR,'data-re="1"')}${num('Multiplier','screen.conds.'+i+'.m','data-re="1"')}${c.a==='avgVol'||c.b==='avgVol'?num('Average period (days)','screen.conds.'+i+'.n','step="1" data-re="1"'):''}</div></div>`:''}</div>`).join('')}</div>
  <div class="row">${btn('Add condition','scrAdd')}</div>
  <div class="f">${sel('When the screen is checked','screen.timing',{live:'Same session, volume so far',prev:'Previous completed session'})}${num('Keep a stock qualified for N more sessions','screen.carry','step="1"')}</div>
  <p class="mut">During the day, volume so far is compared with full completed sessions, so a stock qualifies only once it has really passed them. The average uses completed sessions before the current one. AND is applied before OR.</p>`;
}
function condBody(w){
  const L=cfg[w];
  return `<div class="row">${btn('Select all','cAll','',`data-w="${w}"`)}${btn('Clear','cNone','',`data-w="${w}"`)}${btn('Add condition','cAdd','',`data-w="${w}"`)}</div>
  <div>${L.map((c,i)=>{const k=w+c.id,er=c.on||ui.edit===k?condIssue(c):'';return `<div class="cond"><div class="h"><label class="c"><input type="checkbox" data-p="${w}.${i}.on"${c.on?' checked':''}><span>${esc(condName(c))}</span></label>${btn(ui.edit===k?'Done':'Edit','edit','t',`data-k="${k}" aria-label="Edit ${esc(condName(c))}"`)}</div>${er?`<p class="err">This condition ${er}, so it is skipped.</p>`:''}
  ${ui.edit===k?`<div class="rules">${c.rules.map((r,j)=>`<div class="rule">${j?`<select aria-label="Join" data-r="${w}.${i}.${j}.j">${opts({AND:'AND',OR:'OR'},r.j)}</select>`:'<span class="sp"></span>'}<select aria-label="Line" data-r="${w}.${i}.${j}.a">${opts(LN,r.a)}</select><select aria-label="Test" data-r="${w}.${i}.${j}.op">${opts({xb:'crosses below',xa:'crosses above',gt:'greater than',lt:'less than'},r.op)}</select><select aria-label="Against" data-r="${w}.${i}.${j}.b">${opts({L:'a level',K:'%K',D:'%D'},r.b)}</select>${r.b==='L'?`<input aria-label="Level" type="number" inputmode="decimal" min="0" max="100" step="any" data-r="${w}.${i}.${j}.lv" value="${esc(r.lv)}">`:'<span class="sp"></span>'}${c.rules.length>1?btn('✕','rDel','t',`data-w="${w}" data-i="${i}" data-j="${j}" aria-label="Remove rule"`):''}</div>`).join('')}
  <div class="row">${btn('Add rule','rAdd','',`data-w="${w}" data-i="${i}"`)}${btn('Duplicate','cDup','',`data-w="${w}" data-i="${i}"`)}${btn('Delete condition','cDel','t',`data-w="${w}" data-i="${i}"`)}</div></div>`:''}</div>`;}).join('')||'<p class="mut">No conditions yet.</p>'}</div>
  ${w==='exit'?chk('Skip pairs whose exit level is at or above the entry level','skipCross'):'<p class="mut" style="margin-top:8px">Each ticked entry is paired with each ticked exit. Exact duplicates are tested once.</p>'}`;
}
function riskBody(){
  const eq=cfg.product==='eq';
  return `<div class="f">${num('Stop loss (%, 0 = off)','risk.sl')}${num('Target profit (%, 0 = off)','risk.tp')}${num('Maximum holding sessions (0 = off)','risk.maxSess','step="1"')}${num('Maximum holding candles (0 = off)','risk.maxBars','step="1"')}${inp('Square-off time','risk.sq','time')}${inp('No new entries after','risk.cut','time')}</div>
  ${eq?'<p class="mut">Equity intraday shorts must be closed the same day, so square-off is always on.</p>':chk('Mandatory end-of-day square-off (intraday timeframes)','risk.eod')}
  <h3>Exit priority</h3><div>${cfg.priority.filter(p=>PRN[p]).map((p,i,a)=>`<div class="cond h" style="display:flex;align-items:center"><span style="flex:1">${i+1}. ${PRN[p]}</span>${btn('↑','prU','t',`data-k="${p}" ${i?'':'disabled'} aria-label="Move ${PRN[p]} up"`)}${btn('↓','prD','t',`data-k="${p}" ${i<a.length-1?'':'disabled'} aria-label="Move ${PRN[p]} down"`)}</div>`).join('')}</div>
  <div class="f">${sel('Stop and target hit in the same candle','tie',{worst:'Assume the stop was hit first',prio:'Follow my priority order'})}${sel('Fill signals at','exec',{open:'Next candle open',close:'Next candle close'})}${num('Slippage per side (%)','slip')}</div>
  <p class="mut">Stops and targets act inside a candle, so they always come before exits that need the candle to close. Priority settles the rest. A gap through the stop is filled at the worse opening price, and a gap past the target earns nothing extra.</p>`;
}
function capBody(){
  const m=cfg.cap.method;
  return `<div class="f">${num('Initial capital (₹)','cap.initial')}${sel('Position sizing method','cap.method',{pct:'Percentage of equity',amount:'Fixed amount per trade',qty:'Fixed quantity',lots:'Fixed lots'},'data-re="1"')}${m==='pct'?num('Equity per trade (%)','cap.pct'):m==='amount'?num('Capital per trade (₹)','cap.amount'):m==='qty'?num('Quantity (shares)','cap.qty','step="1"'):num('Lots','cap.lots','step="1"')}${num('Margin needed (% of trade value)','cap.margin')}${num('Maximum open positions (0 = no limit)','cap.maxOpen','step="1"')}${num('Maximum trades per day (0 = no limit)','cap.maxDaily','step="1"')}</div>
  ${chk('Allow several open shorts in the same stock','cap.multi')}
  <p class="mut">Capital per trade is used as margin, so ₹5 L at 20% margin controls a ₹25 L position. Futures quantities are rounded down to whole lots, and a trade that cannot afford one lot is skipped.</p>`;
}
function chgBody(){
  const p=cfg.product,H={from:'Effective from',stt:'STT, sell side %',exch:'Exchange charge %',stamp:'Stamp duty, buy side %',sebi:'SEBI %',gst:'GST %'};
  return `<div class="f">${sel('Product','product',{fut:'Stock futures',eq:'Equity intraday (MIS), F&O stocks only'},'data-re="1"')}${num('Brokerage per order (₹)','charges.brkFlat')}${num('Brokerage cap (% of order, 0 = flat fee)','charges.brkPct')}${num('Other charges per order (₹)','charges.other')}</div>
  <h3>Rates by date</h3><div class="tw"><table><thead><tr>${Object.values(H).map(h=>`<th>${h}</th>`).join('')}<th></th></tr></thead><tbody>${cfg.charges[p].map((r,i)=>`<tr>${Object.keys(H).map(k=>`<td><input style="min-width:${k==='from'?150:92}px" aria-label="${H[k]}" type="${k==='from'?'date':'number'}" step="any" data-p="charges.${p}.${i}.${k}" value="${esc(r[k])}"></td>`).join('')}<td>${cfg.charges[p].length>1?btn('✕','chDel','t',`data-i="${i}" aria-label="Remove rate row"`):''}</td></tr>`).join('')}</tbody></table></div>
  <div class="row">${btn('Add rate row','chAdd')}</div>
  <p class="mut">Each trade uses the rates in force on its own dates. Futures STT is 0.05% from 1 April 2026 and was 0.02% before that. Brokerage defaults to ₹20 or 0.03%, whichever is lower. Check older rates and your own broker's charges.</p>`;
}

/* ===== RUN ===== */
function problems(){
  const e=[],C=buildCombos(cfg),I=cfg.ind;
  if(!chosen().length)e.push(['stocks','Select at least one stock that has data']);
  if(!cfg.tfs.length)e.push(['tf','Select a timeframe']);
  if(!C.en.length)e.push(['entry','Select at least one valid entry condition']);else if(!C.ex.length)e.push(['exit','Select an exit condition or set a risk exit']);else if(!C.pairs.length)e.push(['exit','These entries and exits leave no valid combination']);
  if([I.rsi,I.stoch,I.k,I.d].some(x=>!(x>=1)||x%1)||I.rsi<2||I.stoch<2)e.push(['ind','Indicator periods must be whole numbers, 2 or more for RSI and Stochastic']);
  if(cfg.from&&cfg.to&&cfg.from>cfg.to)e.push(['period','From date is after To date']);
  if(!(cfg.isPct>=10&&cfg.isPct<=90))e.push(['period','In-sample share must be 10 to 90%']);
  if(!(cfg.cap.initial>0)||!(cfg.cap.margin>0&&cfg.cap.margin<=100))e.push(['cap','Capital must be above zero and margin between 0 and 100%']);
  if(cfg.screen.conds.some(c=>c.on&&(!(c.n>=1)||c.n%1)))e.push(['screen','Average volume period must be a whole number of days']);
  if(!(hm(cfg.sess.end)>hm(cfg.sess.start)))e.push(['period','Session end must be after session start']);
  return{e,C};
}
function drawBar(){
  const b=$('#bar');if(running){b.innerHTML=`<div><div class="m"><b id="pm">${esc(running.m)}</b><progress id="pg" max="1" value="${running.p}" aria-label="Backtest progress"></progress></div>${btn('Stop','stop')}</div>`;return;}
  const{e,C}=problems(),n=C.pairs.length*cfg.tfs.length;
  if(ui.tab==='results'&&ui.cmp.length&&res){b.innerHTML=`<div><div class="m"><b>${ui.cmp.length} selected</b>Up to 4 to compare</div>${btn('Clear','cmpClr')}${btn('Compare','cmpGo','p')}</div>`;return;}
  b.innerHTML=`<div><div class="m">${ui.toast?`<b role="status">${esc(ui.toast)}</b>`:e.length?`<button class="lnk err" data-act="fix" data-k="${e[0][0]}">${esc(e[0][1])}</button>`:`<b>${n} strategies</b>${C.en.length} entries × ${C.ex.length} exits × ${cfg.tfs.length} timeframe${cfg.tfs.length>1?'s':''}${C.skipped||C.dupes?`, ${C.skipped+C.dupes} redundant skipped`:''}`}</div>${btn('Run backtest','run','p',e.length?'disabled':'')}</div>`;
}
async function run(resumeId){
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
function toast(t){ui.toast=t;drawBar();clearTimeout(toast.t);toast.t=setTimeout(()=>{ui.toast='';drawBar();},4500);}

/* ===== RESULTS ===== */
const SORTS={score:['Balanced score',c=>c.score??-1],win:['Highest win rate',c=>c.all.win],net:['Highest net profit',c=>c.all.net],pf:['Highest profit factor',c=>c.all.pf],dd:['Lowest maximum drawdown',c=>c.all.n?-c.all.ddp:-1e9],rr:['Best risk-to-reward',c=>c.all.rr],n:['Most trades',c=>c.all.n]};
function sorted(){let L=res.combos.filter(c=>(ui.tfF==='all'||c.tf==ui.tfF)&&c.all.n>=ui.minF);const f=SORTS[ui.sort][1];return L.sort((a,b)=>(f(b)-f(a))||(b.all.net-a.all.net)||0);}
const none=t=>`<div class="card"><p>${t}</p>${btn('Go to setup','tab','p','data-k="setup"')}</div>`;
const simNote=()=>(res.demo?'<div class="note"><p><b>Simulated data.</b> These figures come from randomly generated DEMO stocks and say nothing about the real market.</p></div>':'')+(res.stopped?'<div class="note"><p>You stopped this run early, so only the finished strategies are shown.</p></div>':'')+(res.saved?`<div class="note"><p>Backtest run on ${new Date(res.at).toLocaleString('en-IN')}.</p>${btn('Load this configuration','runCfg','',`data-id="${res.saved}"`)}</div>`:'');
function vResults(){
  if(!res)return none('No results yet. Run a backtest from the setup screen and every entry and exit combination will be listed here.');
  const L=sorted(),rob=res.combos.filter(c=>c.robust).length,prof=res.combos.filter(c=>c.all.net>0).length,b=res.combos.filter(c=>c.score!==null).sort((a,b)=>b.score-a.score)[0],mt=res.cfg.minTrades;
  return simNote()+`<div class="card"><h2>${prof} of ${res.combos.length} strategies made money after charges</h2>
  <p>${rob?`${rob} ${rob===1?'was':'were'} profitable in both the in-sample and out-of-sample periods with at least ${mt} trades.`:`None was profitable in both the in-sample and out-of-sample periods with at least ${mt} trades.`} ${b?`Best balanced score: <button class="lnk" data-act="open" data-id="${b.id}">${esc(comboName(b))}</button> on ${tfName(b.tf)}, ${pct(b.all.win)} win rate, ${pnl(b.all.net)} net.${b.robust?'':' It did not stay profitable in both periods.'}`:`No strategy reached ${mt} trades with results in both periods, so none is ranked.`}</p>
  <p class="mut">With this many combinations, some look good by luck. Trust the out-of-sample columns over the overall ones.</p>
  <div class="row">${btn('Export all to Excel','xAll')}${btn('CSV','cAllx')}</div></div>
  <div class="f">${`<label class="l">Sort by<select data-ui="sort">${opts(Object.fromEntries(Object.entries(SORTS).map(([k,v])=>[k,v[0]])),ui.sort)}</select></label><label class="l">Timeframe<select data-ui="tfF">${opts(Object.assign({all:'All timeframes'},Object.fromEntries(res.cfg.tfs.map(t=>[' '+t,tfName(t)]))),ui.tfF==='all'?'all':' '+ui.tfF)}</select></label><label class="l">Minimum trades<input type="number" min="0" step="1" data-ui="minF" value="${ui.minF}"></label>`}</div>
  <div class="tw"><table class="stick"><thead><tr><th>Strategy</th><th>Compare</th>${COLS.map(c=>`<th>${c[0]}</th>`).join('')}</tr></thead><tbody>${L.slice(0,ui.show).map(c=>`<tr class="k" data-row="${c.id}"><td><button class="lnk" data-act="open" data-id="${c.id}">${esc(comboName(c))}</button> ${c.robust?'<span class="tag">Held up out of sample</span>':c.few?'<span class="tag w">Few trades</span>':''}</td><td><input type="checkbox" aria-label="Compare" data-cmp="${c.id}"${ui.cmp.includes(c.id)?' checked':''}></td>${COLS.map(k=>`<td>${k[1](c)}</td>`).join('')}</tr>`).join('')||`<tr><td>No strategy matches these filters.</td></tr>`}</tbody></table></div>
  ${L.length>ui.show?btn(`Show more (${L.length-ui.show} left)`,'more'):''}
  ${screenReport()}`;
}
const COLS=[['Timeframe',c=>tfName(c.tf)],['Score',c=>c.score===null?'–':nf(c.score)],['Trades',c=>nf(c.all.n)],['Win rate',c=>pct(c.all.win)],['Net profit',c=>pnl(c.all.net)],['Profit factor',c=>rat(c.all.pf)],['Max drawdown',c=>pct(c.all.ddp)],['Risk to reward',c=>rat(c.all.rr)],
 ['In-sample net',c=>pnl(c.is.net)],['Out-of-sample net',c=>pnl(c.oos.net)],['In-sample PF',c=>c.is.n?rat(c.is.pf):'–'],['Out-of-sample PF',c=>c.oos.n?rat(c.oos.pf):'–'],['Out-of-sample trades',c=>nf(c.oos.n)],
 ['Winners',c=>nf(c.all.w)],['Losers',c=>nf(c.all.l)],['Gross profit',c=>inr(c.all.gp)],['Gross loss',c=>inr(c.all.gl)],['Average win',c=>inr(c.all.aw)],['Average loss',c=>inr(-c.all.al)],['Average holding',c=>dur(c.all.ms)],['Win streak',c=>c.all.mw],['Loss streak',c=>c.all.ml],['Charges',c=>inr(c.all.chg)]];
function screenReport(){
  const S=Object.values(res.screen||{});if(!S.length)return'';const WL=stockWL();const nd=[...new Set((res.noData||[]).map(x=>x.s+' ('+tfName(x.tf)+')'))];
  return `<h2>Stocks identified by the volume screen</h2><p class="mut">Counted at each session's close, inside the tested dates.${WL?` Win and loss counts are trades of ${esc(comboName(WL.c))}, ${tfName(WL.c.tf)}; pick another strategy to see its counts.`:''}</p><div class="tw" style="max-height:340px"><table><thead><tr><th>Stock</th><th>Sessions</th><th>Total qualify</th><th>Win count</th><th>Loss count</th><th>Share</th><th>Last qualified</th><th class="tl">Note</th></tr></thead><tbody>${S.sort((a,b)=>b.last-a.last||b.q-a.q).map(r=>`<tr><td>${esc(r.s)}</td><td>${r.sess}</td><td>${r.q}</td><td>${WL&&WL.w?WL.w[r.s]||0:'…'}</td><td>${WL&&WL.w?WL.l[r.s]||0:'…'}</td><td>${r.sess?pct(r.q/r.sess*100):'–'}</td><td>${r.last?isoDay(r.last):'–'}</td><td class="tl">${r.warm?'Not enough candles for warm-up on every timeframe':''}</td></tr>`).join('')}</tbody></table></div>${nd.length?`<p class="mut">No usable data: ${esc(nd.join(', '))}</p>`:''}`;
}

/* ===== HEATMAP ===== */
const HM={win:['Win rate',m=>m.win,x=>nf(x,0)+'%'],net:['Net profit',m=>m.net,inrS,x=>{const a=Math.abs(x);return sg(x)+(a>=1e7?nf(a/1e7,1)+'Cr':a>=1e5?nf(a/1e5,1)+'L':a>=1e3?nf(a/1e3)+'K':nf(a));}],pf:['Profit factor',m=>m.pf,x=>x===Infinity?'∞':nf(x,2)],dd:['Maximum drawdown',m=>m.ddp,x=>nf(x,1)+'%']};
const css=v=>getComputedStyle(document.documentElement).getPropertyValue(v).trim();
const hex=h=>[1,3,5].map(i=>parseInt(h.slice(i,i+2),16));
const mix=(a,b,t)=>{a=hex(a);b=hex(b);return'#'+a.map((x,i)=>Math.round(x+(b[i]-x)*t).toString(16).padStart(2,'0')).join('');};
const lum=h=>{const c=hex(h).map(v=>{v/=255;return v<=.03928?v/12.92:((v+.055)/1.055)**2.4;});return .2126*c[0]+.7152*c[1]+.0722*c[2];};
const inkOn=h=>lum(h)>.19?'#10161d':'#fff';
function rowLevel(c){const a=levelOf(c.e,'xb');if(ui.hmRow==='level')return a;const r=c.e.rules;return r.length===3&&r[0].op==='xb'&&r[0].b==='D'&&r[1].a==='K'&&r[1].op==='gt'&&r[2].a==='D'&&r[2].op==='gt'&&+r[1].lv===+r[2].lv&&r[1].b==='L'&&r[2].b==='L'&&r[1].j==='AND'&&r[2].j==='AND'?+r[1].lv:null;}
function vHeat(){
  if(!res)return none('The entry and exit heatmap appears here after a backtest.');
  const tf=ui.hmTf??(ui.hmTf=res.combos.find(c=>c.id===ui.sel)?.tf??res.combos[0].tf),M=HM[ui.hm],G={},rs=new Set(),cs=new Set();
  res.combos.filter(c=>c.tf===tf).forEach(c=>{const a=rowLevel(c),b=levelOf(c.x,'xa');if(a===null||b===null)return;rs.add(a);cs.add(b);G[a+'_'+b]=c;});
  const rows=[...rs].sort((a,b)=>b-a),cols=[...cs].sort((a,b)=>a-b),V=Object.values(G).filter(c=>c.all.n).map(c=>M[1](c.all)).filter(isFinite);
  const dark=css('--card')!=='#fff',lo=Math.min(...V),hi=Math.max(...V),div=ui.hm==='net'||ui.hm==='pf',mid=ui.hm==='pf'?1:0,ext=Math.max(1e-9,...V.map(v=>Math.abs(v-mid)));
  const s0=dark?'#0f2f5c':'#cce3fd',s1=dark?'#84b9f3':'#1757ac';
  const col=v=>{if(v===Infinity)return css('--s1');if(div){const t=Math.min(1,Math.abs(v-mid)/ext);return mix(css('--mid'),v>=mid?css('--s1'):css('--neg'),t);}return mix(s0,s1,hi>lo?(v-lo)/(hi-lo):.5);};
  return simNote()+`<div class="f"><label class="l">Metric<select data-ui="hm">${opts(Object.fromEntries(Object.entries(HM).map(([k,v])=>[k,v[0]])),ui.hm)}</select></label><label class="l">Timeframe<select data-ui="hmTf">${res.cfg.tfs.map(t=>`<option value="${t}"${t===tf?' selected':''}>${tfName(t)}</option>`).join('')}</select></label><label class="l">Entry type<select data-ui="hmRow">${opts({level:'%K crosses below level',cross:'%K crosses below %D, both above level'},ui.hmRow)}</select></label></div>
  <div class="card"><h2>${M[0]} by entry and exit level, ${tfName(tf)}</h2>${rows.length&&cols.length?`<p class="mut">Rows are entry levels. Columns are %K crosses above exit levels. Tap a cell for its full results.</p>
  <div class="heat" style="grid-template-columns:44px repeat(${cols.length},minmax(0,1fr))"><div>${'Entry'}</div>${cols.map(c=>`<div style="min-height:28px">Exit ${c}</div>`).join('')}${rows.map(r=>`<div><b>${r}</b></div>`+cols.map(c=>{const g=G[r+'_'+c];if(!g)return'<div class="na">–</div>';if(!g.all.n)return'<div class="na">No trades</div>';const v=M[1](g.all),k=col(v);return `<button data-act="open" data-id="${g.id}" class="${g.few?'few':''}" style="background:${k};color:${inkOn(k)}" data-tip="Entry ${r}, exit ${c}|Net ${inr(g.all.net)}|Win rate ${pct(g.all.win)}|Profit factor ${rat(g.all.pf)}|Drawdown ${pct(g.all.ddp)}|${g.all.n} trades" aria-label="Entry ${r}, exit ${c}: ${M[0]} ${M[2](v)}, ${g.all.n} trades">${(M[3]||M[2])(v)}<small>${g.all.n}</small></button>`;}).join('')).join('')}</div>
  <div class="scale">${div?`<span>${M[2](mid-ext<0&&ui.hm==='pf'?0:mid-ext)}</span><i style="background:linear-gradient(90deg,${css('--neg')},${css('--mid')},${css('--s1')})"></i><span>${M[2](mid+ext)}</span>`:`<span>${V.length?M[2](lo):''}</span><i style="background:linear-gradient(90deg,${s0},${s1})"></i><span>${V.length?M[2](hi):''}</span>`}</div><p class="mut">${ui.hm==='net'?'Amounts are in rupees. ':''}The small number is the trade count. A dashed outline means fewer than ${res.cfg.minTrades} trades.</p>`:'<p>This run has no combinations of that type. Tick the level-based entries and exits in setup and run again.</p>'}</div>`;
}

/* ===== STRATEGY DETAIL ===== */
const net=(t,i)=>t[i+T.gross]-t[i+T.chg];
function tradeIdx(c,by=T.xt){const a=[];for(let i=0;i<c.tr.length;i+=T.W)a.push(i);return a.sort((x,y)=>c.tr[x+by]-c.tr[y+by]);}
function vStrategy(){
  if(!res)return none('Pick a strategy from the results or heatmap to see its trades and charts.');
  const c=res.combos.find(x=>x.id===ui.sel)||res.combos[0];ui.sel=c.id;
  const m=c.all,I=[['Total trades',m=>nf(m.n)],['Winning trades',m=>nf(m.w)],['Losing trades',m=>nf(m.l)],['Win rate',m=>pct(m.win)],['Gross profit',m=>inr(m.gp)],['Gross loss',m=>inr(m.gl)],['Net profit',m=>pnl(m.net)],['Average profit per winner',m=>inr(m.aw)],['Average loss per loser',m=>inr(-m.al)],['Expectancy per trade',m=>pnl(m.exp)],['Profit factor',m=>m.n?rat(m.pf):'–'],['Risk to reward',m=>m.n?rat(m.rr):'–'],['Maximum drawdown',m=>inr(m.dd)+' ('+pct(m.ddp)+')'],['Average holding',m=>dur(m.ms)+', '+nf(m.bars,1)+' candles'],['Longest winning streak',m=>m.mw],['Longest losing streak',m=>m.ml],['Transaction charges',m=>inr(m.chg)]];
  if(!c.tr)SRV.trades(c).then(()=>{if(ui.tab==='strategy')render();});const P=res.tfs&&res.tfs[c.tf],sk=c.skip||{};
  return simNote()+`<h2>${esc(comboName(c))}</h2><p>${tfName(c.tf)}${P?`, ${isoDay(P.lo)} to ${isoDay(P.hi)}. Out-of-sample starts ${isoDay(P.split)}.`:''} ${c.robust?'<span class="tag">Held up out of sample</span>':c.few?'<span class="tag w">Few trades</span>':''}</p>
  <div class="ms">${[['Net profit',pnl(m.net,inrS)],['Win rate',pct(m.win)],['Profit factor',m.n?rat(m.pf):'–'],['Max drawdown',pct(m.ddp)],['Trades',nf(m.n)],['Risk to reward',m.n?rat(m.rr):'–']].map(x=>`<div><span>${x[0]}</span><b>${x[1]}</b></div>`).join('')}</div>
  <div class="tw"><table><thead><tr><th>Measure</th><th>Overall</th><th>In-sample</th><th>Out-of-sample</th></tr></thead><tbody>${I.map(r=>`<tr><td>${r[0]}</td><td>${r[1](c.all)}</td><td>${r[1](c.is)}</td><td>${r[1](c.oos)}</td></tr>`).join('')}</tbody></table></div>
  <p class="mut">Wins, losses and gross figures are after charges and slippage. Drawdown is measured on closed trades.${sk.busy!==undefined?` Of ${nf(c.sigs)} qualified signals, ${nf(sk.busy)} were skipped because the stock already had a short open, ${nf(sk.slots+sk.daily)} by position or daily limits, and ${nf(sk.size+sk.margin)} for lack of capital.`:''}</p>
  ${c.tr&&c.all.n?`<div class="card"><h3>Equity curve</h3><div id="chE"></div><h3>Drawdown</h3><div id="chD"></div></div>
  <div class="g2"><div class="card"><h3>Net profit by month</h3><div id="chM"></div></div><div class="card"><h3>Net profit by stock</h3><div id="chS"></div></div></div>
  ${stockSummary(c)}<h2>Trades</h2><div class="row">${btn('Export to Excel','xT','p')}${btn('Export CSV','cT')}</div>${tradeTable(c)}`:c.tr?'<div class="card"><p>This strategy never opened a trade on this data. Try other levels, a looser screen or a longer period.</p></div>':'<p class="mut">Loading trades…</p>'}`;
}
const TH=['Stock symbol','Stock name','Trading date','Entry date','Entry time','Entry price','Entry %K','Entry %D','Entry condition','Exit date','Exit time','Exit price','Exit %K','Exit %D','Exit condition','Holding period','Quantity','Gross P&L','Transaction charges','Net P&L','Status'];
const r2=x=>Math.round(x*100)/100;
function tradeRow(c,i){if(c.rows)return c.rows[i/T.W];const t=c.tr,P=res.tfs[c.tf],s=P.st[t[i+T.si]],g=t[i+T.sig],x=t[i+T.x],w=WHY[t[i+T.why]],e=t[i+T.et],q=t[i+T.xt],D=c.tf===1440,kx=(w==='ST'||w==='MH')&&t[i+T.xt]===s.B.t[x]?x-1:x;
  return[s.s,s.u.n,isoDay(e),isoDay(e),D?(res.cfg.exec==='open'?'Open':'Close'):isoTime(e),r2(t[i+T.ep]),r2(s.K[g]),r2(s.D[g]),condName(c.e),isoDay(q),D?(q===s.B.t[x]?'Open':w==='SL'||w==='TP'?'Intraday':'Close'):isoTime(q),r2(t[i+T.xp]),r2(s.K[kx]),r2(s.D[kx]),w==='ST'?condName(c.x):REASONS[w],t[i+T.bars]+(t[i+T.bars]===1?' candle':' candles'),t[i+T.q],r2(t[i+T.gross]),r2(t[i+T.chg]),r2(net(t,i)),net(t,i)>0?'Win':'Loss'];}
function tradeTable(c){
  const L=tradeIdx(c,T.et),n=50,pg=Math.min(ui.tpage,Math.ceil(L.length/n)-1),mny=new Set([5,11,17,18,19]);
  return `<div class="tw"><table class="tt"><thead><tr>${TH.map((h,k)=>`<th class="${[1,8,14].includes(k)?'tl':''}">${esc(h)}</th>`).join('')}</tr></thead><tbody>${L.slice(pg*n,pg*n+n).map(i=>{const r=tradeRow(c,i);return`<tr>${r.map((v,k)=>`<td class="${[1,8,14].includes(k)?'tl':''}">${k===17||k===19?pnl(v,x=>sg(x)+nf(Math.abs(x),2)):mny.has(k)||[6,7,12,13].includes(k)?nf(v,2):esc(k===16?nf(v):v)}</td>`).join('')}</tr>`;}).join('')}</tbody></table></div>
  <div class="row">${btn('Previous','tp','',`data-d="-1" ${pg?'':'disabled'}`)}<span class="mut">${pg*n+1}–${Math.min(L.length,pg*n+n)} of ${nf(L.length)}</span>${btn('Next','tp','',`data-d="1" ${pg*n+n<L.length?'':'disabled'}`)}</div>`;
}

/* ===== CHARTS ===== */
const nice=(a,b)=>{if(a===b){a-=1;b+=1;}const r=(b-a)/4,p=10**Math.floor(Math.log10(r)),s=[1,2,2.5,5,10].map(x=>x*p).find(x=>x>=r),o=[];for(let v=Math.floor(a/s)*s;v<=b+s*.999;v+=s)o.push(Math.abs(v)<s/1e6?0:v);return o;};
function lineChart(el,ser,fmt,o={}){
  if(!el)return;const W=Math.max(260,el.clientWidth),H=o.h||210,xs=ser.flatMap(s=>s.p.map(q=>q[0])),ys=ser.flatMap(s=>s.p.map(q=>q[1]));if(!xs.length)return;
  const tk=nice(Math.min(...minmax(ys)),Math.max(...minmax(ys))),y0=tk[0],y1=tk[tk.length-1],[x0,x1]=minmax(xs),L=Math.max(...tk.map(v=>fmt(v).length))*6.6+8,X=v=>L+(W-L-10)*(v-x0)/((x1-x0)||1),Y=v=>10+(H-34)*(1-(v-y0)/(y1-y0));
  const nT=W<480?3:5;
  el.innerHTML=(ser.length>1?`<div class="leg">${ser.map(s=>`<span><i style="background:${s.c}"></i>${esc(s.n)}</span>`).join('')}</div>`:'')+`<svg viewBox="0 0 ${W} ${H}" height="${H}" role="img" aria-label="${esc(o.label||'')}">${tk.map(v=>`<line x1="${L}" x2="${W}" y1="${Y(v)}" y2="${Y(v)}" stroke="var(--line)"/><text x="${L-6}" y="${Y(v)+4}" text-anchor="end">${fmt(v)}</text>`).join('')}
  ${Array.from({length:nT},(_,i)=>{const v=x0+(x1-x0)*i/(nT-1);return`<text x="${X(v)}" y="${H-4}" text-anchor="${i?i===nT-1?'end':'middle':'start'}">${new Date(v).toLocaleDateString('en-IN',{month:'short',year:'2-digit',timeZone:'UTC',day:x1-x0<120*DAYMS?'numeric':undefined})}</text>`;}).join('')}
  ${o.split&&o.split>x0&&o.split<x1?`<line x1="${X(o.split)}" x2="${X(o.split)}" y1="10" y2="${H-24}" stroke="var(--line2)" stroke-dasharray="4 4"/><text${o.h?' display="none"':''} x="${X(o.split)-5}" y="20" text-anchor="end">Out-of-sample →</text>`:''}
  ${ser.map(s=>{const st=Math.max(1,Math.floor(s.p.length/1500)),q=s.p.filter((_,i)=>i%st===0||i===s.p.length-1);return`<path d="${q.map((a,i)=>(i?'H'+X(a[0]).toFixed(1)+'V':'M'+X(a[0]).toFixed(1)+' ')+Y(a[1]).toFixed(1)).join('')}" fill="none" stroke="${s.c}" stroke-width="2" stroke-linejoin="round"/>`;}).join('')}<line class="cr" y1="10" y2="${H-24}" stroke="var(--ink2)" style="display:none"/><rect x="${L}" y="0" width="${W-L}" height="${H}" fill="transparent"/></svg>`;
  const sv=$('svg',el),cr=$('.cr',el);
  sv.onpointermove=sv.onpointerdown=e=>{const b=sv.getBoundingClientRect(),v=x0+((e.clientX-b.left)/b.width*W-L)/(W-L-10)*(x1-x0);if(v<x0||v>x1+1)return;const at=ser.map(s=>{let a=0,z=s.p.length-1;while(a<z){const m=(a+z+1)>>1;if(s.p[m][0]<=v)a=m;else z=m-1;}return s.p[a];});
    cr.style.display='';cr.setAttribute('x1',X(v));cr.setAttribute('x2',X(v));tip(e,[isoDay(v),...ser.map((s,i)=>(ser.length>1?s.n+': ':'')+fmt(at[i][1]))]);};
  sv.onpointerleave=()=>{cr.style.display='none';hideTip();};
}
const minmax=a=>{let x=Infinity,y=-Infinity;for(const v of a){if(v<x)x=v;if(v>y)y=v;}return[x,y];};
function hbars(el,rows,fmt,o={}){ // rows: [label,value]
  if(!el)return;const v=rows.map(r=>r[1]).filter(isFinite),lo=Math.min(0,...v),hi=Math.max(0,...v),W=(hi-lo)||1,pad=o.pad||26,p=x=>(lo<0?pad:0)+(x-lo)/W*(100-pad-(lo<0?pad:0));
  el.innerHTML=`<div class="hb">${rows.map(([n,x0])=>{const x=isFinite(x0)?x0:hi,a=p(Math.min(0,x)),w=Math.max(.4,p(Math.max(0,x))-a);return`<div>${esc(n)}</div><div class="tr"><i style="left:${a}%;width:${w}%;background:${x<0?'var(--neg)':'var(--s1)'};border-radius:${x<0?'4px 0 0 4px':'0 4px 4px 0'}"></i><span style="${x<0?`right:${100-a}%`:`left:${a+w}%`}">${fmt(x0)}</span></div>`;}).join('')}</div>`;
}
function columns(el,rows,fmt){
  if(!el)return;const W=Math.max(260,el.clientWidth),H=220,v=rows.map(r=>r[1]),tk=nice(Math.min(0,...v),Math.max(0,...v)),y0=tk[0],y1=tk[tk.length-1],L=Math.max(...tk.map(x=>fmt(x).length))*6.6+8,bw=(W-L)/rows.length,w=Math.min(24,Math.max(2,bw-2)),Y=x=>8+(H-32)*(1-(x-y0)/(y1-y0)),ev=Math.ceil(rows.length/Math.max(2,Math.floor((W-L)/58)));
  el.innerHTML=`<svg viewBox="0 0 ${W} ${H}" height="${H}" role="img" aria-label="Net profit by month">${tk.map(x=>`<line x1="${L}" x2="${W}" y1="${Y(x)}" y2="${Y(x)}" stroke="var(--${x===0?'line2':'line'})"/><text x="${L-6}" y="${Y(x)+4}" text-anchor="end">${fmt(x)}</text>`).join('')}${rows.map(([n,x],i)=>{const cx=L+bw*i+bw/2,h=Math.max(1,Math.abs(Y(x)-Y(0))),r=Math.min(4,w/2,h),a=cx-w/2,y=Y(0),d=x>=0?`M${a} ${y}V${y-h+r}q0 ${-r} ${r} ${-r}H${a+w-r}q${r} 0 ${r} ${r}V${y}Z`:`M${a} ${y}V${y+h-r}q0 ${r} ${r} ${r}H${a+w-r}q${r} 0 ${r} ${-r}V${y}Z`;return`<path d="${d}" fill="var(--${x<0?'neg':'s1'})"/>${i%ev?'':`<text x="${cx}" y="${H-4}" text-anchor="middle">${n}</text>`}<rect x="${L+bw*i}" y="0" width="${bw}" height="${H-20}" fill="transparent" data-tip="${n}|${inr(x)}"/>`;}).join('')}</svg><details><summary class="mut" style="cursor:pointer;padding:6px 0">Show as table</summary><div class="tw" style="max-height:260px"><table><thead><tr><th>Month</th><th>Net profit</th></tr></thead><tbody>${rows.map(r=>`<tr><td>${r[0]}</td><td>${pnl(r[1])}</td></tr>`).join('')}</tbody></table></div></details>`;
}
const tipEl=()=>$('#tip');
function tip(e,lines){const t=tipEl();t.innerHTML=lines.map((l,i)=>i?`<div>${esc(l)}</div>`:`<b>${esc(l)}</b>`).join('');t.style.display='block';const w=t.offsetWidth,h=t.offsetHeight;t.style.left=Math.max(6,Math.min(innerWidth-w-6,e.clientX+12))+'px';t.style.top=Math.max(6,e.clientY-h-14)+'px';}
const hideTip=()=>{tipEl().style.display='none';};
function equity(c){const I0=+res.cfg.cap.initial,P=res.tfs[c.tf];let e=I0,pk=I0;const E=[[P.lo,e]],D=[[P.lo,0]];for(const i of tradeIdx(c)){e+=net(c.tr,i);pk=Math.max(pk,e);const t=c.tr[i+T.xt];E.push([t,e]);D.push([t,-(pk-e)/pk*100]);}return{E,D,split:P.split};}
function drawCharts(){
  if(!res)return;
  if(ui.tab==='strategy'){
    const c=res.combos.find(x=>x.id===ui.sel);if(!c||!c.tr||!c.all.n)return;const q=equity(c);
    lineChart($('#chE'),[{n:'Equity',c:'var(--s1)',p:q.E}],inrS,{split:q.split,label:'Equity curve'});lineChart($('#chD'),[{n:'Drawdown',c:'var(--neg)',p:q.D}],x=>sg(x)+nf(Math.abs(x),1)+'%',{h:150,split:q.split,label:'Drawdown'});
    const M={},S={};for(const i of tradeIdx(c)){const k=isoDay(c.tr[i+T.xt]).slice(0,7);M[k]=(M[k]||0)+net(c.tr,i);const s=res.tfs[c.tf].st[c.tr[i+T.si]].s;S[s]=(S[s]||0)+net(c.tr,i);}
    const mm=Object.keys(M).sort(),all=[];if(mm.length){let[y,m]=mm[0].split('-').map(Number);for(;;){const k=y+'-'+String(m).padStart(2,'0');all.push([k,M[k]||0]);if(k>=mm[mm.length-1])break;if(++m>12){m=1;y++;}}}
    columns($('#chM'),all,inrS);let sr=Object.entries(S).sort((a,b)=>b[1]-a[1]);const el=$('#chS'),big=sr.length>16;if(big)sr=sr.slice(0,8).concat(sr.slice(-8));hbars(el,sr,inrS);if(big)el.insertAdjacentHTML('beforeend','<p class="mut">Best 8 and worst 8 stocks.</p>');
  }
  if(ui.tab==='compare'){
    const f=HM[ui.cmpM],L=res.combos.filter(c=>c.all.n>0&&!c.few);const U=L.length?L:res.combos.filter(c=>c.all.n);
    hbars($('#chT'),U.sort((a,b)=>(ui.cmpM==='dd'?1:-1)*(f[1](a.all)-f[1](b.all))||0).slice(0,12).map(c=>[comboName(c)+' · '+tfName(c.tf),f[1](c.all)]),f[2],{pad:22});
    hbars($('#chF'),tfRows().map(r=>[tfName(r.tf),r.med]),inrS);
    const C=ui.cmp.map(i=>res.combos.find(c=>c.id===i)).filter(c=>c&&c.tr);if(C.length)lineChart($('#chC'),C.map((c,i)=>({n:String.fromCharCode(65+i),c:`var(--s${i+1})`,p:equity(c).E})),inrS,{h:240,label:'Equity curves compared'});
  }
}
function tfRows(){return res.cfg.tfs.map(tf=>{const L=res.combos.filter(c=>c.tf===tf);if(!L.length)return null;const n=L.map(c=>c.all.net).sort((a,b)=>a-b),h=n.length>>1,best=L.filter(c=>c.score!==null).sort((a,b)=>b.score-a.score)[0];return{tf,L,med:n.length%2?n[h]:(n[h]+n[h-1])/2,prof:n.filter(x=>x>0).length,rob:L.filter(c=>c.robust).length,best};}).filter(Boolean);}
function vCompare(){
  if(!res)return none('Comparison charts appear here after a backtest.');
  const C=ui.cmp.map(i=>res.combos.find(c=>c.id===i)).filter(Boolean);
  return simNote()+`<div class="card"><h2>Selected strategies</h2>${C.length?`<ol type="A">${C.map(c=>`<li>${esc(comboName(c))}, ${tfName(c.tf)}</li>`).join('')}</ol><div class="tw"><table><thead><tr><th>Measure</th>${C.map((_,i)=>`<th>${String.fromCharCode(65+i)}</th>`).join('')}</tr></thead><tbody>${COLS.slice(1).map(k=>`<tr><td>${k[0]}</td>${C.map(c=>`<td>${k[1](c)}</td>`).join('')}</tr>`).join('')}</tbody></table></div><div id="chC"></div>`:`<p>Tick up to 4 strategies in the results table to see them side by side.</p>${btn('Go to results','tab','','data-k="results"')}`}</div>
  <div class="card"><h2>Top combinations</h2><div class="f"><label class="l">Metric<select data-ui="cmpM">${opts(Object.fromEntries(Object.entries(HM).map(([k,v])=>[k,v[0]])),ui.cmpM)}</select></label></div><p class="mut">Best 12 with at least ${res.cfg.minTrades} trades${res.combos.some(c=>!c.few)?'':' (none reached that, so all are shown)'}.</p><div id="chT"></div></div>
  <div class="card"><h2>Timeframes</h2><h3>Median net profit per strategy</h3><div id="chF"></div><div class="tw" style="margin-top:12px"><table><thead><tr><th>Timeframe</th><th>Strategies</th><th>Profitable</th><th>Held up out of sample</th><th>Median net</th><th>Best score</th><th class="tl">Best strategy</th></tr></thead><tbody>${tfRows().map(r=>`<tr><td>${tfName(r.tf)}</td><td>${r.L.length}</td><td>${r.prof}</td><td>${r.rob}</td><td>${pnl(r.med)}</td><td>${r.best?nf(r.best.score):'–'}</td><td class="tl">${r.best?esc(comboName(r.best)):'Too few trades'}</td></tr>`).join('')}</tbody></table></div></div>`;
}

/* ===== SAVED ===== */
function vSaved(){
  const D=(k,t='Delete')=>btn(ui.del===k?'Tap again to delete':t,'del','t',`data-k="${k}"`),RC=ui.runCmp.map(i=>DB.runs.find(r=>r.id===i)).filter(Boolean);
  const sm=r=>{const L=r.rows,b=L.filter(x=>x.score!==null).sort((a,b)=>b.score-a.score)[0];return{n:L.length,prof:L.filter(x=>x.all.net>0).length,rob:L.filter(x=>x.robust).length,b};};
  return `<h2>Configurations</h2>${DB.configs.length?DB.configs.map(c=>`<div class="card"><b>${esc(c.name)}</b>${c.id===cfgId?' <span class="tag">Open now</span>':''}<p class="mut">Saved ${new Date(c.at).toLocaleString('en-IN')} · Stoch RSI (${c.cfg.ind.rsi}, ${c.cfg.ind.stoch}, ${c.cfg.ind.k}, ${c.cfg.ind.d}) · ${c.cfg.tfs.map(tfName).join(', ')}</p><div class="row">${btn('Edit','cfgLoad','',`data-id="${c.id}"`)}${btn('Run','cfgRun','',`data-id="${c.id}"`)}${btn('Duplicate','cfgDup','',`data-id="${c.id}"`)}${D('c:'+c.id)}</div></div>`).join(''):'<div class="card"><p>Nothing saved yet. Save a configuration from the setup screen to reuse every setting later.</p></div>'}
  <div class="row">${btn('Export configurations','cfgExp')}${btn('Import','cfgImp')}<input type="file" id="fJ" accept=".json,application/json" hidden></div>
  <h2>Previous backtests</h2>${DB.runs.length?DB.runs.map(r=>{const s=sm(r);return`<div class="card"><label class="c"><input type="checkbox" data-rc="${r.id}"${ui.runCmp.includes(r.id)?' checked':''}><span><b>${esc(r.name)}</b>${r.demo?' <span class="tag w">Simulated data</span>':''}</span></label><p class="mut">${new Date(r.at).toLocaleString('en-IN')} · ${r.nStocks} stocks · ${r.cfg.from} to ${r.cfg.to} · ${s.prof} of ${s.n} profitable</p><div class="row">${btn('View','runView','',`data-id="${r.id}"`)}${btn('Load configuration','runCfg','',`data-id="${r.id}"`)}${D('r:'+r.id)}</div></div>`;}).join(''):'<div class="card"><p>Results you save appear here. The 12 most recent are kept.</p></div>'}
  ${RC.length>1?`<h2>Comparing ${RC.length} saved backtests</h2><div class="tw"><table><thead><tr><th>Backtest</th><th>Strategies</th><th>Profitable</th><th>Held up out of sample</th><th>Best net</th><th>Best win rate</th><th>Best profit factor</th><th>Best drawdown</th><th class="tl">Best balanced strategy</th></tr></thead><tbody>${RC.map(r=>{const s=sm(r),b=s.b;return`<tr><td>${esc(r.name)}<br><span class="mut">${new Date(r.at).toLocaleDateString('en-IN')}</span></td><td>${s.n}</td><td>${s.prof}</td><td>${s.rob}</td>${b?`<td>${pnl(b.all.net)}</td><td>${pct(b.all.win)}</td><td>${rat(b.all.pf)}</td><td>${pct(b.all.ddp)}</td><td class="tl">${esc(comboName(b))}, ${tfName(b.tf)}</td>`:'<td>–</td><td>–</td><td>–</td><td>–</td><td class="tl">Too few trades</td>'}</tr>`;}).join('')}</tbody></table></div><p class="mut">Net, win rate, profit factor and drawdown are for each backtest's best balanced strategy.</p>`:''}`;
}

/* ===== METHOD & INTEGRATION ===== */
function vGuide(){return `<div class="card"><h2>How the backtest works</h2><ol>
<li><b>Screen.</b> Volume and price conditions are checked with only what was known at that candle.</li>
<li><b>Signal.</b> RSI uses Wilder smoothing. Stochastic is taken over RSI, then smoothed into %K and %D with simple averages. When RSI is flat for the whole window, the last value is kept.</li>
<li><b>Fill.</b> A signal on a closed candle is filled on the next candle, less slippage.</li>
<li><b>Order of trades.</b> All stocks share one capital pool in time order. If two signals arrive together, demo stocks and then the F&amp;O list order decide. Exits inside a candle free their capital at that candle's end.</li>
<li><b>Charges.</b> The sell leg uses rates on the entry date and the buy leg those on the exit date. GST applies to brokerage, exchange and SEBI charges.</li>
<li><b>Balanced score.</b> Out of 100, from in-sample results only: profit factor 35, net profit 30, drawdown 20, win rate 15. Strategies under the minimum trade count are not ranked.</li></ol>
<h3>Known limits</h3><ul><li>Drawdown counts closed trades, so intraday dips in open positions are not included.</li><li>Futures margin is a single percentage. Live SPAN and exposure margins vary by stock and day.</li><li>With an expiry column, the near-month contract is used and closed on its last session. The indicator runs across the price gap at rollover.</li><li>One lot size per stock is used for the whole test. Corporate actions are not adjusted, so load adjusted prices.</li><li>Everything runs in this browser. A full F&amp;O list on 1-minute data over several years belongs on your server.</li></ul></div>
<div class="card"><h2>Adding this to TradeRakshak</h2><p>This file runs on its own today. Your existing F&amp;O Volume code was not available, so the steps below are a proposal to check against it, not an analysis of it.</p>
<h3>1. Connect your market data</h3><p>Define this object before the page script and a Fetch button appears in setup. The F&amp;O list refreshes from it each time the page opens.</p>
<pre>window.TradeRakshakAdapter = {
  // [{symbol, name, lot, from, to}]  dates: YYYY-MM-DD or ''
  getUniverse: async () =&gt; [...],
  // rows: [["2026-12-21 09:15", open, high, low, close, volume, expiry?], ...]
  getCandles: async ({symbol, interval, from, to}) =&gt; rows
}</pre>
<h3>2. Match your theme</h3><p>Colours are variables at the top of the style block.</p>
<h3>3. New tables only</h3><div class="tw"><table><thead><tr><th>Table</th><th class="tl">Holds</th><th class="tl">Linked to</th></tr></thead><tbody>${[['bt_config','Name, owner, full settings, version','User'],['bt_config_indicator','RSI, Stochastic, %K, %D, warm-up','bt_config'],['bt_config_entry_condition','Rule group, line, operator, level, AND/OR','bt_config'],['bt_config_exit_condition','Rule group, priority, stop, target, holding limits','bt_config'],['bt_run','Settings snapshot, dates, status, progress','bt_config'],['bt_combo_result','Timeframe, entry, exit, all metrics per sample','bt_run'],['bt_trade','Every field in the trade report','bt_combo_result']].map(r=>`<tr><td>${r[0]}</td><td class="tl">${r[1]}</td><td class="tl">${r[2]}</td></tr>`).join('')}</tbody></table></div><p>Candles stay in your existing market-data tables. No existing table changes.</p>
<h3>4. New API routes</h3><pre>GET    /fno/short-backtest/universe
GET    /fno/short-backtest/candles
GET|POST|PUT|DELETE /fno/short-backtest/configs
POST   /fno/short-backtest/runs
GET    /fno/short-backtest/runs/:id
POST   /fno/short-backtest/runs/:id/stop
GET    /fno/short-backtest/runs/:id/trades</pre>
<h3>5. Suggested order</h3><ol><li>Review the current F&amp;O Volume screen, APIs and candle storage.</li><li>Add the menu entry and this screen behind a feature switch.</li><li>Connect the universe and candle routes.</li><li>Move saved configurations and runs from the browser to the new tables.</li><li>Move the engine to a background job for large runs. It has no screen code in it, so it can run on Node as it is.</li><li>Check a sample of trades by hand against your charts, then release.</li></ol></div>`;}

/* ===== RENDER ===== */
const TABS={setup:['Setup',vSetup],results:['Results',vResults],heat:['Heatmap',vHeat],strategy:['Strategy',vStrategy],compare:['Compare',vCompare],saved:['Saved',vSaved],guide:['Method',vGuide]};
function render(top){
  const sy=scrollY,sc=$('.stocks')?.scrollTop||0;
  $('#nav').innerHTML=Object.entries(TABS).map(([k,v])=>`<button role="tab" aria-selected="${ui.tab===k}" data-act="tab" data-k="${k}">${v[0]}</button>`).join('');
  $('#main').innerHTML=TABS[ui.tab][1]();drawBar();hideTip();drawCharts();
  if(top){scrollTo(0,0);const a=$('#nav [aria-selected=true]'),n=$('#nav');n.scrollLeft=a.offsetLeft-n.clientWidth/2+a.clientWidth/2;}else{scrollTo(0,sy);const s=$('.stocks');if(s)s.scrollTop=sc;}
}
function sums(){$$('[data-sum]').forEach(e=>e.textContent=SUM[e.dataset.sum]());drawBar();}
function goto(t){ui.tab=t;ui.del=null;render(true);}

/* ===== FILES ===== */
function download(name,parts,type){const u=URL.createObjectURL(new Blob(parts,{type})),a=document.createElement('a');a.href=u;a.download=name;document.body.appendChild(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(u),2e4);}
const csvOut=rows=>'\ufeff'+rows.map(r=>r.map(v=>{v=String(v??'');return/[",\n]/.test(v)?'"'+v.replace(/"/g,'""')+'"':v;}).join(',')).join('\r\n');
const XT='application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
const plain=h=>{const d=document.createElement('div');d.innerHTML=h;return d.textContent;};
function flat(o,p='',a=[]){for(const k in o){const v=o[k];if(v&&typeof v==='object'&&!(Array.isArray(v)&&typeof v[0]!=='object'))flat(v,p+k+'.',a);else a.push([p+k,Array.isArray(v)?v.join(', '):typeof v==='boolean'?(v?'Yes':'No'):v]);}return a;}
function cfgSheet(){const c=res.cfg;return[['Setting','Value'],...(res.demo?[['DATA SOURCE','SIMULATED DEMO DATA, not market prices']]:[]),['Entry conditions tested',res.en?res.en.map(condName).join('; '):c.entry.filter(x=>x.on).map(condName).join('; ')],['Exit conditions tested',c.exit.filter(x=>x.on).map(condName).join('; ')],['Volume screen',c.screen.conds.filter(x=>x.on).map((x,i)=>(i?x.j+' ':'')+scrName(x)).join(' ')],...flat({...c,entry:undefined,exit:undefined,sel:undefined,screen:{timing:c.screen.timing,carry:c.screen.carry}}).filter(r=>r[1]!==undefined)];}
const fin=x=>isFinite(x)?r2(x):'No losses';
const MH=[['Trades','n'],['Winning trades','w'],['Losing trades','l'],['Win rate %','win'],['Gross profit','gp'],['Gross loss','gl'],['Net profit','net'],['Average win','aw'],['Average loss','al'],['Profit factor','pf'],['Risk to reward','rr'],['Max drawdown','dd'],['Max drawdown %','ddp'],['Average holding candles','bars'],['Max winning streak','mw'],['Max losing streak','ml'],['Transaction charges','chg']];
function allRows(){return[['Timeframe','Entry condition','Exit condition','Balanced score',...MH.map(h=>h[0]),...['n','win','net','pf','ddp'].flatMap(k=>['In-sample ','Out-of-sample '].map(p=>p+MH.find(h=>h[1]===k)[0]))],...sorted().map(c=>[tfName(c.tf),condName(c.e),condName(c.x),c.score===null?'Not ranked':r2(c.score),...MH.map(h=>fin(c.all[h[1]])),...['n','win','net','pf','ddp'].flatMap(k=>[fin(c.is[k]),fin(c.oos[k])])])];}
const pre=()=>res.demo?'SIMULATED_':'';
async function loadCandles(files){
  const names=new Set(uni.map(u=>u.s)),by={};uni.forEach(u=>by[u.s]=u);let rows=0,bad=0;const unk=new Set(),errs=[],got=new Set();
  ui.msg='Reading files…';render();
  for(const f of files){try{
    const base=f.name.toUpperCase().replace(/\.[^.]+$/,''),tok=base.split(/[_\s]+/).map(normSym),fb=tok.find(t=>names.has(t))||(names.has(normSym(base))?normSym(base):null);
    const{out,rep}=parseCandles(await f.text(),fb,s=>names.has(s));if(rep.err){errs.push(`${esc(f.name)}: ${rep.err}`);continue;}
    rows+=rep.rows;bad+=rep.bad;rep.unknown.forEach(x=>unk.add(x));for(const s in out){addSeries(by[s],out[s]);got.add(s);}
  }catch(e){errs.push(`${esc(f.name)}: could not be read`);}}
  if(got.size){demo=[];if(cfg.stockMode==='sel')cfg.sel=[...new Set(cfg.sel.filter(s=>names.has(s)).concat([...got]))];fitToData();}
  const nl=[...got].filter(s=>!by[s].lot);
  ui.msg=(got.size?`Loaded ${nf(rows)} candles for ${got.size} stock${got.size>1?'s':''}. `:'No candles were loaded. ')+(bad?`${nf(bad)} invalid rows were ignored. `:'')+(unk.size?`Skipped symbols outside the F&amp;O list: ${esc([...unk].slice(0,8).join(', '))}${unk.size>8?` and ${unk.size-8} more`:''}. `:'')+(nl.length?`Set a lot size for ${esc(nl.join(', '))}; one share is assumed until then. `:'')+(errs.length?`<span class="err">${errs.join('. ')}.</span>`:'');
  render();
}
function addSeries(u,s){u.data=u.data||{};const p=u.data[s.base];const m=p?rowsToSeries(p.rows.concat(s.rows)):s;u.data[m.base]=m;}
function mergeUniverse(L){const by={};uni.forEach(u=>by[u.s]=u);const keep=new Set();for(const r of L){const s=normSym(r.symbol||'');if(!s)continue;keep.add(s);const u=by[s]||(by[s]={s,n:s,lot:null,from:'',to:'',data:{}});if(r.name)u.n=r.name;if(+r.lot>0)u.lot=+r.lot;if(r.from!==undefined)u.from=r.from||'';if(r.to!==undefined)u.to=r.to||'';}
  uni=Object.values(by).filter(u=>keep.has(u.s)).sort((a,b)=>a.s<b.s?-1:1);return keep.size;}
async function loadUniverse(f){
  const L=(await f.text()).replace(/^\ufeff/,'').split(/\r?\n/).filter(x=>x.trim()).map(l=>splitCsv(l,',').map(x=>x.trim())),h=(L.shift()||[]).map(x=>x.toLowerCase().replace(/[^a-z]/g,'')),ix=n=>h.findIndex(x=>n.includes(x)),a={symbol:ix(['symbol']),name:ix(['name','underlying','company']),lot:ix(['lot','lotsize','marketlot']),from:ix(['from']),to:ix(['to'])};
  if(a.symbol<0||!L.length)ui.msg='<span class="err">That file needs a header row with a symbol column. The F&amp;O list was not changed.</span>';
  else{const d=x=>{if(!x)return'';const t=parseTime(x);return isNaN(t)?'':isoDay(t);};const n=mergeUniverse(L.map(r=>{const o={};for(const k in a)if(a[k]>=0)o[k]=k==='from'||k==='to'?d(r[a[k]]):r[a[k]];return o;}));ui.msg=`F&amp;O list updated: ${n} stocks.`;}
  render();
}
async function fromAdapter(){
  const A=window.TradeRakshakAdapter,L=cfg.stockMode==='sel'&&cfg.sel.some(s=>uni.some(u=>u.s===s))?uni.filter(u=>cfg.sel.includes(u.s)):uni;let ok=0,fail=[];
  ui.msg='Loading candles from TradeRakshak…';render();
  for(const u of L){u.data={};
    try{let got=0;for(const iv of [1440,60]){const r=await A.getCandles({symbol:u.s,interval:iv,from:'',to:''});const rows=r.map(x=>[parseTime(x[0]),+x[1],+x[2],+x[3],+x[4],+x[5],x[6]?dayOf(parseTime(x[6])):NaN]).filter(x=>!isNaN(x[0])&&x[4]>0);if(rows.length){addSeries(u,rowsToSeries(rows));got++;}}if(!got)throw 0;ok++;}catch(e){fail.push(u.s);}}
  if(ok){demo=[];fitToData();}ui.msg=`Loaded candles for ${ok} stocks.${fail.length?` Historical data unavailable for ${esc(fail.slice(0,10).join(', '))}${fail.length>10?` and ${fail.length-10} more`:''}.`:''}`;render();
}

/* ===== EVENTS ===== */
async function saveCfg(asNew){
  try{
    if(cfgId&&!asNew){await SRV.updateCfg(cfgId,cfg.name||'Untitled',clone(cfg));}
    else{const r=await SRV.createCfg(cfg.name||'Untitled',clone(cfg));cfgId=r.id;if(r.name!==cfg.name){cfg.name=r.name;await SRV.updateCfg(cfgId,cfg.name,clone(cfg));}}
    await SRV.loadConfigs();saveDraft();render();toast(`Saved "${cfg.name}"`);
  }catch(e){toast('Could not save: '+e.message);}
}
function loadCfg(c,id){cfg=merge(defaults(),clone(c));cfgId=id;const r=dataRange();if(r&&(cfg.from>r[1]||cfg.to<r[0]))fitToData();cfg.tfs=cfg.tfs.filter(tfOk);if(!cfg.tfs.length)fitToData();saveDraft();}
const ACT={
  tab:d=>goto(d.k),run,stop:()=>{stopFlag=true;if(running&&running.id){running.m='Stopping';drawBar();SRV.stop(running.id);}},fix:d=>{ui.tab='setup';ui.open.add(d.k);render();$(`[data-sec="${d.k}"]`)?.scrollIntoView({block:'center'});},
  open:d=>{ui.sel=d.id;ui.tpage=0;goto('strategy');},more:()=>{ui.show+=100;render();},tp:d=>{ui.tpage+=+d.d;render();},
  cmpClr:()=>{ui.cmp=[];render();},cmpGo:()=>{Promise.all(ui.cmp.map(i=>res.combos.find(c=>c.id===i)).filter(Boolean).map(c=>SRV.trades(c))).then(()=>goto('compare'));},
  edit:d=>{ui.edit=ui.edit===d.k?null:d.k;render();},
  scrAdd:()=>{cfg.screen.conds.push({on:true,j:'AND',a:'vol',op:'>',b:'avgVol',n:20,m:1.5});ui.edit='s'+(cfg.screen.conds.length-1);ch();},scrDel:d=>{cfg.screen.conds.splice(+d.i,1);ui.edit=null;ch();},
  cAll:d=>{cfg[d.w].forEach(c=>c.on=true);ch();},cNone:d=>{cfg[d.w].forEach(c=>c.on=false);ch();},
  cAdd:d=>{const c={id:nid(),on:true,rules:[d.w==='entry'?R1('K','xb','L',90):R1('K','xa','L',10)]};cfg[d.w].unshift(c);ui.edit=d.w+c.id;ch();},
  cDup:d=>{const c=clone(cfg[d.w][d.i]);c.id=nid();delete c.name;cfg[d.w].splice(+d.i+1,0,c);ui.edit=d.w+c.id;ch();},cDel:d=>{cfg[d.w].splice(+d.i,1);ui.edit=null;ch();},
  rAdd:d=>{const c=cfg[d.w][d.i];delete c.name;c.rules.push(R1('K','gt','L',50));ch();},rDel:d=>{const c=cfg[d.w][d.i];delete c.name;c.rules.splice(+d.j,1);ch();},
  prU:d=>mv(d.k,-1),prD:d=>mv(d.k,1),
  chAdd:()=>{const L=cfg.charges[cfg.product];L.push({...L[L.length-1],from:isoDay(Date.now()+198e5)});ch();},chDel:d=>{cfg.charges[cfg.product].splice(+d.i,1);ch();},
  fit:()=>{fitToData();cfg.lastN=0;ch();},pick:()=>$('#fC').click(),pickU:()=>$('#fU').click(),adapter:fromAdapter,
  tpl:()=>download('candle_template.csv',['symbol,datetime,open,high,low,close,volume,expiry\r\nRELIANCE,2026-12-21 09:15,1500.00,1504.50,1498.20,1502.10,125000,\r\nRELIANCE,2026-12-21 09:20,1502.10,1503.00,1496.80,1497.40,98000,\r\n'],'text/csv'),
  selAll:()=>{const s=new Set(cfg.sel);$$('[data-stk]').forEach(e=>{if(stocksAll().some(u=>u.s===e.dataset.stk&&hasD(u)))s.add(e.dataset.stk);});cfg.sel=[...s];ch();},selNone:()=>{cfg.sel=[];ch();},
  reset:()=>{if(ui.del!=='reset'){ui.del='reset';render();return;}ui.del=null;cfg=defaults();cfgId=null;fitToData();render();toast('Settings reset to default');},
  cfgSave:()=>saveCfg(false),cfgSaveAs:()=>saveCfg(true),
  cfgLoad:d=>{const c=DB.configs.find(x=>x.id===d.id);loadCfg(c.cfg,c.id);goto('setup');},cfgRun:d=>{const c=DB.configs.find(x=>x.id===d.id);loadCfg(c.cfg,c.id);const p=problems().e;if(p.length){goto('setup');}else{render();run();}},
  cfgDup:d=>{const c=clone(DB.configs.find(x=>x.id===d.id));c.cfg.name=c.name+' copy';SRV.createCfg(c.cfg.name,c.cfg).then(()=>SRV.loadConfigs()).then(()=>render());},
  del:d=>{if(ui.del!==d.k){ui.del=d.k;render();return;}const[t,i]=d.k.split(':');ui.del=null;(t==='c'?SRV.deleteCfg(i).then(()=>{if(cfgId===i)cfgId=null;return SRV.loadConfigs();}):SRV.deleteRun(i).then(()=>{ui.runCmp=ui.runCmp.filter(x=>x!==i);return SRV.loadRuns();})).then(()=>{saveDraft();render();}).catch(e=>toast('Could not delete: '+e.message));},
  cfgExp:()=>{if(!DB.configs.length)return toast('Save a configuration first');download('traderakshak_backtest_configurations.json',[JSON.stringify(DB.configs,null,1)],'application/json');},cfgImp:()=>$('#fJ').click(),
  saveRun:()=>{const id=nid(),f=k=>({...k,pf:isFinite(k.pf)?k.pf:'inf',rr:isFinite(k.rr)?k.rr:'inf'});DB.runs.unshift({id,name:res.cfg.name,at:res.at,cfg:res.cfg,demo:res.demo,nStocks:res.nStocks,screen:res.screen,rows:res.combos.map(c=>({id:c.id,tf:c.tf,e:c.e,x:c.x,all:f(c.all),is:f(c.is),oos:f(c.oos),score:c.score,robust:c.robust,few:c.few}))});DB.runs=DB.runs.slice(0,12);persist();while(memOnly&&DB.runs.length>1){DB.runs.pop();persist();}fixRuns();toast(memOnly?'Saved for this visit only: browser storage is full or blocked':'Results saved');},
  runView:d=>{SRV.openRun(d.id).then(r=>{res=r;ui.cmp=[];ui.sel=null;ui.hmTf=null;ui.tfF='all';ui.minF=0;goto('results');}).catch(e=>toast('Could not open: '+e.message));},
  runCfg:d=>{const r=DB.runs.find(x=>x.id===d.id);if(!r)return;loadCfg(r.cfg,null);goto('setup');},
  xAll:()=>download(pre()+'backtest_results.xlsx',makeXlsx([{name:'Results',rows:allRows()},{name:'Configuration',rows:cfgSheet()}]),XT),cAllx:()=>download(pre()+'backtest_results.csv',[csvOut(allRows())],'text/csv'),
  xT:()=>{const c=res.combos.find(x=>x.id===ui.sel);download(pre()+'trades_'+c.id+'.xlsx',makeXlsx([{name:'Trades',rows:[TH,...tradeIdx(c,T.et).map(i=>tradeRow(c,i))]},{name:'Summary',rows:[['Measure','Overall','In-sample','Out-of-sample'],['Strategy',comboName(c),tfName(c.tf),''],...MH.map(h=>[h[0],fin(c.all[h[1]]),fin(c.is[h[1]]),fin(c.oos[h[1]])])]},{name:'Configuration',rows:cfgSheet()}]),XT);},
  xS:()=>{const c=res.combos.find(x=>x.id===ui.sel);download(pre()+'stocks_'+c.id+'.xlsx',makeXlsx([{name:'Stocks',rows:[SH,...stockRows(c)]}]),'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet');},
cS:()=>{const c=res.combos.find(x=>x.id===ui.sel);download(pre()+'stocks_'+c.id+'.csv',[csvOut([SH,...stockRows(c)])],'text/csv');},
cT:()=>{const c=res.combos.find(x=>x.id===ui.sel);download(pre()+'trades_'+c.id+'.csv',[csvOut([TH,...tradeIdx(c,T.et).map(i=>tradeRow(c,i))])],'text/csv');},
  theme:()=>{const r=document.documentElement,d=css('--card')!=='#fff';r.dataset.theme=d?'light':'dark';render();}
};
function mv(k,d){const v=cfg.priority.filter(p=>PRN[p]),i=v.indexOf(k);v.splice(i,1);v.splice(i+d,0,k);cfg.priority=v.concat(['CX','END']);ch();}
function ch(){saveDraft();render();}
function fixRuns(){DB.runs.forEach(r=>r.rows.forEach(c=>['all','is','oos'].forEach(k=>['pf','rr'].forEach(m=>{if(c[k][m]==='inf')c[k][m]=Infinity;}))));}
// JSON has no Infinity, so it is written as text and restored on load
const _persist=persist;persist=function(){DB.runs.forEach(r=>r.rows.forEach(c=>['all','is','oos'].forEach(k=>['pf','rr'].forEach(m=>{if(c[k][m]===Infinity)c[k][m]='inf';}))));_persist();fixRuns();};
fixRuns();
document.addEventListener('click',e=>{const b=e.target.closest('[data-act]');if(b){if(b.disabled)return;ACT[b.dataset.act](b.dataset);return;}const r=e.target.closest('[data-row]');if(r&&!e.target.closest('input'))ACT.open({id:r.dataset.row});});
document.addEventListener('change',e=>{const t=e.target,d=t.dataset;
  const val=()=>t.type==='checkbox'?t.checked:t.type==='number'?(t.value===''?0:+t.value):t.value;
  if(d.p){if(t.type==='number'&&t.value==='')t.value=0;setP(d.p,val());saveDraft();if(d.re)render();else sums();}
  else if(d.r){const[w,i,j,k]=d.r.split('.'),c=cfg[w][i];c.rules[j][k]=k==='lv'?(t.value===''?'':+t.value):t.value;delete c.name;ch();}
  else if(d.tf){const v=+d.tf;cfg.tfs=t.checked?[...cfg.tfs,v].sort((a,b)=>a-b):cfg.tfs.filter(x=>x!==v);saveDraft();sums();}
  else if(d.sm){cfg.stockMode=d.sm;if(d.sm==='sel'&&!chosen().length)cfg.sel=stocksAll().filter(hasD).map(u=>u.s);ch();}
  else if(d.stk){cfg.sel=t.checked?[...cfg.sel,d.stk]:cfg.sel.filter(x=>x!==d.stk);saveDraft();sums();}
  else if(d.lot){const u=stocksAll().find(x=>x.s===d.lot);u.lot=+t.value>0?Math.floor(+t.value):null;}
  else if(d.cmp){if(t.checked&&ui.cmp.length>=4){t.checked=false;}else ui.cmp=t.checked?[...ui.cmp,d.cmp]:ui.cmp.filter(x=>x!==d.cmp);drawBar();}
  else if(d.rc){ui.runCmp=t.checked?[...ui.runCmp,d.rc]:ui.runCmp.filter(x=>x!==d.rc);render();}
  else if(d.ui){const v=t.value;ui[d.ui]=d.ui==='hmTf'||d.ui==='minF'?+v:d.ui==='tfF'?(v==='all'?v:+v):v;ui.show=60;render();}
  else if(t.id==='fC'&&t.files.length)loadCandles([...t.files]);
  else if(t.id==='fU'&&t.files.length)loadUniverse(t.files[0]);
  else if(t.id==='fJ'&&t.files.length)t.files[0].text().then(x=>{let n=0;try{for(const c of JSON.parse(x))if(c.cfg&&c.cfg.ind){SRV.createCfg(String(c.name||'Imported'),merge(defaults(),c.cfg)).then(()=>SRV.loadConfigs()).then(()=>render());n++;}}catch(e){}persist();render();toast(n?`Imported ${n} configuration${n>1?'s':''}`:'That file has no configurations in it');});
});
document.addEventListener('input',e=>{if(e.target.id==='q'){ui.q=e.target.value;const p=e.target.selectionStart;render();const q=$('#q');q.focus();try{q.setSelectionRange(p,p);}catch(_){}}});
document.addEventListener('toggle',e=>{const k=e.target.dataset&&e.target.dataset.sec;if(k)e.target.open?ui.open.add(k):ui.open.delete(k);},true);
document.addEventListener('pointerover',e=>{const t=e.target.closest&&e.target.closest('[data-tip]');if(t)tip(e,t.dataset.tip.split('|'));else if(!e.target.closest?.('svg'))hideTip();});
let rw=innerWidth;addEventListener('resize',()=>{if(innerWidth!==rw){rw=innerWidth;drawCharts();}});
addEventListener('scroll',hideTip,{passive:true});
(async()=>{render(true);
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

