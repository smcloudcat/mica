const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { parseBuildInfo } = require('../shared/build-info.cjs');

const INPUTS = ['package.json', 'package-lock.json', 'tsconfig.json', 'vite.config.ts', 'index.html',
  'src', 'desktop', 'shared', 'scripts', 'native/subscription', 'build/installer.nsh',
  'android/app/src/main/java', 'android/app/src/main/AndroidManifest.xml', 'android/app/build.gradle',
  'android/app/proguard-rules.pro', 'android/build.gradle', 'android/settings.gradle'];
const OMIT = new Set(['node_modules', '.git', '.gradle', 'build', 'bin', 'vendor']);
const SOURCE = /\.(?:[cm]?js|tsx?|jsx|css|html|json|java|xml|gradle|pro|go|mod|sum|nsh|txt)$/i;

function sourceDigest(root, inputs = INPUTS) {
  const files = [];
  function visit(relative) {
    const file = path.join(root, relative);
    const stat = fs.lstatSync(file);
    if (stat.isSymbolicLink()) throw new Error('Linked build input refused');
    if (stat.isDirectory()) {
      for (const name of fs.readdirSync(file).sort()) if (!OMIT.has(name)) visit(path.join(relative, name));
    } else if (stat.isFile() && SOURCE.test(relative)) files.push(relative);
  }
  for (const input of inputs) visit(input);
  const hash = crypto.createHash('sha256');
  for (const relative of [...new Set(files)].sort()) {
    const bytes = fs.readFileSync(path.join(root, relative));
    hash.update(relative.replaceAll('\\', '/') + '\0' + bytes.length + '\0');
    hash.update(bytes);
  }
  return hash.digest('hex');
}

function createIdentity({ root = path.resolve(__dirname, '..'), channel = process.env.MICA_BUILD_CHANNEL || 'local',
  now = new Date(), nonce = crypto.randomBytes(6).toString('hex') } = {}) {
  if (!['local', 'dev', 'stable'].includes(channel)) throw new Error('Invalid build channel');
  if (!/^[a-f0-9]{12}$/.test(nonce)) throw new Error('Invalid build nonce');
  const version = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8')).version;
  const sourceSha256 = sourceDigest(root);
  const builtAt = now.toISOString();
  const stamp = builtAt.replace(/[-:]/g, '').replace(/\.\d{3}Z$/, 'Z');
  const identity = { schemaVersion: 1, version, builtAt, sourceSha256, channel,
    id: `${stamp}-${sourceSha256.slice(0, 12)}-${nonce}` };
  if (!parseBuildInfo(identity, version)) throw new Error('Invalid generated build identity');
  return identity;
}

module.exports = { createIdentity, sourceDigest };
