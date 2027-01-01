const fs = require('node:fs');
const path = require('node:path');
const cp = require('node:child_process');
const crypto = require('node:crypto');
const assert = require('node:assert/strict');

const root = path.resolve(__dirname, '..');
const pkg = 'cn.czzu.mica.dev';
const stages = ['startup-open', 'startup-restore', 'startup-refresh', 'startup-cancel', 'startup-switch', 'startup-home',
  'resume-seed', 'resume-verify', 'resume-verify', 'resume-recreate',
  'resume-switch-failure', 'resume-verify', 'resume-exit', 'resume-verify', 'resume-core-loss', 'resume-verify',
  'resume-remove-node', 'resume-missing', 'resume-cancel', 'resume-off', 'resume-corrupt',
  'resume-cleanup', 'download-batches', 'upload-ownership', 'upload'];
const errorStages = ['errors-protocol', 'errors-backup', 'errors-credentials', 'errors-translation', 'errors-cold', 'errors-cold'];
const proxyStages = ['proxy-actions', 'proxy-cold', 'proxy-cold', 'proxy-cleanup'];
const recoveryStages = ['resume-seed', ...Array.from({ length: 4 }, () =>
  ['resume-switch-failure', 'resume-verify', 'resume-verify']).flat(),
  'resume-recreate', 'resume-verify', 'resume-exit', 'resume-verify',
  'resume-remove-node', 'resume-missing', 'resume-cleanup'];
const readinessStages = ['resume-seed', 'readiness-transient', 'readiness-unauthorized', 'readiness-cold',
  'readiness-forbidden', 'readiness-cold', 'readiness-malformed', 'readiness-cold',
  'readiness-timeout', 'readiness-cold', 'readiness-cancel', 'readiness-off', 'resume-cleanup'];
const libraryStages = ['library-actions', 'library-cold', 'library-cold'];
const performanceStages = ['performance-round-1', 'performance-cold', 'performance-cold',
  'performance-round-2', 'performance-cold', 'performance-cold'];
const vaultStages = ['vault-round-1', 'vault-cold', 'vault-cold', 'vault-round-2', 'vault-cold', 'vault-cold'];
const launchStages = ['launch-round-1', 'launch-cold', 'launch-cold', 'launch-profiled',
  'launch-round-2', 'launch-cold', 'launch-cold', 'launch-profiled'];
const screenshots = { 'download-batches': ['downloads-selected', 'downloads-filtered'],
  upload: ['upload-files', 'upload-after-rotation', 'upload-home-after-late-result'],
  'errors-backup': ['errors-backup-password', 'errors-backup-receipt', 'errors-backup-partial', 'errors-backup-retried'],
  'errors-credentials': ['errors-credential-save', 'credential-import-invalid', 'credential-import-save-failed',
    'credential-import-partial', 'credential-remove-failed'],
  'errors-translation': ['errors-translation-timeout', 'errors-translation-retry', 'translation-task-partial', 'translation-task-retried'],
  'proxy-actions': ['proxy-timeout', 'proxy-switch-failed', 'proxy-cancelling', 'proxy-cancelled'],
  'library-actions': ['bookmark-import-invalid', 'bookmark-move-failed', 'bookmark-delete-failed', 'bookmark-final'],
  'performance-round-1': ['performance-r1-credentials', 'performance-r1-page-wide', 'performance-r1-page-632', 'performance-r1-page-390'],
  'performance-round-2': ['performance-r2-credentials', 'performance-r2-page-wide', 'performance-r2-page-632', 'performance-r2-page-390'],
  'vault-round-1': ['vault-r1-first-credentials'], 'vault-round-2': ['vault-r2-first-credentials'] };
