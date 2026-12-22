/* Short Selling Strategy Backtesting - calculation engine.
   Copied WORD FOR WORD from the owner's prototype (docs/design/fno-short-selling-backtest-prototype.html, lines 84-331 and 333-377)
   by tools/fno-short-backtest/make-app.js. Do not edit: the screen and the server job both load this one file. */
/* ===== ENGINE: pure functions, no DOM. Every rule comes from cfg; nothing is hardcoded here. ===== */
const DAYMS=864e5, TF_ALL=[1,3,5,10,15,30,60,1440];
const tfName=t=>t===1440?'Daily':t+' min';
const hm=s=>{const a=String(s).split(':');return (+a[0])*60+(+a[1]||0)};
const dayOf=t=>Math.floor(t/DAYMS)*DAYMS;
const isoDay=t=>new Date(t).toISOString().slice(0,10);
const isoTime=t=>new Date(t).toISOString().slice(11,16);
const parseDay=s=>{const t=Date.parse(s+'T00:00:00Z');return isNaN(t)?null:t};

/* Times are stored as exchange-local (IST) clock time inside a UTC number, so no device timezone can shift a candle. */
function buildBars(series,tf,sessStart,sessEnd){
  const s0=hm(sessStart),s1=hm(sessEnd),src=series,N=src.t.length,daily=src.base===1440;
  let near=null;
  if(src.exp){near=new Map();for(let i=0;i<N;i++){const e=src.exp[i];if(isNaN(e))continue;const d=dayOf(src.t[i]);if(e>=d&&(!near.has(d)||e<near.get(d)))near.set(d,e);}}
  const t=[],o=[],h=[],l=[],c=[],v=[],sess=[],min=[];
  const S={day:[],first:[],last:[],o:[],h:[],l:[],c:[],v:[],exp:[]};
  let cd=-1,cb=-1,s=-1,j=-1;
  for(let i=0;i<N;i++){
    const d=dayOf(src.t[i]),m=(src.t[i]-d)/6e4;
    if(!daily&&(m<s0||m>=s1))continue;
    if(near){const e=src.exp[i];if(near.has(d)&&e!==near.get(d))continue;}
    if(d!==cd){cd=d;cb=-1;s++;S.day.push(d);S.first.push(j+1);S.last.push(j+1);S.o.push(src.o[i]);S.h.push(src.h[i]);S.l.push(src.l[i]);S.c.push(src.c[i]);S.v.push(0);S.exp.push(near&&near.has(d)?near.get(d):0);}
    else{if(src.h[i]>S.h[s])S.h[s]=src.h[i];if(src.l[i]<S.l[s])S.l[s]=src.l[i];S.c[s]=src.c[i];}
    S.v[s]+=src.v[i];
    const b=tf===1440?0:Math.floor((m-s0)/tf);
    if(b!==cb){cb=b;j++;const bm=tf===1440?s0:s0+b*tf;t.push(d+bm*6e4);o.push(src.o[i]);h.push(src.h[i]);l.push(src.l[i]);c.push(src.c[i]);v.push(src.v[i]);sess.push(s);min.push(bm);S.last[s]=j;}
    else{if(src.h[i]>h[j])h[j]=src.h[i];if(src.l[i]<l[j])l[j]=src.l[i];c[j]=src.c[i];v[j]+=src.v[i];}
  }
  const F=a=>Float64Array.from(a);
  return{n:t.length,tf,t:F(t),o:F(o),h:F(h),l:F(l),c:F(c),v:F(v),sess:Int32Array.from(sess),min:Int32Array.from(min),S,sessEndMin:s1};
}

