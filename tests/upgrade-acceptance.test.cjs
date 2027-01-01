const assert = require('node:assert/strict');
const { test } = require('node:test');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createHash } = require('node:crypto');
const { parseNodes, checkRows } = require('../scripts/android-panel-check.cjs');
const { assertInstaller, hashRuntime, readBuild } = require('../scripts/stage-windows-installer-audit.cjs');
const baseline = require('./fixtures/windows-upgrade-baseline.json');

const sha256 = text => createHash('sha256').update(text).digest('hex');
function temporaryDirectory(t) {
  const temp = fs.realpathSync(os.tmpdir());
  const dir = fs.mkdtempSync(path.join(temp, 'mica-installer-fixture-'));
  t.after(() => {
    const actual = fs.realpathSync(dir);
    assert.ok(actual === dir && path.dirname(actual) === temp && path.basename(actual).startsWith('mica-installer-fixture-'));
    fs.rmSync(actual, { recursive: true, maxRetries: 3 });
  });
  return dir;
}

function history(title, visits) {
  return parseNodes(`<?xml version="1.0"?><hierarchy><node package="cn.czzu.mica">
    <node package="cn.czzu.mica" resource-id="mica-sidebar">
      <node package="cn.czzu.mica" text="共 1 条"/>
      <node package="cn.czzu.mica" class="android.widget.Button" text="Sidebar title 访问 9 次"/>
    </node>
    <node package="cn.czzu.mica" text="浏览足迹."/>
    <node package="cn.czzu.mica" text="共 1 条"/>
    <node package="cn.czzu.mica" class="android.widget.Button" text="${title} example.test · 10:00 访问 ${visits} 次"/>
    <node package="cn.czzu.mica" class="android.widget.CheckBox" text="选择 ${title}"/>
  </node></hierarchy>UI hierchary dumped to: /dev/tty`);
}

test('Android upgrade checks bind visits and decoded titles to the actual panel row', () => {
  const nodes = history('A &amp; B', 2);
  checkRows(nodes, 'history', [{ title: 'A & B', visits: 2 }]);
  assert.throws(() => checkRows(nodes, 'history', [{ title: 'A & B', visits: 9 }]), /Visit count mismatch/);
  assert.throws(() => checkRows(nodes, 'history', [{ title: 'Sidebar title', visits: 9 }]), /title\/order mismatch/);
  assert.throws(() => checkRows(nodes.filter(n => n.sidebar || n.text !== '共 1 条'), 'history', [{ title: 'A & B' }]), /incorrect total/);
  assert.throws(() => checkRows(nodes.filter(n => n.role !== 'CheckBox'), 'history', [{ title: 'A & B' }]), /not all rows visible/);
});

test('Android panel failures omit personal rows and reject incomplete and unrelated UI dumps', () => {
  assert.throws(() => checkRows(history('observed-private', 3), 'history', [{ title: 'expected-private' }]),
    error => !error.message.includes('private') && error.message.includes('mismatch'));
  assert.throws(() => parseNodes('<?xml version="1.0"?><hierarchy>'), /Incomplete/);
  assert.throws(() => parseNodes('<?xml version="1.0"?><hierarchy><node package="cn.czzu.mica.dev"/></hierarchy>'), /foreground/);
});

test('installer-specific cold starts refuse local profiles before launching Electron', () => {
  for (const args of [['--ci-stage=seed'], ['--ci-stage=verify'], ['--ci-stage=seed', '--disposable-vm'],
    ['--ci-stage=verify', `--installer-marker=${'a'.repeat(32)}`]]) {
    const result = spawnSync(process.execPath, [path.resolve(__dirname, '../scripts/cold-start-verify.cjs'),
      `--exe=${process.execPath}`, ...args], { encoding: 'utf8', env: { ...process.env, GITHUB_ACTIONS: 'false' } });
    assert.equal(result.status, 1);
    assert.match(result.stderr, /require the disposable Windows installer runner/);
  }
});

test('offline installers must match name, byte count and SHA-256 before staging', async t => {
  const dir = temporaryDirectory(t);
  const file = path.join(dir, 'Mica-0.8.3-Windows-x64-Setup.exe');
  fs.writeFileSync(file, 'candidate');
  await assertInstaller(file, '0.8.3', sha256('candidate'), 9);
  await assert.rejects(assertInstaller(file, '0.8.2', sha256('candidate')), /metadata/);
  await assert.rejects(assertInstaller(file, '0.8.3', sha256('candidate'), 8), /SHA-256/);
  fs.writeFileSync(file, 'different');
  await assert.rejects(assertInstaller(file, '0.8.3', sha256('candidate'), 9), /SHA-256/);
});

