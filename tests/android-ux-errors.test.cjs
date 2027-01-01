const test = require('node:test');
const assert = require('node:assert/strict');
const cp = require('node:child_process');
const path = require('node:path');
const { selectStages, validateStageLog, validatePerformance, validateVaultPerformance, validateStateReadComponents, validateStartupPerformance } = require('../scripts/android-ux-check.cjs');

test('Android error acceptance is explicit and keeps two independent cold starts', () => {
  const foundation = selectStages();
  assert.equal(foundation.length, 25);
  assert.ok(foundation.every(stage => !stage.startsWith('errors-')));
  assert.deepEqual(selectStages('errors'), ['errors-protocol', 'errors-backup', 'errors-credentials',
    'errors-translation', 'errors-cold', 'errors-cold']);
  const changed = selectStages('errors');
  changed.pop();
  assert.equal(selectStages('errors').length, 6);
});

test('Android suites reject accidental stage mixing and unknown selections', () => {
  assert.deepEqual(selectStages('errors', 'errors-backup'), ['errors-backup']);
  for (const args of [['unknown'], ['foundation', 'errors-backup'], ['errors', 'upload'], ['errors', 'invalid']])
    assert.throws(() => selectStages(...args), /Unknown fixture/);
});

test('proxy action suite keeps cancellation followed by two cold starts and explicit cleanup separate', () => {
  assert.deepEqual(selectStages('proxy-actions'), ['proxy-actions','proxy-cold','proxy-cold','proxy-cleanup']);
  assert.deepEqual(selectStages('proxy-actions','proxy-cold'), ['proxy-cold']);
  assert.throws(() => selectStages('proxy-actions','errors-cold'), /Unknown fixture/);
});

test('proxy recovery repeats failed switches and two cold verifications without relaxing the foundation suite', () => {
  const recovery = selectStages('proxy-recovery');
  assert.equal(recovery.length, 20);
  assert.equal(recovery[0], 'resume-seed');
  for (let index = 1; index < 13; index += 3)
    assert.deepEqual(recovery.slice(index, index + 3), ['resume-switch-failure', 'resume-verify', 'resume-verify']);
  assert.deepEqual(recovery.slice(13), ['resume-recreate', 'resume-verify', 'resume-exit', 'resume-verify',
    'resume-remove-node', 'resume-missing', 'resume-cleanup']);
  assert.equal(selectStages().length, 25);
  recovery.pop(); assert.equal(selectStages('proxy-recovery').length, 20);
  assert.throws(() => selectStages('proxy-recovery','proxy-actions'), /Unknown fixture/);
});

test('controller readiness tests keep hard failures, independent cold recovery and cancellation separate', () => {
  assert.deepEqual(selectStages('proxy-readiness'), ['resume-seed', 'readiness-transient',
    'readiness-unauthorized', 'readiness-cold', 'readiness-forbidden', 'readiness-cold',
    'readiness-malformed', 'readiness-cold', 'readiness-timeout', 'readiness-cold',
    'readiness-cancel', 'readiness-off', 'resume-cleanup']);
  assert.throws(() => selectStages('proxy-readiness', 'resume-verify'), /Unknown fixture/);
  const list = selectStages('proxy-readiness');list.pop();assert.equal(selectStages('proxy-readiness').length, 13);
});

test('Android logs accept expected failure codes but reject actual failures, missing stages and wrong runtime builds', () => {
  const runtime = 'MICA_UX_RUNTIME id=synthetic-build pid=123';
  const success = 'MICA_ANDROID_UX_OK stage=resume-switch-failure package=isolated-debug externalNetwork=false';
  const diagnostic = 'MICA_PROXY_ROUTE {"attempt":{"phase":"RESOLVE_NODE","kind":"IO","code":"NETWORK_FAILED"}}';
  const log = [runtime, diagnostic, success].join('\n');
  assert.doesNotThrow(() => validateStageLog(log, 'resume-switch-failure', 'synthetic-build'));
  assert.doesNotThrow(() => validateStageLog(log.replaceAll('\n', '\r\n'), 'resume-switch-failure', 'synthetic-build'));
  for (const marker of ['MICA_DEVICE_SMOKE_FAILED errorType=AssertionError', 'ERROR_MESSAGE java.lang.AssertionError',
    'INSTRUMENTATION_FAILED: fixture', 'INSTRUMENTATION_ABORTED: fixture', 'FAILURES!!!'])
    assert.throws(() => validateStageLog(log + '\n' + marker, 'resume-switch-failure', 'synthetic-build'), /Device stage failed/);
  for (const invalid of [runtime, runtime + '\n' + success.replace('externalNetwork=false', 'externalNetwork=true'),
    runtime + '\n' + success.replace('resume-switch-failure', 'resume-verify')])
    assert.throws(() => validateStageLog(invalid, 'resume-switch-failure', 'synthetic-build'), /Device stage failed/);
  assert.throws(() => validateStageLog(log, 'resume-switch-failure', 'other-build'), /Runtime build identity mismatch/);
});

