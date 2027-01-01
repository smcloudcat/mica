const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const root = path.resolve(__dirname, '..');

function buildDecoder(target) {
  const android = target === 'android';
  if (!android && target !== 'windows' && target !== 'host') throw new Error('Unknown subscription decoder target');
  const windows = target === 'windows' || (target === 'host' && process.platform === 'win32');
  const output = path.join(root, android ? 'android/app/src/main/jniLibs/arm64-v8a/libsubscription.so'
    : windows ? 'resources/mihomo/windows/subscription.exe' : 'resources/mihomo/host/subscription');
  const env = { ...process.env, CGO_ENABLED: '0' };
  if (windows || android) Object.assign(env, { GOOS: android ? 'android' : 'windows', GOARCH: android ? 'arm64' : 'amd64' });
  fs.mkdirSync(path.dirname(output), {recursive: true});
  execFileSync('go', ['build', '-mod=readonly', '-trimpath', '-buildvcs=false', '-ldflags=-s -w', '-o', output, '.'], {
    cwd: path.join(root, 'native/subscription'), env, stdio: 'inherit', windowsHide: true,
  });
  return output;
}

if (require.main === module) console.log('MICA_DECODER_BUILT', buildDecoder(process.argv[2] || 'host'));
module.exports = { buildDecoder };
