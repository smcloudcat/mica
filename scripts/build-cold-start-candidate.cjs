// Builds an isolated 0.8.2 cold-start candidate for acceptance without modifying the installed app.
// Patches only the initial snapshot revision triples from b908c69 in the 0.8.2 renderer bundle
// and repacks the ASAR with regenerated integrity hashes.
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const asar = require('@electron/asar');
const disk = require('@electron/asar/lib/disk');

const sourceAsarArg = process.argv.find(arg => arg.startsWith('--asar='));
const sourceExeArg = process.argv.find(arg => arg.startsWith('--exe='));
const candidateDirArg = process.argv.find(arg => arg.startsWith('--out='));
const sourceExe = sourceExeArg ? sourceExeArg.slice('--exe='.length) : null;
const output = candidateDirArg?.slice('--out='.length);
const candidateDir = output && path.resolve(output);
const sourceAsar = sourceAsarArg
  ? sourceAsarArg.slice('--asar='.length)
  : sourceExe && path.join(path.dirname(path.resolve(sourceExe)), 'resources', 'app.asar');
if (!sourceAsar || !candidateDir)
  throw new Error('Usage: node scripts/build-cold-start-candidate.cjs --asar=<source-app.asar>|--exe=<source-Mica.exe> --out=<candidate-dir>');
const sourceAppDir = sourceExe ? path.dirname(path.resolve(sourceExe)) : path.dirname(path.dirname(path.resolve(sourceAsar)));
assert.ok(fs.existsSync(sourceAsar), 'Source app.asar not found');
assert.ok(!fs.existsSync(candidateDir), 'Output must be a new directory');
const parent = fs.realpathSync(path.dirname(candidateDir));
const relative = path.relative(fs.realpathSync(sourceAppDir), parent);
assert.ok(path.isAbsolute(relative) || relative === '..' || relative.startsWith('..' + path.sep), 'Refusing to write inside the source installation');
assert.ok(fs.existsSync(path.join(sourceAppDir, 'Mica.exe')), 'Source Mica.exe not found');

const scratch = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-cold-start-build-'));
const scratchRoot = path.join(scratch, 'payload');
(async () => {
try {
  const candidateAsar = path.join(scratch, 'app.asar');
  const sourceFs = disk.readFilesystemSync(sourceAsar);
  const entry = sourceFs.header.files.dist.files.assets.files['index-DawamSMC.js'];
  assert.ok(entry, 'Expected release 0.8.2 renderer bundle in asar header');
  const bundle = disk.readFileSync(sourceFs, 'dist/assets/index-DawamSMC.js', entry).toString('utf8');
  const from = 'bookmarkRevision:0,historyRevision:0,searchQueryRevision:0';
  const to = 'bookmarkRevision:-1,historyRevision:-1,searchQueryRevision:-1';
  // The released bundle contains two initial placeholder snapshots: previewState and the main app initial state.
  assert.equal(bundle.split(from).length, 3, 'Expected exactly two initial revision triples');
  const patched = Buffer.from(bundle.replaceAll(from, to), 'utf8');

  // Repack via @electron/asar so the renderer bundle's ASAR integrity hashes stay consistent.
  asar.extractAll(sourceAsar, scratchRoot);
  fs.writeFileSync(path.join(scratchRoot, 'dist', 'assets', 'index-DawamSMC.js'), patched);
  await asar.createPackage(scratchRoot, candidateAsar);

  const newHash = crypto.createHash('sha256').update(patched).digest('hex');
  const checkFs = disk.readFilesystemSync(candidateAsar);
  const checkEntry = checkFs.header.files.dist.files.assets.files['index-DawamSMC.js'];
  const checkBundle = disk.readFileSync(checkFs, 'dist/assets/index-DawamSMC.js', checkEntry).toString('utf8');
  assert.equal(checkBundle.split(to).length, 3, 'Patched sentinels missing from candidate asar');
  assert.equal(checkBundle.split(from).length, 1, 'Old sentinels still present in candidate asar');
  assert.equal(checkEntry.integrity.hash, newHash, 'Integrity hash missing from candidate asar');
  assert.equal(checkEntry.size, patched.length, 'Candidate bundle size differs from patched payload');

  fs.mkdirSync(candidateDir);
  fs.cpSync(sourceAppDir, candidateDir, { recursive: true });
  fs.copyFileSync(candidateAsar, path.join(candidateDir, 'resources', 'app.asar'));
  const candidateExe = path.join(candidateDir, 'Mica.exe');
  assert.ok(fs.existsSync(candidateExe), 'Candidate Mica.exe missing');
  console.log('COLD_START_CANDIDATE_OK', candidateExe,
    'asarSha256=' + crypto.createHash('sha256').update(fs.readFileSync(path.join(candidateDir, 'resources', 'app.asar'))).digest('hex'));
} finally {
  const resolved = fs.realpathSync(scratch);
  if (path.dirname(resolved) === fs.realpathSync(os.tmpdir()) && path.basename(resolved) === path.basename(scratch))
    fs.rmSync(resolved, { recursive: true, force: true });
}
})().catch(error => {
  console.error('COLD_START_CANDIDATE_FAILED', error?.stack || error);
  process.exitCode = 1;
});
