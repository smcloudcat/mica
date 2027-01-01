const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const ts = require('typescript');
const { parseBuildInfo, diagnosticText } = require('../shared/build-info.cjs');
const { createIdentity, sourceDigest } = require('../scripts/build-identity.cjs');
function load(name) {
  const file = path.join(__dirname, '../src', name + '.ts');
  const js = ts.transpileModule(fs.readFileSync(file, 'utf8'), {compilerOptions: {
    module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022,
  }}).outputText;
  const exports = {};
  new Function('exports', 'require', js)(exports, next => next.startsWith('./') ? load(next.slice(2)) : require(next));
  return exports;
}
const { actionError, successfulAction } = load('action-errors');
const { processDownloadBatches, downloadEligible, downloadBatchLimit } = load('download-batch');
const identity = {schemaVersion:1, version:'0.8.4', builtAt:'2026-12-30T09:10:11.123Z', sourceSha256:'a'.repeat(64),
  channel:'local', id:'20261230T091011Z-aaaaaaaaaaaa-bbbbbbbbbbbb'};

test('build identity validates exact version, time, digest and channel without accepting extra fields', () => {
  assert.deepEqual(parseBuildInfo({...identity, secret:'not-diagnostic'}, '0.8.4'), identity);
  assert.equal(parseBuildInfo({...identity, channel:'stable'}, '0.8.4-dev').channel, 'dev');
  for (const invalid of [null, {}, {...identity,schemaVersion:'1'}, {...identity,version:'0.8.3'},
    {...identity,channel:'beta'}, {...identity,sourceSha256:'f'.repeat(64)}, {...identity,id:'malformed'},
    {...identity,builtAt:'2026-02-31T09:10:11.123Z'}, {...identity,builtAt:'2026-12-30T09:10:12.123Z'}])
    assert.equal(parseBuildInfo(invalid,'0.8.4'), null);
  assert.equal(parseBuildInfo(identity, null), null);
});
test('diagnostics only copy software identity, never snapshot URLs, paths, credentials or subscriptions', () => {
  const text = diagnosticText({platform:'windows',version:'0.8.4',build:identity,
    runtime:{applicationId:'cn.czzu.mica',engine:'Chromium',engineVersion:'145.0.1',electron:'45.8.2',
      password:'SECRET',url:'https://secret.example.org',path:'C:\\secret',profiles:['SECRET']},password:'SECRET'});
  assert.match(text, /buildId: 20261230/); assert.match(text, /channel: local/);
  assert.doesNotMatch(text, /SECRET|secret|https:|C:\\/);
  assert.match(diagnosticText({platform:'android',version:'0.8.4-dev',build:null}), /channel: dev/);
  assert.match(diagnosticText({platform:'windows',version:'0.8.4',build:null,runtime:{engineVersion:'SECRET\nvalue'}}), /engineVersion: unknown/);
});
test('same-version builds have unique IDs; source fingerprints include dirty inputs but exclude private data', () => {
  const options = {now:new Date(identity.builtAt)};
  const a = createIdentity({...options,nonce:'a'.repeat(12)}), b = createIdentity({...options,nonce:'b'.repeat(12)});
  assert.notEqual(a.id,b.id); assert.equal(a.sourceSha256,b.sourceSha256); assert.equal(a.channel,'local');
  assert.throws(() => createIdentity({...options,channel:'invalid'}));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(),'mica-source-unit-'));
  try {
    fs.mkdirSync(path.join(dir,'src')); fs.writeFileSync(path.join(dir,'src','a.ts'),'const a=1;');
    const before = sourceDigest(dir,['src']);
    fs.writeFileSync(path.join(dir,'passwords.enc'),'private fixture');
    assert.equal(sourceDigest(dir,['src']),before);
    fs.writeFileSync(path.join(dir,'src','a.ts'),'const a=2;');
    assert.notEqual(sourceDigest(dir,['src']),before);
  } finally { fs.rmSync(dir,{recursive:true,force:true}); }
});
test('action errors classify failures and discard raw IPC text, URLs, response bodies and paths', () => {
  const examples = [
    ['解密失败 SECRET','DECRYPT_FAILED'], ['密码本已锁定 SECRET','VAULT_LOCKED'], ['代理保护期间不可直连 SECRET','NETWORK_BLOCKED'],
    ['文件超过上限 SECRET','CAPACITY_EXCEEDED'], ['标签页已切换 SECRET','STALE_DOCUMENT'], ['操作超时 SECRET','TIMEOUT'],
    ['磁盘空间不足 SECRET','DISK_FULL'], ['本地资料保存失败 SECRET','SAVE_FAILED'], ['写入失败且回滚失败 SECRET','ROLLBACK_FAILED'],
    ['HTTP 429 SECRET','NETWORK_FAILED'], ['Android bridge unavailable SECRET','BRIDGE_UNAVAILABLE'], ['格式无效 SECRET','INVALID_INPUT'],
    ['Error invoking remote method mica:invoke: SECRET https://secret.example.org C:\\private','OPERATION_FAILED'],
  ];
  for (const [message,code] of examples) {
    const error = actionError(new Error(message),'importProfile');
    assert.equal(error.code,code); assert.equal(error.action,'importProfile');
    assert.doesNotMatch(JSON.stringify(error) + error.message, /SECRET|secret\.example|C:\\private|Error invoking/);
  }
  assert.equal(actionError({code:'ENOSPC',message:'SECRET'}).code,'DISK_FULL');
});
test('unrelated successes, older retries and another document cannot dismiss an active error', () => {
  const failed = {action:'applyBackup',context:'page-one',sequence:3,error:actionError('解密失败')};
  for (const attempt of [{action:'snapshot',context:'page-one',sequence:4}, {action:'applyBackup',context:'page-two',sequence:4},
    {action:'applyBackup',context:'page-one',sequence:2}]) assert.equal(successfulAction(failed,attempt),failed);
  assert.equal(successfulAction(failed,{action:'applyBackup',context:'page-one',sequence:4}),null);
});
for (const count of [0,1,100,101,200]) test(`download batch ${count} records is bounded and accurately aggregated`, async () => {
  const calls = [], ids = Array.from({length:count},(_,i)=>String(i));
  const result = await processDownloadBatches(ids,100,async rows => {
    calls.push(rows); return {changed:rows.length ? rows.length-1 : 0,skipped:rows.length ? 1 : 0};
  },()=>true,()=>{});
  assert.equal(calls.length,Math.ceil(count/100)); assert.ok(calls.every(rows=>rows.length<=100));
  assert.equal(result.processed,count); assert.equal(result.changed+result.skipped,count); assert.deepEqual(result.remaining,[]);
});
test('download limits fail closed and mixed eligibility leaves incompatible tasks untouched', () => {
  assert.equal(downloadBatchLimit(undefined),100);
  for (const maxBatch of [0,-1,NaN,1.5,1000]) assert.equal(downloadBatchLimit({maxBatch}),100);
  assert.equal(downloadBatchLimit({maxBatch:25}),25);
  const statuses = ['queued','downloading','paused','failed','completed'];
  for (const [command,expected] of [['pause',['queued','downloading']],['resume',['paused']],['retry',['failed']],['removeCompleted',['completed']]])
    assert.deepEqual(statuses.filter(status=>downloadEligible({status},command)),expected);
});
test('download failure stops subsequent batches, preserves uncertain IDs and supports explicit retry', async () => {
  const ids = Array.from({length:200},(_,i)=>String(i)); let calls=0;
  const first = await processDownloadBatches(ids,100,async rows => {
    if (++calls===2) throw new Error('代理保护已阻止直连');
    return {changed:99,skipped:1};
  },()=>true,()=>{});
  assert.equal(first.processed,100); assert.equal(first.unconfirmed,100); assert.equal(first.remaining.length,100);
  assert.equal(first.error.code,'NETWORK_BLOCKED');
  const retried = await processDownloadBatches(first.remaining,100,async rows=>({changed:rows.length,skipped:0}),()=>true,()=>{});
  assert.equal(retried.changed,100); assert.equal(retried.remaining.length,0);
});
test('leaving downloads stops unsent batches, deduplicates IDs and rejects malformed receipts', async () => {
  let current=true,calls=0;
  const ids=Array.from({length:200},(_,i)=>String(i));
  const result=await processDownloadBatches([...ids,ids[0]],100,async rows=>{
    calls++;current=false;return {changed:rows.length,skipped:0};
  },()=>current,()=>{});
  assert.equal(calls,1);assert.equal(result.total,200);assert.equal(result.remaining.length,100);
  const failed=await processDownloadBatches(['a'],100,async()=>({changed:2,skipped:0}),()=>true,()=>{});
  assert.equal(failed.processed,0);assert.equal(failed.unconfirmed,1);assert.deepEqual(failed.remaining,['a']);
});