const digest = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const arg = name => process.argv.find(value => value.startsWith(`--${name}=`))?.slice(name.length + 3);
function selectStages(suite = 'foundation', stage) {
  assert.ok(['foundation', 'errors', 'proxy-actions', 'proxy-recovery', 'proxy-readiness', 'library-performance', 'page-performance', 'vault-performance', 'startup-performance'].includes(suite), 'Unknown fixture suite');
  const selected = suite === 'proxy-readiness' ? readinessStages : suite === 'proxy-recovery' ? recoveryStages : suite === 'startup-performance' ? launchStages : suite === 'vault-performance' ? vaultStages : suite === 'page-performance' ? performanceStages : suite === 'library-performance' ? libraryStages : suite === 'proxy-actions' ? proxyStages : suite === 'errors' ? errorStages : stages;
  assert.ok(!stage || selected.includes(stage), 'Unknown fixture stage for suite');
  return stage ? [stage] : [...selected];
}
function validateStageLog(result, stage, buildId) {
  const lines = result.split(/\r?\n/);
  assert.ok(lines.includes(`MICA_ANDROID_UX_OK stage=${stage} package=isolated-debug externalNetwork=false`)
    && !lines.some(line => /^(?:MICA_[A-Z0-9_]+_FAILED\b|ERROR_MESSAGE\b|INSTRUMENTATION_(?:FAILED|ABORTED)\b|FAILURES\b)/.test(line)),
  'Device stage failed: ' + stage);
  assert.ok(lines.some(line => line.startsWith('MICA_UX_RUNTIME id=' + buildId + ' pid=')), 'Runtime build identity mismatch');
}
function validatePerformance(value, round) {
  assert.equal(value.round, round);
  assert.deepEqual(value.counts, { credentials: 10000, bookmarks: 2000, history: 5000, searchQueries: 500, tabs: 12 });
  assert.equal(value.inputSamples.length, 30);
  for (const sample of value.inputSamples) {
    for (const key of ['domEventToTwoFramesMs', 'nativeCommitToVisualMs']) assert.ok(Number.isFinite(sample[key]) && sample[key] >= 0, key);
    assert.ok([0, 1, 60].includes(sample.rows));
  }
  assert.equal(value.layouts.length, 3);
  assert.deepEqual(value.layouts.slice(1).map(row => row.requestedWidthDip), [632, 390]);
  for (const layout of value.layouts) { assert.equal(layout.overflow, false); assert.equal(layout.scrollRetained, true); assert.ok(layout.frames > 0); }
  assert.equal(value.lazyTabs, true); assert.equal(value.pagePixels, true);
  for (const memory of [value.memoryAfterSeed, value.memoryAfterPages]) {
    assert.ok(memory.appPssKiB > 0 && memory.VmRSSKiB > 0 && memory.javaUsedBytes > 0); assert.equal(memory.rendererIncluded, false);
  }
  assert.match(value.coldExpectedHash, /^[a-f0-9]{64}$/);
  assert.match(value.inputBoundary, /not physical/); assert.match(value.memoryBoundary, /renderer excluded/);
  return value;
}
function validateVaultPerformance(value, stage, round) {
  assert.equal(value.stage, stage); assert.equal(value.round, round);
  assert.deepEqual(value.counts, { credentials: 10000, bookmarks: 2000, history: 5000, searchQueries: 500, tabs: 12 });
  const nonnegative = number => assert.ok(Number.isFinite(number) && number >= 0);
  for (const [key, count] of [['snapshotSamples', 30], ['rawProjectionSamples', 5], ['stateReloadSamples', 3], ['credentialParseSamples', 3]]) {
    assert.equal(value[key].length, count);
    for (const sample of value[key]) { nonnegative(sample.wallMs); nonnegative(sample.cpuMs); }
  }
  for (const key of ['onCreateWallMs', 'onCreateCpuMs', 'launchToTrustedUiMs']) nonnegative(value.startup[key]);
  assert.equal(value.startupHasLargeVault, stage === 'vault-cold');
  assert.equal(value.firstOpen.rows, 60);
  nonnegative(value.firstOpen.nativeCommitToVisualMs); nonnegative(value.firstOpen.domClickToTwoFramesMs);
  assert.equal(value.lazyTabs, true); assert.equal(value.memory.rendererIncluded, false); assert.ok(value.memory.appPssKiB > 0);
  assert.match(value.coldExpectedHash, /^[a-f0-9]{64}$/);
  assert.match(value.boundary, /not cold disk IO/); assert.match(value.boundary, /not physical input/);
  return value;
}
function validateStateReadComponents(value) {
  const keys = ['bookmarks', 'history', 'searchQueries', 'vaultKey', 'vaultDecrypt', 'vaultJson', 'credentialValidation'];
  assert.ok(Array.isArray(value)); assert.equal(value.length, 3);
  for (const phases of value) {
    assert.deepEqual(Object.keys(phases).sort(), [...keys].sort());
    for (const name of keys) for (const key of ['wallMs', 'cpuMs'])
      assert.ok(Number.isFinite(phases[name][key]) && phases[name][key] >= 0, `${name}.${key}`);
  }
  return value;
}
function validateStartupPerformance(value, stage, round) {
  assert.ok(launchStages.includes(stage)); assert.equal(value.stage, stage); assert.equal(value.round, round);
  assert.deepEqual(value.counts, { credentials: 10000, bookmarks: 2000, history: 5000, searchQueries: 500, tabs: 12 });
  assert.equal(value.startupHasLargeVault, !stage.startsWith('launch-round-'));
  assert.equal(value.profiled, stage === 'launch-profiled'); assert.equal(value.lazyTabs, true);
  assert.equal(value.adBlockValidated, true); assert.ok(Number.isSafeInteger(value.builtInRules) && value.builtInRules > 10000);
  assert.ok(Number.isSafeInteger(value.pid) && value.pid > 0);
  for (const key of ['onCreateWallMs', 'onCreateCpuMs', 'launchToTrustedUiMs'])
    assert.ok(Number.isFinite(value.startup[key]) && value.startup[key] > 0, key);
  assert.match(value.coldExpectedHash, /^[a-f0-9]{64}$/);
  assert.match(value.boundary, /not physical input/); assert.match(value.boundary, /not exact phase timings/);
  if (!value.profiled) assert.deepEqual(value.stackProfile, {});
  else {
    assert.equal(value.stackProfile.intervalMs, 20);
    assert.match(value.stackProfile.boundary, /sampling can perturb/);
    const samples = value.stackProfile.samples;
    assert.ok(Array.isArray(samples) && samples.length > 0 && samples.length < 2000);
    let previous = -1;
    for (const sample of samples) {
      assert.ok(Number.isFinite(sample.atMs) && sample.atMs >= previous && sample.atMs >= 0 && sample.atMs <= value.startup.onCreateWallMs);
      previous = sample.atMs;
      assert.ok(Number.isFinite(sample.captureMs) && sample.captureMs >= 0);
      assert.ok(Array.isArray(sample.frames) && sample.frames.length > 0);
      for (const frame of sample.frames) assert.match(frame, /^[A-Za-z0-9_.$<>-]+\.[A-Za-z0-9_$<>-]+:-?\d+$/);
    }
    assert.ok(samples.some(row => row.frames.some(frame => frame.startsWith('cn.czzu.mica.MainActivity.onCreate:'))));
  }
  return value;
}