test('audit requires the pinned baseline, a matching build path and a complete runtime', async t => {
  const dir = temporaryDirectory(t);
  const manifest = path.join(dir, 'build-manifest.json');
  const output = 'release/windows-fixture';
  const build = version => ({ platform: 'windows-x64', version, output, bytes: 4, sha256: sha256('test'),
    installer: `${output}/Mica-${version}-Windows-x64-Setup.exe` });
  fs.writeFileSync(manifest, JSON.stringify(build(baseline.version)));
  await assert.rejects(readBuild(manifest, baseline.version), /Invalid Windows build manifest/);
  const meta = build(baseline.targetVersion);
  fs.writeFileSync(manifest, JSON.stringify({ ...meta, installer: '../different.exe' }));
  await assert.rejects(readBuild(manifest, baseline.targetVersion), /Invalid Windows build manifest/);
  fs.writeFileSync(manifest, JSON.stringify(meta));
  fs.writeFileSync(path.join(dir, path.basename(meta.installer)), 'test');
  const runtime = path.join(dir, 'win-unpacked');
  fs.mkdirSync(path.join(runtime, 'resources'), { recursive: true });
  for (const file of ['Mica.exe', 'version', 'resources/app.asar']) fs.writeFileSync(path.join(runtime, file), file);
  await assert.rejects(readBuild(manifest, baseline.targetVersion), /Missing packaged runtime file/);
  fs.writeFileSync(path.join(runtime, 'resources/default_app.asar'), 'default');
  const { runtime: files } = await readBuild(manifest, baseline.targetVersion);
  assert.deepEqual(files.map(entry => entry.file), ['Mica.exe', 'resources/app.asar', 'resources/default_app.asar', 'version']);
  assert.equal(files[1].sha256, sha256('resources/app.asar'));
  fs.writeFileSync(path.join(runtime, 'bad path'), 'invalid');
  await assert.rejects(hashRuntime(runtime), /Unexpected runtime file name/);
});

test('PowerShell verify-only accepts inert inputs and rejects a damaged bundle before any setup',
  { skip: process.platform !== 'win32' }, t => {
    const dir = temporaryDirectory(t);
    const script = 'scripts/test-windows-installer.ps1';
    const write = (file, body) => {
      const full = path.join(dir, file);
      fs.mkdirSync(path.dirname(full), { recursive: true });
      fs.writeFileSync(full, body);
    };
    write(script, fs.readFileSync(path.join(__dirname, '..', script)));
    for (const name of ['scripts/assert-windows-installer-environment.ps1', 'scripts/cold-start-verify.cjs',
      'scripts/native-dialog.ps1', 'tests/fixtures/cold-start-library.json', 'node_modules/playwright/index.js',
      'node_modules/playwright-core/index.js']) write(name, 'inert');
    write('tests/fixtures/windows-upgrade-baseline.json', JSON.stringify({ ...baseline, sha256: sha256('old') }));
    const old = `installers/Mica-${baseline.version}-Windows-x64-Setup.exe`;
    const current = `installers/Mica-${baseline.targetVersion}-Windows-x64-Setup.exe`;
    write(old, 'old');
    write(current, 'new');
    const meta = { platform: 'windows-x64', version: baseline.targetVersion, bytes: 3, sha256: sha256('new'),
      runtime: ['Mica.exe', 'version', 'resources/app.asar', 'resources/default_app.asar'].map(file => ({ file, sha256: sha256(file) })) };
    write('windows-audit.json', JSON.stringify(meta));
    const verify = () => spawnSync('pwsh.exe', ['-NoProfile', '-NonInteractive', '-File', script, '-VerifyOnly'],
      { cwd: dir, encoding: 'utf8', windowsHide: true, timeout: 15000 });
    const result = verify();
    assert.equal(result.status, 0, result.stderr || result.error?.message);
    assert.match(result.stdout, /MICA_INSTALLER_INPUTS_OK runtimeEntries=4 installed=false/);
    write(old, 'bad');
    assert.match(verify().stderr, /Unexpected baseline installer/);
    write(old, 'old');
    write(current, 'bad');
    assert.match(verify().stderr, /Wrong installer artifact/);
    write(current, 'new');
    meta.runtime.push({ file: '../Mica.exe', sha256: sha256('bad') });
    write('windows-audit.json', JSON.stringify(meta));
    assert.match(verify().stderr, /Invalid runtime file list/);
  });