/* RSI uses Wilder smoothing. A flat RSI window (max=min) repeats the last raw value instead of dividing by zero. */
function rsiWilder(c,p){
  const n=c.length,r=new Float64Array(n).fill(NaN);if(n<=p)return r;
  let g=0,l=0;for(let i=1;i<=p;i++){const d=c[i]-c[i-1];if(d>0)g+=d;else l-=d;}
  g/=p;l/=p;const f=()=>l===0?(g===0?50:100):100-100/(1+g/l);r[p]=f();
  for(let i=p+1;i<n;i++){const d=c[i]-c[i-1];g=(g*(p-1)+(d>0?d:0))/p;l=(l*(p-1)+(d<0?-d:0))/p;r[i]=f();}
  return r;
}
function sma(a,p){
  const n=a.length,r=new Float64Array(n).fill(NaN);
  for(let i=p-1;i<n;i++){let s=0;for(let j=i-p+1;j<=i;j++)s+=a[j];r[i]=s/p;}
  return r;
}
function stochRsi(c,ind){
  const r=rsiWilder(c,ind.rsi),n=c.length,raw=new Float64Array(n).fill(NaN);let last=NaN;
  for(let i=ind.rsi+ind.stoch-1;i<n;i++){let hi=-1,lo=101;for(let j=i-ind.stoch+1;j<=i;j++){if(r[j]>hi)hi=r[j];if(r[j]<lo)lo=r[j];}
    if(hi>lo)last=(r[i]-lo)/(hi-lo)*100;raw[i]=last;}
  const k=sma(raw,ind.k),d=sma(k,ind.d);
  return{k,d,first:ind.rsi+ind.stoch-1+ind.k-1+ind.d-1};
}

/* AND binds tighter than OR: A AND B OR C  =  (A AND B) OR C */
function joinRules(vals,rules){let any=false,cur=true;for(let i=0;i<vals.length;i++){if(i&&rules[i].j==='OR'){any=any||cur;cur=true;}cur=cur&&vals[i];}return any||cur;}
const cmp=(a,op,b)=>op==='>'?a>b:op==='>='?a>=b:op==='<'?a<b:a<=b;

function screenSession(B,s,conds,vol,price){ // vol/price passed in so a live candle can use only what was known then
  const S=B.S,get=(id,n)=>{switch(id){
    case'vol':return vol;case'price':return price;
    case'avgVol':{if(s<n)return NaN;let x=0;for(let q=s-n;q<s;q++)x+=S.v[q];return x/n;}
    case'prevVol':return s>0?S.v[s-1]:NaN;case'prevClose':return s>0?S.c[s-1]:NaN;case'prevHigh':return s>0?S.h[s-1]:NaN;
    case'prevLow':return s>0?S.l[s-1]:NaN;case'prevOpen':return s>0?S.o[s-1]:NaN;case'dayOpen':return S.o[s];}return NaN;};
  if(!conds.length)return true;
  return joinRules(conds.map(q=>cmp(get(q.a,q.n),q.op,get(q.b,q.n)*(q.m||1))),conds);
}
function screenAll(B,scr){
  const conds=scr.conds.filter(c=>c.on),ns=B.S.day.length,done=new Uint8Array(ns),q=new Uint8Array(B.n);
  for(let s=0;s<ns;s++)done[s]=screenSession(B,s,conds,B.S.v[s],B.S.c[s])?1:0;
  const carry=+scr.carry||0,prev=scr.timing==='prev';
  for(let s=0;s<ns;s++){
    let base=false;const a=s-1,b=s-(prev?1:0)-carry;
    for(let x=a;x>=b&&x>=0;x--)if(done[x]){base=true;break;}
    let cum=0;
    for(let i=B.S.first[s];i<=B.S.last[s];i++){cum+=B.v[i];q[i]=(base||(!prev&&screenSession(B,s,conds,cum,B.c[i])))?1:0;}
  }
  return{done,q};
}

