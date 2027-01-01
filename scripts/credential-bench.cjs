const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const { performance } = require('node:perf_hooks');
const api = {};
new Function('exports', ts.transpileModule(fs.readFileSync(path.join(__dirname,'../src/credential-index.ts'),'utf8'), {
  compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022},
}).outputText)(api);
function previous(items,query,origin) {
  const words=query.normalize('NFKC').toLowerCase().trim().split(/\s+/).filter(Boolean);
  return items.map((item,index)=>({item,index})).filter(({item})=>{
    const text=`${item.label} ${item.host} ${item.username} ${item.url} ${item.note}`.normalize('NFKC').toLowerCase();
    return words.every(word=>text.includes(word));
  }).map(row=>({...row,matchesOrigin:!!origin&&new URL(row.item.url).origin===origin}))
    .sort((a,b)=>Number(b.matchesOrigin)-Number(a.matchesOrigin)||b.item.updated-a.item.updated||a.index-b.index).map(row=>row.item);
}
function sample(fn) {
  for(let i=0;i<8;i++)fn();const times=[];
  for(let i=0;i<60;i++){const start=performance.now();fn();times.push(performance.now()-start);}
  times.sort((a,b)=>a-b);return {p50Ms:+times[29].toFixed(3),p95Ms:+times[56].toFixed(3)};
}
const results=[];
for(const size of [1000,5000,10000]){
  const rows=Array.from({length:size},(_,i)=>({id:'fixture-'+i,label:'Site '+i,url:`https://site${i%100}.example/login`,
    host:`site${i%100}.example`,username:'user'+i,note:'Synthetic note',updated:size-i}));
  for(const query of ['', 'site1']){
    const origin='https://site1.example';
    require('node:assert/strict').deepEqual(api.filterCredentials(rows,query,origin),previous(rows,query,origin));
    results.push({size,query,baseline:sample(()=>previous(rows,query,origin)),indexed:sample(()=>api.filterCredentials(rows,query,origin))});
  }
}
console.log(JSON.stringify({at:new Date().toISOString(),runtime:process.version,warmup:8,samples:60,syntheticOnly:true,results},null,2));
