// Compare each verified NSIS archive to its own build, without running either installer.
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { isDeepStrictEqual } = require('node:util');
const { hashRuntime, readBuild } = require('./stage-windows-installer-audit.cjs');
const baseline = require('../tests/fixtures/windows-upgrade-baseline.json');

async function unpack(build, directory) {
  const sevenZip = require.resolve('electron-winstaller/vendor/7z-x64.exe');
  const { meta, setup, runtime } = build;
  const work = path.join(directory, meta.version);
  const dest = path.join(work, 'runtime');
  fs.mkdirSync(work);
  execFileSync(sevenZip, ['e', setup, '$PLUGINSDIR\\app-64.7z', `-o${work}`, '-y'], { windowsHide: true });
  execFileSync(sevenZip, ['x', path.join(work, 'app-64.7z'), `-o${dest}`, '-y'], { windowsHide: true });
  const files = await hashRuntime(dest);
  if (!isDeepStrictEqual(files, runtime)) throw new Error(`NSIS payload differs from win-unpacked: ${meta.version}`);
  console.log('MICA_NSIS_PAYLOAD_OK', `version=${meta.version} files=${files.length} sha256=${meta.sha256}`);
  return path.join(dest, 'Mica.exe');
}

async function main() {
  if (process.platform !== 'win32' || process.arch !== 'x64' || process.argv.length !== 4) {
    throw new Error('Windows x64: node scripts/test-windows-payload.cjs <old build-manifest.json> <candidate build-manifest.json>');
  }
  const old = await readBuild(process.argv[2], baseline.version);
  const candidate = await readBuild(process.argv[3], baseline.targetVersion);
  const root = fs.realpathSync(path.join(__dirname, '..', 'release'));
  const temp = fs.mkdtempSync(path.join(root, 'payload-test-'));
  try {
    const seed = await unpack(old, temp);
    const exe = await unpack(candidate, temp);
    execFileSync(process.execPath, [path.join(__dirname, 'cold-start-verify.cjs'), `--seed-exe=${seed}`, `--exe=${exe}`,
      `--version=${candidate.meta.version}`], { windowsHide: true, stdio: 'inherit' });
    console.log('MICA_PAYLOAD_COLD_OK rounds=2 installed=false');
  } finally {
    const resolved = fs.realpathSync(temp);
    if (resolved !== temp || path.dirname(resolved) !== root || !/^payload-test-[a-z0-9]{6}$/i.test(path.basename(temp))) {
      throw new Error('Unexpected extraction path; cleanup refused');
    }
    fs.rmSync(resolved, { recursive: true, maxRetries: 5, retryDelay: 300 });
  }
}

main().catch(error => { console.error(error.message); process.exitCode = 1; });