function condSignals(cond,K,D){
  const n=K.length,out=new Uint8Array(n),R=cond.rules;if(!R.length)return out;const val=(id,i,lv)=>id==='K'?K[i]:id==='D'?D[i]:lv;
  for(let i=1;i<n;i++){
    if(isNaN(D[i-1]))continue;
    const vals=[];for(const r of R){const a=val(r.a,i),b=val(r.b,i,r.lv);
      if(r.op==='gt')vals.push(a>b);else if(r.op==='lt')vals.push(a<b);
      else{const a0=val(r.a,i-1),b0=val(r.b,i-1,r.lv);vals.push(r.op==='xb'?a0>=b0&&a<b:a0<=b0&&a>b);}}
    if(joinRules(vals,R))out[i]=1;
  }
  return out;
}
const condSig=c=>c.rules.map((r,i)=>(i?r.j:'')+r.a+r.op+(r.b==='L'?r.lv:r.b)).join('|');
function condIssue(c){
  if(!c.rules.length)return'needs at least one rule';
  for(const r of c.rules){if(r.a===r.b)return'compares a line with itself';
    if(r.b==='L'&&(isNaN(r.lv)||r.lv===''||r.lv<0||r.lv>100))return'level must be between 0 and 100';
    if(r.b==='L'&&((r.op==='xb'||r.op==='lt')&&r.lv<=0||(r.op==='xa'||r.op==='gt')&&r.lv>=100))return'can never trigger at that level';}
  return'';
}
const levelOf=(c,op)=>c.rules.length===1&&c.rules[0].a==='K'&&c.rules[0].op===op&&c.rules[0].b==='L'?+c.rules[0].lv:null;
function buildCombos(cfg){
  const uniq=l=>{const s=new Set();return l.filter(c=>{if(!c.on||condIssue(c))return false;const k=condSig(c);if(s.has(k))return false;s.add(k);return true;});};
  const en=uniq(cfg.entry),ex=uniq(cfg.exit),pairs=[],R=cfg.risk;let skipped=0;const exN=ex.length;
  if(!ex.length&&(R.sl>0||R.tp>0||R.maxBars>0||R.maxSess>0||R.eod))ex.push({id:'risk',on:true,name:'Risk exits only',rules:[]});
  en.forEach((e,ei)=>ex.forEach((x,xi)=>{
    const a=levelOf(e,'xb'),b=levelOf(x,'xa');
    if(condSig(e)===condSig(x)||(cfg.skipCross&&a!==null&&b!==null&&b>=a)){skipped++;return;}
    pairs.push([ei,xi]);}));
  const dupes=cfg.entry.filter(c=>c.on).length-en.length+cfg.exit.filter(c=>c.on).length-exN;
  return{en,ex,pairs,skipped,dupes};
}

/* Charges: the sell leg uses rates in force on the entry date, the buy leg those on the exit date. */
function rateOn(rows,day){let r=rows[0];for(const x of rows)if(x.d<=day)r=x;return r;}
function chargesFor(rows,cg,qty,sellPx,buyPx,sellDay,buyDay){
  const S=qty*sellPx,B=qty*buyPx,a=rateOn(rows,sellDay),b=rateOn(rows,buyDay);
  const brk=x=>cg.brkPct>0?Math.min(+cg.brkFlat||Infinity,x*cg.brkPct/100):+cg.brkFlat;
  const bs=brk(S),bb=brk(B),es=S*a.exch/100,eb=B*b.exch/100,ss=S*a.sebi/100,sb=B*b.sebi/100;
  return bs+bb+es+eb+ss+sb+S*a.stt/100+B*b.stamp/100+(bs+es+ss)*a.gst/100+(bb+eb+sb)*b.gst/100+2*(+cg.other||0);
}

