/* Short Selling Strategy Backtesting - Strategy tab, "Stocks" table: one row per stock that qualified on the
   volume screen, with the selected strategy's trades in it (Total qualify, Trades, Win count, Loss count,
   Win rate, Net P&L). Last price and Change % are the latest stored daily close and its change from the
   close before it, from TradeRakshak's stored candles; they are not a live quote. Loaded after app.js. */
'use strict';
const SH=['Stock symbol','Stock name','Last price','Last price date','Change %','Total qualify','Trades','Win count','Loss count','Win rate %','Net P&L'];
function lastPx(sym){
  const u=uni.find(x=>x.s===sym),S=u&&u.data&&u.data[1440];
  if(!S||S.c.length<2)return null;
  const n=S.c.length-1;
  return{px:S.c[n],ch:(S.c[n]/S.c[n-1]-1)*100,d:isoDay(S.t[n]),name:u.n};
}
function stockRows(c){
  const scr=res.screen||{},agg={};
  for(const k in scr){const r=scr[k];if(r.q>0&&!agg[r.s])agg[r.s]={q:0,n:0,w:0,l:0,net:0};if(r.q>0)agg[r.s].q+=r.q;}
  for(const r of c.rows||[]){const a=agg[r[0]]||(agg[r[0]]={q:0,n:0,w:0,l:0,net:0});a.n++;if(r[20]==='Win')a.w++;else a.l++;a.net+=+r[19]||0;}
  return Object.entries(agg).sort((x,y)=>y[1].n-x[1].n||y[1].q-x[1].q||x[0].localeCompare(y[0])).map(([s,a])=>{
    const p=lastPx(s);
    return[s,p?p.name:s,p?+p.px.toFixed(2):'',p?p.d:'',p?+p.ch.toFixed(2):'',a.q,a.n,a.w,a.l,a.n?+(a.w/a.n*100).toFixed(1):'',+a.net.toFixed(2)];
  });
}
function stockSummary(c){
  if(!c.rows)return'<p class="mut">Loading the stock summary…</p>';
  const R=stockRows(c);if(!R.length)return'';
  const td=(v,cls)=>`<td${cls?` class="${cls}"`:''}>${v}</td>`;
  const px=r=>r[2]===''?'Historical data unavailable':r[2].toLocaleString('en-IN',{minimumFractionDigits:2,maximumFractionDigits:2})+` <span class="mut">${r[3].slice(8)}-${r[3].slice(5,7)}</span>`;
  const ch=r=>r[4]===''?'–':(r[4]>0?'+':'')+r[4].toFixed(2)+'%';
  return `<h2>Stocks</h2><p class="mut">Every stock that qualified on the volume screen in the tested dates, and this strategy's trades in it. Total qualify = sessions the stock met the screen. Last price and change are the latest stored daily close (its day and month shown) and the change from the close before; not a live quote.</p>
  <div class="row">${btn('Export to Excel','xS','p')}${btn('Export CSV','cS')}</div>
  <div class="tw" style="max-height:420px"><table><thead><tr><th>Symbol</th><th class="tl">Stock name</th><th>Last price (₹)</th><th>Change %</th><th>Total qualify</th><th>Trades</th><th>Win count</th><th>Loss count</th><th>Win rate</th><th>Net P&amp;L</th></tr></thead><tbody>${
    R.map(r=>`<tr>${td(esc(r[0]))}${td(esc(r[1]),"tl")}${td(px(r))}${td(ch(r),r[4]>0?'pos':r[4]<0?'negv':'')}${td(r[5])}${td(r[6])}${td(r[7])}${td(r[8])}${td(r[9]===''?'–':r[9].toFixed(1)+'%')}${td(pnl(r[10]))}</tr>`).join('')
  }</tbody></table></div>`;
}
