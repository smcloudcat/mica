const fs = require('node:fs');
const path = require('node:path');
const { COPYFILE_EXCL } = fs.constants;
const { digest } = require('./build-windows.cjs');
const baseline = require('../tests/fixtures/windows-upgrade-baseline.json');
const root = path.resolve(__dirname, '..');

const setupName = version => `Mica-${version}-Windows-x64-Setup.exe`;
const sha256 = /^[a-f0-9]{64}$/;

async function assertInstaller(file, version, expected, bytes) {
  if (path.basename(file) !== setupName(version) || typeof expected !== 'string' || !sha256.test(expected)) throw new Error('Invalid installer metadata');
  const stat = fs.lstatSync(file);
  if (!stat.isFile() || (bytes !== undefined && stat.size !== bytes) || await digest(file) !== expected) {
    throw new Error(`Installer does not match the recorded SHA-256: ${setupName(version)}`);
  }
}

async function hashRuntime(runtime, relative = '') {
  const rows = [];
  if (!fs.lstatSync(path.join(runtime, relative)).isDirectory()) throw new Error('Expected a runtime directory');
  for (const entry of fs.readdirSync(path.join(runtime, relative), { withFileTypes: true })) {
    if (!/^[a-zA-Z0-9._-]+$/.test(entry.name)) throw new Error('Unexpected runtime file name');
    const file = path.posix.join(relative, entry.name);
    if (entry.isDirectory()) rows.push(...await hashRuntime(runtime, file));
    else if (entry.isFile()) rows.push({ file, sha256: await digest(path.join(runtime, file)) });
    else throw new Error('Unexpected non-file in win-unpacked');
  }
  return relative ? rows : rows.sort((a, b) => a.file < b.file ? -1 : a.file > b.file ? 1 : 0);
}

async function readBuild(manifestPath, version) {
  const buildManifest = path.resolve(manifestPath);
  const meta = JSON.parse(fs.readFileSync(buildManifest, 'utf8'));
  if (meta.platform !== 'windows-x64' || meta.version !== version ||
      !Number.isSafeInteger(meta.bytes) || meta.bytes <= 0 || !/^release\/windows-[a-zA-Z0-9]+$/.test(meta.output) ||
      meta.installer !== `${meta.output}/${setupName(meta.version)}` ||
      (version === baseline.version && meta.sha256 !== baseline.sha256)) throw new Error('Invalid Windows build manifest');
  const candidateDir = path.dirname(buildManifest);
  const setup = path.join(candidateDir, setupName(meta.version));
  await assertInstaller(setup, meta.version, meta.sha256, meta.bytes);
  const runtime = await hashRuntime(path.join(candidateDir, 'win-unpacked'));
  for (const name of ['Mica.exe', 'version', 'resources/app.asar', 'resources/default_app.asar']) {
    if (!runtime.some(entry => entry.file === name)) throw new Error(`Missing packaged runtime file: ${name}`);
  }
  return { setup, meta, runtime };
}

async function stage(baselinePath, manifestPath) {
  const oldSetup = path.resolve(baselinePath);
  await assertInstaller(oldSetup, baseline.version, baseline.sha256);
  const { setup, meta, runtime } = await readBuild(manifestPath, baseline.targetVersion);
  fs.mkdirSync(path.join(root, 'release'), { recursive: true });
  const bundle = fs.mkdtempSync(path.join(root, 'release', 'installer-audit-'));
  for (const dir of ['installers', 'scripts', 'tests/fixtures', 'node_modules']) fs.mkdirSync(path.join(bundle, dir), { recursive: true });
  for (const file of [oldSetup, setup]) fs.copyFileSync(file, path.join(bundle, 'installers', path.basename(file)), COPYFILE_EXCL);
  await assertInstaller(path.join(bundle, 'installers', setupName(baseline.version)), baseline.version, baseline.sha256);
  await assertInstaller(path.join(bundle, 'installers', setupName(meta.version)), meta.version, meta.sha256, meta.bytes);
  for (const file of ['scripts/test-windows-installer.ps1', 'scripts/assert-windows-installer-environment.ps1',
    'scripts/cold-start-verify.cjs', 'scripts/native-dialog.ps1', 'tests/fixtures/windows-upgrade-baseline.json',
    'tests/fixtures/cold-start-library.json', 'package.json', 'LICENSE']) {
    fs.copyFileSync(path.join(root, file), path.join(bundle, file), COPYFILE_EXCL);
  }
  fs.copyFileSync(path.join(root, 'docs/windows-installer-audit.md'), path.join(bundle, 'README.md'), COPYFILE_EXCL);
  for (const dep of ['playwright', 'playwright-core']) {
    const src = path.dirname(require.resolve(`${dep}/package.json`));
    fs.cpSync(src, path.join(bundle, 'node_modules', dep), { recursive: true, dereference: false, errorOnExist: true, force: false,
      filter: file => {
        if (path.basename(file) === '.local-browsers') return false;
        if (fs.lstatSync(file).isSymbolicLink()) throw new Error('Unexpected dependency symlink');
        return true;
      } });
  }
  fs.writeFileSync(path.join(bundle, 'windows-audit.json'), JSON.stringify({
    platform: meta.platform, version: meta.version, bytes: meta.bytes, sha256: meta.sha256, runtime,
  }, null, 2) + '\n', { flag: 'wx' });
  return { bundle, baseline: baseline.sha256, candidate: meta.sha256, files: runtime.length };
}

if (require.main === module) {
  const [oldSetup, manifest] = process.argv.slice(2);
  if (!oldSetup || !manifest || process.argv.length !== 4) {
    console.error('Usage: node scripts/stage-windows-installer-audit.cjs <original 0.8.2 installer> <candidate build-manifest.json>');
    process.exitCode = 1;
  } else stage(oldSetup, manifest).then(result => console.log('MICA_INSTALLER_AUDIT_BUNDLE', JSON.stringify(result))).catch(error => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
module.exports = { assertInstaller, hashRuntime, readBuild };