const REASONS={SL:'Stop loss',TP:'Target profit',ST:'Stoch RSI exit',MH:'Max holding',EOD:'End-of-day square-off',CX:'Contract expiry',END:'End of test data'};
/* Walk one short from its fill to its exit. Returns [bar, raw price, reason, time]. */
function findExit(B,f,entPx,xs,cfg,endIdx,eod){
  const R=cfg.risk,S=B.S,openMode=cfg.exec==='open',sl=R.sl>0?entPx*(1+R.sl/100):Infinity,tp=R.tp>0?entPx*(1-R.tp/100):-1;
  const sq=B.tf===1440?1e9:hm(R.sq),pr=cfg.priority,barEnd=i=>B.tf===1440?B.t[i]+(B.sessEndMin*6e4-(B.t[i]-dayOf(B.t[i]))):B.t[i]+B.tf*6e4;
  let pend=null;const top=a=>a.sort((x,y)=>pr.indexOf(x)-pr.indexOf(y))[0];
  for(let i=openMode?f:f+1;i<=endIdx;i++){
    if(pend&&openMode)return[i,B.o[i],pend,B.t[i]];
    if(i>f){
      if(B.o[i]>=sl)return[i,B.o[i],'SL',B.t[i]];           // gap through the stop: filled at the worse open
      if(eod&&B.min[i]>=sq)return[i,B.o[i],'EOD',B.t[i]];
    }
    const hs=B.h[i]>=sl,ht=B.l[i]<=tp;
    if(hs&&(!ht||cfg.tie==='worst'||pr.indexOf('SL')<pr.indexOf('TP')))return[i,sl,'SL',barEnd(i)];
    if(ht)return[i,tp,'TP',barEnd(i)];                       // no credit for a better gap fill
    const now=[],s=B.sess[i],last=i===S.last[s];
    if(pend)now.push(pend);
    if(last&&eod)now.push('EOD');
    if(last&&R.maxSess>0&&s-B.sess[f]+1>=R.maxSess)now.push('MH');
    if(last&&S.exp[s]&&S.exp[s+1]!==undefined&&S.exp[s+1]!==S.exp[s])now.push('CX');
    if(i===endIdx)now.push('END');
    const nx=[];if(xs[i])nx.push('ST');if(R.maxBars>0&&i-f+1>=R.maxBars)nx.push('MH');
    if(now.length)return[i,B.c[i],top(now.concat(nx)),barEnd(i)];
    if(nx.length)pend=top(nx);
  }
  return[endIdx,B.c[endIdx],'END',barEnd(endIdx)];
}

/* trade record layout */
const T={si:0,sig:1,f:2,x:3,ep:4,xp:5,q:6,gross:7,chg:8,why:9,et:10,xt:11,bars:12,W:13};
const WHY=['SL','TP','ST','MH','EOD','CX','END'];

function simulate(P,ei,xi,cfg,rows){
  const C=cfg.cap,ev=P.events[ei],out=[],open=[],daily=new Map(),slip=cfg.slip/100;
  let eq=+C.initial,used=0;const skip={busy:0,slots:0,daily:0,size:0,margin:0};
  const fut=cfg.product==='fut',mg=C.margin/100;
  for(const [tm,si,i] of ev){
    for(let j=open.length-1;j>=0;j--)if(open[j].xt<=tm){eq+=open[j].pnl;used-=open[j].m;open.splice(j,1);}
    if(!C.multi&&open.some(p=>p.si===si)){skip.busy++;continue;}
    if(C.maxOpen>0&&open.length>=C.maxOpen){skip.slots++;continue;}
    const day=dayOf(tm);if(C.maxDaily>0&&(daily.get(day)||0)>=C.maxDaily){skip.daily++;continue;}
    const st=P.st[si],B=st.B,f=i+1,ref=B.c[i],lot=fut?Math.max(1,st.lot||1):1;
    let q=C.method==='qty'?+C.qty:C.method==='lots'?C.lots*lot:(C.method==='pct'?eq*C.pct/100:+C.amount)/mg/ref;
    q=Math.floor(q/lot+1e-9)*lot;
    if(!(q>0)){skip.size++;continue;}
    const m=q*ref*mg;if(used+m>eq){skip.margin++;continue;}
    const ep=(cfg.exec==='open'?B.o[f]:B.c[f])*(1-slip);
    const r=findExit(B,f,ep,st.xs[xi],cfg,st.end,P.eod),xp=r[1]*(1+slip);
    const et=cfg.exec==='open'?B.t[f]:B.t[f]+(B.tf===1440?6*36e5:B.tf*6e4);
    const gross=(ep-xp)*q,chg=chargesFor(rows,cfg.charges,q,ep,xp,dayOf(et),dayOf(r[3]));
    out.push(si,i,f,r[0],ep,xp,q,gross,chg,WHY.indexOf(r[2]),et,r[3],r[0]-f+(r[3]===B.t[r[0]]?0:1));
    open.push({si,xt:r[3],pnl:gross-chg,m});used+=m;daily.set(day,(daily.get(day)||0)+1);
  }
  return{tr:Float64Array.from(out),skip};
}