test('bookmark performance suite is isolated and keeps two independent cold starts', () => {
  assert.deepEqual(selectStages('library-performance'), ['library-actions','library-cold','library-cold']);
  assert.throws(() => selectStages('library-performance','proxy-cold'), /Unknown fixture/);
  const list=selectStages('library-performance');list.pop();assert.equal(selectStages('library-performance').length,3);
});

test('Android page performance uses two serial rounds, each followed by two cold processes', () => {
  assert.deepEqual(selectStages('page-performance'), ['performance-round-1','performance-cold','performance-cold',
    'performance-round-2','performance-cold','performance-cold']);
  assert.throws(() => selectStages('page-performance', 'library-cold'), /Unknown fixture/);
  const list = selectStages('page-performance'); list.pop(); assert.equal(selectStages('page-performance').length, 6);
});

test('Android performance receipts reject missing measurements, invalid counts and unsupported claims', () => {
  const memory = { appPssKiB: 100, VmRSSKiB: 200, javaUsedBytes: 1000, rendererIncluded: false };
  const value = { round: 1, counts: { credentials: 10000, bookmarks: 2000, history: 5000, searchQueries: 500, tabs: 12 },
    inputSamples: Array.from({ length: 30 }, () => ({ domEventToTwoFramesMs: 1, nativeCommitToVisualMs: 2, rows: 60 })),
    layouts: [1385,632,390].map(requestedWidthDip => ({ requestedWidthDip, overflow: false, scrollRetained: true, frames: 10 })),
    lazyTabs: true, pagePixels: true, memoryAfterSeed: memory, memoryAfterPages: memory, coldExpectedHash: 'a'.repeat(64),
    inputBoundary: 'not physical input latency', memoryBoundary: 'renderer excluded' };
  assert.equal(validatePerformance(value, 1), value);
  for (const mutate of [v => v.inputSamples.pop(), v => v.counts.credentials = 500,
    v => v.inputSamples[0].nativeCommitToVisualMs = NaN, v => v.layouts[1].overflow = true,
    v => v.memoryAfterSeed.rendererIncluded = true, v => v.inputBoundary = 'physical latency proved',
    v => v.coldExpectedHash = 'invalid']) {
    const invalid = structuredClone(value); mutate(invalid); assert.throws(() => validatePerformance(invalid, 1));
  }
});

test('invalid Android suite and cleanup requests stop before accessing a device', () => {
  for (const args of [['--suite=invalid'], ['--suite=errors', '--stage=upload'], ['--suite=errors', '--cleanup-debug']]) {
    const result = cp.spawnSync(process.execPath, [path.resolve(__dirname, '../scripts/android-ux-check.cjs'),
      '--serial=synthetic-unavailable', ...args], { encoding: 'utf8', windowsHide: true });
    assert.equal(result.status, 1);
    assert.match(result.stderr, /Unknown fixture|Cleanup only owns a fresh installation/);
    assert.doesNotMatch(result.stderr, /device.*not found|adb.*failed/i);
  }
});