async function main() {
  const serial = arg('serial');
  assert.match(serial || '', /^[A-Za-z0-9._:-]+$/, 'Specify --serial=<test tablet>');
  const stage = arg('stage');
  const suite = arg('suite') || 'foundation', selected = selectStages(suite, stage);
  const cleanup = process.argv.includes('--cleanup-debug');
  assert.ok(!cleanup || process.argv.includes('--install-debug'), 'Cleanup only owns a fresh installation');
  const output = path.resolve(root, arg('out') || '.workbuddy/android-ux');
  assert.ok(output.startsWith(path.join(root, '.workbuddy') + path.sep), 'Evidence must stay in .workbuddy');
  if (suite !== 'foundation') assert.ok(!fs.existsSync(path.join(output, 'acceptance.json')), 'Keep earlier acceptance receipts unchanged');
  fs.mkdirSync(output, { recursive: true });
  const adb = (...args) => cp.execFileSync('adb', ['-s', serial, ...args],
    { encoding: 'utf8', timeout: 150000, windowsHide: true, maxBuffer: 2 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] });
  assert.equal(adb('get-state').trim(), 'device');
  function dailyIdentity() {
    const data = adb('shell', 'dumpsys', 'package', 'cn.czzu.mica');
    return ['versionName', 'versionCode', 'lastUpdateTime'].map(key => data.match(new RegExp(`\\b${key}=([^\\r\\n]+)`))?.[1]?.trim());
  }
  const before = dailyIdentity();
  const rotation = () => ['accelerometer_rotation', 'user_rotation'].map(key => adb('shell', 'settings', 'get', 'system', key).trim());
  const initialRotation = rotation();
  function preferences() {
    return {
      rotation: rotation(),
      inputMethod: adb('shell', 'settings', 'get', 'secure', 'default_input_method').trim(),
      hardwareIme: adb('shell', 'settings', 'get', 'secure', 'show_ime_with_hard_keyboard').trim(),
      screenTimeout: adb('shell', 'settings', 'get', 'system', 'screen_off_timeout').trim(),
      stayAwake: adb('shell', 'settings', 'get', 'global', 'stay_on_while_plugged_in').trim(),
      browser: adb('shell', 'cmd', 'role', 'get-role-holders', '--user', '0', 'android.app.role.BROWSER').trim(),
    };
  }
  const initialPreferences = suite !== 'foundation' ? preferences() : null;
  const apk = path.join(root, 'android/app/build/outputs/apk/debug/app-debug.apk');
  const testApk = path.join(root, 'android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk');
  const identity = JSON.parse(fs.readFileSync(path.join(root, 'dist/build-info.json'), 'utf8'));
  assert.equal(identity.sourceSha256, require('./build-identity.cjs').sourceDigest(root), 'Build the current Android sources first');
  const approved = await require('./verify-android.cjs').verify(apk, true);
  assert.equal(approved.package, pkg);
  function installedHash(name) {
    const location = adb('shell', 'pm', 'path', name).trim().replace(/^package:/, '');
    assert.match(location, /^\/data\/app\/[a-zA-Z0-9./_=~-]+\/base\.apk$/);
    return adb('shell', 'sha256sum', location).split(/\s/)[0];
  }
  // Only resume a fixture created here, never an unrelated development installation.
  const record = path.join(root, '.workbuddy', `android-ux-owner-${digest(serial).slice(0, 16)}.json`);
  const fixtureId = () => digest(adb('shell', 'pm', 'path', pkg));
  const testSha256 = digest(fs.readFileSync(testApk));
  const dailyApk = suite !== 'foundation' ? installedHash('cn.czzu.mica') : null;
  const existingDailyTest = suite !== 'foundation' && adb('shell', 'pm', 'list', 'packages', 'cn.czzu.mica.test').trim()
    ? installedHash('cn.czzu.mica.test') : null;
  const receipts = [];
  let installedApp = false, installedTest = false, fixtureRemoved = false;
  try {
    if (process.argv.includes('--install-debug')) {
      assert.equal(adb('shell', 'pm', 'list', 'packages', pkg).trim(), '', 'A preexisting .dev package will not be replaced');
      assert.match(adb('install', apk), /Success/); installedApp = true;
      assert.match(adb('install', testApk), /Success/); installedTest = true;
      fs.writeFileSync(record, JSON.stringify({ id: fixtureId() }));
    }
    assert.ok(fs.existsSync(record) && JSON.parse(fs.readFileSync(record, 'utf8')).id === fixtureId(), 'Use --install-debug on a fresh test device');
    assert.equal(installedHash(pkg), approved.sha256, 'Installed debug app differs from build');
    assert.equal(installedHash(pkg + '.test'), testSha256, 'Installed instrumentation differs from build');
    fs.writeFileSync(path.join(output, 'apk.json'), JSON.stringify({ ...approved, buildId: identity.id, testSha256 }, null, 2));
    for (const [index, value] of selected.entries()) {
      adb('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP');
      adb('shell', 'am', 'force-stop', pkg); // Only the disposable fixture, never the daily-use package.
      const result = adb('shell', 'am', 'instrument', '-w', '-e', 'uxStage', value,
        `${pkg}.test/cn.czzu.mica.MicaInstrumentation`);
      const name = `${String(index + 1).padStart(2, '0')}-${value}`;
      fs.writeFileSync(path.join(output, name + '.log'), result);
      assert.deepEqual(dailyIdentity(), before, 'Daily APK identity must remain unchanged');
      assert.deepEqual(rotation(), initialRotation, 'Device rotation settings must be restored');
      if (initialPreferences) assert.deepEqual(preferences(), initialPreferences, 'Device preferences must remain unchanged');
      validateStageLog(result, value, identity.id);
      const images = {};
      for (const shot of screenshots[value] || []) {
        const file = path.join(output, `${shot}.png`);
        adb('pull', `/sdcard/Android/data/${pkg}/files/ux-acceptance/${shot}.png`, file);
        images[shot] = digest(fs.readFileSync(file));
      }
      let measurement;
      if (suite === 'page-performance' && value.startsWith('performance-round-')) {
        const name = value + '.json', file = path.join(output, name);
        adb('pull', `/sdcard/Android/data/${pkg}/files/ux-acceptance/${name}`, file);
        const data = validatePerformance(JSON.parse(fs.readFileSync(file, 'utf8')), Number(value.at(-1)));
        measurement = { file: name, sha256: digest(fs.readFileSync(file)), samples: data.inputSamples.length };
      }
      if (suite === 'vault-performance') {
        const round = stage ? Number(value.at(-1)) : index < 3 ? 1 : 2;
        const file = path.join(output, name + '.json');
        adb('pull', `/sdcard/Android/data/${pkg}/files/ux-acceptance/${value}.json`, file);
        const data = validateVaultPerformance(JSON.parse(fs.readFileSync(file, 'utf8')), value, round);
        validateStateReadComponents(data.stateReadComponents);
        assert.match(data.stateReadBoundary, /not cold disk IO/);
        measurement = { file: path.basename(file), sha256: digest(fs.readFileSync(file)), samples: data.snapshotSamples.length };
      }
      if (suite === 'startup-performance') {
        const file = path.join(output, name + '.json');
        adb('pull', `/sdcard/Android/data/${pkg}/files/ux-acceptance/${value}.json`, file);
        const round = stage ? Number(result.match(/MICA_ANDROID_LAUNCH_OK round=(\d+)/)?.[1]) : index < 4 ? 1 : 2;
        const data = validateStartupPerformance(JSON.parse(fs.readFileSync(file, 'utf8')), value, round);
        measurement = { file: path.basename(file), sha256: digest(fs.readFileSync(file)), samples: data.stackProfile.samples?.length || 0 };
      }
      const pid = Number(result.match(/MICA_UX_RUNTIME id=[^\s]+ pid=(\d+)/)?.[1]);
      if (['page-performance', 'vault-performance', 'startup-performance'].includes(suite)) {
        assert.ok(Number.isSafeInteger(pid) && pid > 0 && receipts.every(row => row.pid !== pid), 'Fresh process for every performance stage');
        if (value === 'performance-cold') assert.ok(result.includes('MICA_ANDROID_PERFORMANCE_COLD_OK round=' + (index < 3 ? 1 : 2)));
        if (suite === 'vault-performance') assert.ok(result.includes('MICA_ANDROID_VAULT_OK round=' + (index < 3 ? 1 : 2)));
        if (suite === 'startup-performance') assert.ok(result.includes('MICA_ANDROID_LAUNCH_OK round=' + (index < 4 ? 1 : 2)));
      }
      receipts.push({ stage: value, passed: true, logSha256: digest(result), images, measurement, ...(['page-performance', 'vault-performance', 'startup-performance'].includes(suite) ? { pid } : {}) });
      console.log('MICA_ANDROID_UX_STAGE_OK', value);
    }
  } finally {
    if (cleanup && installedApp) {
      if (installedTest) {
        assert.equal(installedHash(pkg + '.test'), testSha256, 'Refuse to remove a replaced test APK');
        assert.match(adb('uninstall', pkg + '.test'), /Success/);
      }
      assert.equal(installedHash(pkg), approved.sha256, 'Refuse to remove a replaced debug APK');
      assert.match(adb('uninstall', pkg), /Success/);
      if (fs.existsSync(record)) fs.unlinkSync(record);
      fixtureRemoved = true;
    }
    assert.deepEqual(dailyIdentity(), before, 'Daily APK identity must remain unchanged');
    if (dailyApk) assert.equal(installedHash('cn.czzu.mica'), dailyApk, 'Daily APK bytes must remain unchanged');
    if (existingDailyTest) assert.equal(installedHash('cn.czzu.mica.test'), existingDailyTest, 'Preexisting daily test package must remain unchanged');
    else if (suite !== 'foundation') assert.equal(adb('shell', 'pm', 'list', 'packages', 'cn.czzu.mica.test').trim(), '', 'Do not add a daily test package');
    if (initialPreferences) assert.deepEqual(preferences(), initialPreferences, 'Device preferences must remain unchanged after cleanup');
  }
  fs.writeFileSync(path.join(output, stage ? `receipt-${stage}.json` : 'acceptance.json'), JSON.stringify({
    serial, at: new Date().toISOString(), suite, package: pkg, dailyPackageChanged: false,
    buildId: identity.id, sourceSha256: identity.sourceSha256, apkSha256: approved.sha256, testSha256,
    computerGuiUsed: false, externalNetwork: false, rotationRestored: true,
    ...(initialPreferences ? { devicePreferencesPreserved: true, dailyApkPreserved: true, preexistingDailyTestPreserved: true } : {}),
    fixtureRemoved, stages: receipts,
  }, null, 2));
  console.log('MICA_ANDROID_UX_ACCEPTANCE_OK', `stages=${receipts.length}`, 'dailyPackage=unchanged');
}
if (require.main === module) main().catch(error => { console.error('MICA_ANDROID_UX_FAILED', error.code === 'ERR_ASSERTION' ? error.message : error.name); process.exitCode = 1; });
module.exports = { selectStages, validateStageLog, validatePerformance, validateVaultPerformance, validateStateReadComponents, validateStartupPerformance };