function metrics(tr,initial,from,to){
  const ix=[];for(let i=0;i<tr.length;i+=T.W)if(tr[i+T.et]>=from&&tr[i+T.et]<to)ix.push(i);
  ix.sort((a,b)=>tr[a+T.xt]-tr[b+T.xt]);
  let gp=0,gl=0,w=0,chg=0,eq=initial,pk=initial,dd=0,ddp=0,cw=0,cl=0,mw=0,ml=0,bars=0,ms=0;
  for(const i of ix){const n=tr[i+T.gross]-tr[i+T.chg];chg+=tr[i+T.chg];bars+=tr[i+T.bars];ms+=tr[i+T.xt]-tr[i+T.et];
    if(n>0){gp+=n;w++;cw++;cl=0;if(cw>mw)mw=cw;}else{gl+=n;cl++;cw=0;if(cl>ml)ml=cl;}
    eq+=n;if(eq>pk)pk=eq;if(pk-eq>dd)dd=pk-eq;if((pk-eq)/pk>ddp)ddp=(pk-eq)/pk;}
  const n=ix.length,l=n-w,aw=w?gp/w:0,al=l?-gl/l:0;
  return{n,w,l,win:n?w/n*100:0,gp,gl,net:gp+gl,aw,al,pf:gl<0?gp/-gl:gp>0?Infinity:0,rr:al?aw/al:aw?Infinity:0,dd,ddp:ddp*100,bars:n?bars/n:0,ms:n?ms/n:0,mw,ml,chg,exp:n?(gp+gl)/n:0};
}

function pickSeries(store,tf){let best=null;for(const b in store){const s=store[b];if(tf%s.base===0&&(s.base!==1440||tf===1440)&&(!best||s.base>best.base))best=s;}return best;}
const eligible=(u,cfg)=>[cfg.useElig&&u.from?parseDay(u.from):-Infinity,cfg.useElig&&u.to?parseDay(u.to):Infinity];