test('vault measurements keep two rounds and validate main-thread and cold-start boundaries', () => {
  assert.deepEqual(selectStages('vault-performance'), ['vault-round-1','vault-cold','vault-cold','vault-round-2','vault-cold','vault-cold']);
  assert.throws(() => selectStages('vault-performance', 'performance-cold'), /Unknown fixture/);
  const samples = length => Array.from({ length }, () => ({ wallMs: 1, cpuMs: .5 }));
  const value = { stage: 'vault-cold', round: 1, counts: { credentials: 10000, bookmarks: 2000, history: 5000, searchQueries: 500, tabs: 12 },
    snapshotSamples: samples(30), rawProjectionSamples: samples(5), stateReloadSamples: samples(3), credentialParseSamples: samples(3),
    startup: { onCreateWallMs: 1, onCreateCpuMs: 1, launchToTrustedUiMs: 2 }, startupHasLargeVault: true,
    firstOpen: { rows: 60, nativeCommitToVisualMs: 20, domClickToTwoFramesMs: 10 }, lazyTabs: true,
    memory: { rendererIncluded: false, appPssKiB: 100 }, coldExpectedHash: 'a'.repeat(64), boundary: 'not cold disk IO; not physical input' };
  assert.equal(validateVaultPerformance(value, 'vault-cold', 1), value);
  for (const mutate of [v => v.snapshotSamples.pop(), v => v.stateReloadSamples[0].cpuMs = -1,
    v => v.startupHasLargeVault = false, v => v.firstOpen.rows = 0, v => v.boundary = 'cold disk IO']) {
    const invalid = structuredClone(value); mutate(invalid); assert.throws(() => validateVaultPerformance(invalid, 'vault-cold', 1));
  }
});

test('startup read breakdown requires every real step and finite wall and thread CPU samples', () => {
  const keys = ['bookmarks', 'history', 'searchQueries', 'vaultKey', 'vaultDecrypt', 'vaultJson', 'credentialValidation'];
  const value = Array.from({ length: 3 }, () => Object.fromEntries(keys.map(key => [key, { wallMs: 1, cpuMs: .5 }])));
  assert.equal(validateStateReadComponents(value), value);
  for (const mutate of [v => v.pop(), v => delete v[0].vaultDecrypt, v => v[0].extra = { wallMs: 1, cpuMs: 1 },
    v => v[1].bookmarks.wallMs = NaN, v => v[2].credentialValidation.cpuMs = -1]) {
    const invalid = structuredClone(value); mutate(invalid); assert.throws(() => validateStateReadComponents(invalid));
  }
  assert.throws(() => validateStateReadComponents(undefined));
});

test('actual startup sampling keeps unprofiled cold starts and accepts only code locations', () => {
  assert.deepEqual(selectStages('startup-performance'), ['launch-round-1', 'launch-cold', 'launch-cold', 'launch-profiled',
    'launch-round-2', 'launch-cold', 'launch-cold', 'launch-profiled']);
  assert.throws(() => selectStages('startup-performance', 'vault-cold'), /Unknown fixture/);
  const value = { stage: 'launch-profiled', round: 1, pid: 123, counts: { credentials: 10000, bookmarks: 2000, history: 5000, searchQueries: 500, tabs: 12 },
    startup: { onCreateWallMs: 500, onCreateCpuMs: 400, launchToTrustedUiMs: 600 }, startupHasLargeVault: true, profiled: true, lazyTabs: true, adBlockValidated: true, builtInRules: 10001,
    coldExpectedHash: 'a'.repeat(64), boundary: 'not physical input; not exact phase timings',
    stackProfile: { intervalMs: 20, boundary: 'sampling can perturb the main thread', samples: [
      { atMs: 1, captureMs: 1, frames: ['cn.czzu.mica.MainActivity.onCreate:195', 'android.app.Activity.performCreate:1'] },
      { atMs: 22, captureMs: .5, frames: ['cn.czzu.mica.AdBlock.defaults:21', 'cn.czzu.mica.MainActivity.onCreate:195', 'okio.-SegmentedByteString.checkOffsetAndCount:27'] }] } };
  assert.equal(validateStartupPerformance(value, value.stage, 1), value);
  for (const mutate of [v => v.pid = 0, v => v.profiled = false, v => v.counts.credentials--,
    v => v.startup.onCreateWallMs = NaN, v => v.stackProfile.samples[1].atMs = 0,
    v => v.stackProfile.samples[0].captureMs = -1, v => v.stackProfile.samples[0].frames.push('password=secret'),
    v => v.stackProfile.samples = [], v => v.stackProfile.intervalMs = 1]) {
    const invalid = structuredClone(value); mutate(invalid); assert.throws(() => validateStartupPerformance(invalid, value.stage, 1));
  }
  const cold = { ...value, stage: 'launch-cold', profiled: false, stackProfile: {} };
  assert.equal(validateStartupPerformance(cold, cold.stage, 1), cold);
  assert.throws(() => validateStartupPerformance({ ...cold, stackProfile: value.stackProfile }, cold.stage, 1));
});