async function runBacktest(cfg,stocks,hooks){
  const nap=()=>new Promise(r=>setTimeout(r));let last=Date.now();
  const tick=async(p,m)=>{if(Date.now()-last>30){hooks.progress(p,m);await nap();last=Date.now();}return!hooks.stopped();};
  const C=buildCombos(cfg),rows=cfg.charges[cfg.product].map(r=>({...r,d:parseDay(r.from)||0})).sort((a,b)=>a.d-b.d);
  let from=parseDay(cfg.from)??-Infinity,to=(parseDay(cfg.to)??Infinity);
  const res={combos:[],tfs:{},noData:[],screen:{},en:C.en,ex:C.ex,stopped:false,at:Date.now()};
  const total=cfg.tfs.length*(stocks.length*2+C.pairs.length);let done=0;
  for(const tf of cfg.tfs){
    const P={tf,st:[],events:C.en.map(()=>[]),eod:cfg.product==='eq'||(cfg.risk.eod&&tf!==1440)},days=new Set();
    for(const u of stocks){
      const ser=pickSeries(u.data||{},tf);done+=2;
      if(!ser){res.noData.push({s:u.s,tf});continue;}
      const B=buildBars(ser,tf,cfg.sess.start,cfg.sess.end);
      if(B.n<3){res.noData.push({s:u.s,tf});continue;}
      P.st.push({u,s:u.s,lot:u.lot,B});B.S.day.forEach(d=>{if(d>=from&&d<=to)days.add(d)});
      if(!await tick(done/total,'Preparing '+u.s+' · '+tfName(tf)))break;
    }
    let ds=[...days].sort((a,b)=>a-b);if(cfg.lastN>0)ds=ds.slice(-cfg.lastN);
    const lo=ds.length?ds[0]:0,hi=ds.length?ds[ds.length-1]:0;
    P.split=ds.length?(ds[Math.min(ds.length-1,Math.floor(ds.length*cfg.isPct/100))]):0;P.lo=lo;P.hi=hi;P.nDays=ds.length;
    const cut=hm(cfg.risk.cut),sq=hm(cfg.risk.sq);
    for(let si=0;si<P.st.length&&!hooks.stopped();si++){
      const st=P.st[si],B=st.B,S=B.S,I=stochRsi(B.c,cfg.ind),scr=screenAll(B,cfg.screen),[e0,e1]=eligible(st.u,cfg);
      st.K=I.k;st.D=I.d;
      let end=-1;const inR=S.day.map((d,s)=>{const ok=d>=lo&&d<=hi&&d>=e0&&d<=e1;if(ok)end=S.last[s];return ok;});st.end=end;
      const warm=I.first+(+cfg.ind.extra||0);
      st.xs=C.ex.map(c=>condSignals(c,I.k,I.d));
      const rs=res.screen[st.s]||(res.screen[st.s]={s:st.s,sess:0,q:0,last:0,warm:0});
      let q=0,n=0,la=0;S.day.forEach((d,s)=>{if(inR[s]){n++;if(scr.done[s]){q++;la=d;}}});rs.sess=n;rs.q=q;rs.last=la;
      if(B.n<=warm)rs.warm=1;
      const ok=i=>{const f=i+1;if(i<warm||!scr.q[i]||!inR[B.sess[i]]||f>end||!inR[B.sess[f]])return false;
        if(S.exp[B.sess[f]]!==S.exp[B.sess[i]])return false;
        if(tf!==1440){if(P.eod&&(B.sess[f]!==B.sess[i]||B.min[f]>=sq))return false;if(B.min[f]>cut)return false;}
        if(P.eod&&cfg.exec==='close'&&f===S.last[B.sess[f]])return false;return true;};
      C.en.forEach((c,ei)=>{const sg=condSignals(c,I.k,I.d);for(let i=1;i<B.n-1;i++)if(sg[i]&&ok(i))P.events[ei].push([B.t[i+1],si,i]);});
      await tick(done/total,'Scanning '+st.s+' · '+tfName(tf));
    }
    P.events.forEach(e=>e.sort((a,b)=>a[0]-b[0]||a[1]-b[1]));
    res.tfs[tf]=P;
    for(const [ei,xi] of C.pairs){
      if(hooks.stopped())break;
      const r=simulate(P,ei,xi,cfg,rows),I0=+cfg.cap.initial;
      res.combos.push({id:tf+'_'+ei+'_'+xi,tf,ei,xi,e:C.en[ei],x:C.ex[xi],tr:r.tr,skip:r.skip,sigs:P.events[ei].length,
        all:metrics(r.tr,I0,-Infinity,Infinity),is:metrics(r.tr,I0,-Infinity,P.split),oos:metrics(r.tr,I0,P.split,Infinity)});
      done++;await tick(done/total,'Testing '+tfName(tf));
    }
    if(hooks.stopped()){res.stopped=true;break;}
  }
  scoreCombos(res.combos,cfg.minTrades);return res;
}
/* Balanced score ranks combinations on IN-SAMPLE results only, so out-of-sample stays an honest check. */
function scoreCombos(L,minT){
  const el=L.filter(c=>c.all.n>=minT&&c.is.n>0&&c.oos.n>0),n=el.length;L.forEach(c=>{c.score=null;c.robust=false;c.few=c.all.n<minT;});
  if(!n)return;const add=(f,w)=>{const v=el.map(f).sort((a,b)=>a-b);el.forEach(c=>{const x=f(c);let lo=0;while(v[lo]<x)lo++;c.score+=(n>1?lo/(n-1):1)*w;});};
  el.forEach(c=>c.score=0);add(c=>Math.min(c.is.pf,99),35);add(c=>c.is.net,30);add(c=>-c.is.ddp,20);add(c=>c.is.win,15);
  el.forEach(c=>c.robust=c.is.pf>1&&c.oos.pf>1);
}

function splitCsv(line,sep){if(line.indexOf('"')<0)return line.split(sep);const o=[];let c='',q=false;for(const ch of line){if(ch==='"')q=!q;else if(ch===sep&&!q){o.push(c);c='';}else c+=ch;}o.push(c);return o;}
const MON={JAN:0,FEB:1,MAR:2,APR:3,MAY:4,JUN:5,JUL:6,AUG:7,SEP:8,OCT:9,NOV:10,DEC:11};
function parseTime(d,tm){
  d=String(d).trim();if(tm)d+=' '+String(tm).trim();
  if(/^\d{10}(\d{3})?$/.test(d))return(+d)*(d.length===10?1000:1)+198e5;
  let m=d.match(/^(\d{4})[-\/]?(\d{2})[-\/]?(\d{2})/),y,mo,da,rest;
  if(m){y=+m[1];mo=m[2]-1;da=+m[3];rest=d.slice(m[0].length);}
  else if(m=d.match(/^(\d{1,2})[-\/. ]([A-Za-z]{3})[A-Za-z]*[-\/. ](\d{2,4})/)){da=+m[1];mo=MON[m[2].toUpperCase()];y=+m[3];rest=d.slice(m[0].length);}
  else if(m=d.match(/^(\d{1,2})[-\/.](\d{1,2})[-\/.](\d{4})/)){da=+m[1];mo=m[2]-1;y=+m[3];rest=d.slice(m[0].length);} // Indian day-first
  else return NaN;
  if(y<100)y+=2000;if(mo===undefined||mo>11||da>31)return NaN;
  let h=0,mi=0;const q=rest.match(/(\d{1,2}):(\d{2})(?::\d{2})?(?:\.\d+)?\s*([AaPp][Mm])?/);
  if(q){h=+q[1];mi=+q[2];if(q[3]){h=h%12+(/p/i.test(q[3])?12:0);}}
  let t=Date.UTC(y,mo,da,h,mi);if(/(Z|[+]00:?00)$/.test(rest))t+=198e5;return t;
}
const HDR={sym:['symbol','tradingsymbol','ticker','tckrsymb','stock','scrip'],dt:['datetime','timestamp','date','tradedate','traddt','date1'],tm:['time'],o:['open','openprice','opnpric','o'],h:['high','highprice','hghpric','h'],l:['low','lowprice','lwpric','l'],c:['close','closeprice','clspric','c'],v:['volume','vol','ttltrdqnty','tottrdqty','ttltradgvol','totaltradedquantity','contracts','noofcontracts','v'],ex:['expiry','expirydate','expirydt','xprydt'],ot:['optiontype','optntp','optiontyp'],se:['series','sctysrs']};
const normSym=s=>String(s).trim().toUpperCase().replace(/^(NSE|NFO):/,'').replace(/(\.NS|-EQ|-I|\d{2}[A-Z]{3}FUT)$/,'');
function parseCandles(text,fallback,known){
  const L=text.replace(/^\ufeff/,'').split(/\r?\n/).filter(x=>x.trim());const rep={rows:0,bad:0,unknown:new Set(),err:''};
  if(L.length<2){rep.err='the file has no data rows';return{out:{},rep};}
  const sep=[',','\t',';'].sort((a,b)=>L[0].split(b).length-L[0].split(a).length)[0];
  let hd=splitCsv(L[0],sep).map(x=>x.trim().toLowerCase().replace(/[^a-z0-9]/g,'')),ix={},start=1;
  for(const k in HDR)for(const a of HDR[k]){const i=hd.indexOf(a);if(i>=0){ix[k]=i;break;}}
  if(ix.o===undefined&&!isNaN(parseTime(splitCsv(L[0],sep)[0]))){ix={dt:0,o:1,h:2,l:3,c:4,v:5};start=0;}
  const miss=['dt','o','h','l','c','v'].filter(k=>ix[k]===undefined);
  if(miss.length){rep.err='missing column: '+miss.map(k=>({dt:'date',o:'open',h:'high',l:'low',c:'close',v:'volume'})[k]).join(', ');return{out:{},rep};}
  if(ix.sym===undefined&&!fallback){rep.err='there is no symbol column and the file name does not contain an F&O symbol';return{out:{},rep};}
  const G={},num=x=>+String(x).replace(/[, ₹]/g,'');
  for(let i=start;i<L.length;i++){const p=splitCsv(L[i],sep);
    if(ix.ot!==undefined&&/^(CE|PE)$/i.test((p[ix.ot]||'').trim()))continue;
    if(ix.se!==undefined){const s=(p[ix.se]||'').trim().toUpperCase();if(s&&!/^(EQ|FUTSTK|STF)$/.test(s))continue;}
    const s=ix.sym!==undefined?normSym(p[ix.sym]):fallback;if(!known(s)){rep.unknown.add(s);continue;}
    const t=parseTime(p[ix.dt],ix.tm!==undefined?p[ix.tm]:''),o=num(p[ix.o]),h=num(p[ix.h]),l=num(p[ix.l]),c=num(p[ix.c]),v=num(p[ix.v]);
    if(isNaN(t)||!(o>0&&h>0&&l>0&&c>0)||!(v>=0)||h<Math.max(o,c,l)-1e-6||l>Math.min(o,c)+1e-6){rep.bad++;continue;}
    const e=ix.ex!==undefined?parseTime(p[ix.ex]):NaN;(G[s]||(G[s]=[])).push([t,o,h,l,c,v,isNaN(e)?NaN:dayOf(e)]);rep.rows++;}
  const out={};for(const s in G)out[s]=rowsToSeries(G[s]);return{out,rep};
}
function rowsToSeries(r){
  r.sort((a,b)=>a[0]-b[0]||(a[6]||0)-(b[6]||0));
  const u=[];for(const x of r){const p=u[u.length-1];if(p&&p[0]===x[0]&&(p[6]===x[6]||(isNaN(p[6])&&isNaN(x[6]))))u[u.length-1]=x;else u.push(x);}
  const cnt={};let any=0;for(let i=1;i<u.length;i++){const d=(u[i][0]-u[i-1][0])/6e4;if(d>0&&dayOf(u[i][0])===dayOf(u[i-1][0])){cnt[d]=(cnt[d]||0)+1;any=1;}}
  let base=1440;if(any){base=+Object.keys(cnt).sort((a,b)=>cnt[b]-cnt[a])[0];}
  const F=k=>Float64Array.from(u,x=>x[k]);
  return{base,t:F(0),o:F(1),h:F(2),l:F(3),c:F(4),v:F(5),exp:u.some(x=>!isNaN(x[6]))?F(6):null,rows:u};
}
/* Server use (Node): export the same functions. Not part of the prototype's logic. */
if(typeof module!=='undefined')module.exports={runBacktest,buildCombos,condSignals,stochRsi,rsiWilder,sma,screenAll,buildBars,metrics,simulate,findExit,chargesFor,rowsToSeries,parseTime,dayOf,isoDay,isoTime,tfName,T,WHY,REASONS,DAYMS};
