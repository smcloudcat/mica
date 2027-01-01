const fs = require('node:fs');
const path = require('node:path');
const root = path.resolve(__dirname, '..');
const dist = path.join(root, 'dist');
const assets = path.join(root, 'android/app/src/main/assets');
const target = path.join(assets, 'web');
if (!fs.existsSync(path.join(dist, 'index.html'))) throw new Error('dist/index.html 不存在，请先运行 npm run build');
require('./build-subscription.cjs').buildDecoder('android');
for (const file of ['android/settings.gradle', 'android/build.gradle', 'android/app/build.gradle',
  'android/app/src/main/AndroidManifest.xml', 'shared/reader.js', 'shared/translation-page.js', 'shared/video.js', 'shared/userscript-runtime.js', 'shared/credential-form.js', 'shared/credential-monitor.js', 'THIRD_PARTY_NOTICES.md']) {
  if (!fs.existsSync(path.join(root, file))) throw new Error(`Android 平台工程缺失：${file}`);
}
fs.rmSync(target, { recursive: true, force: true });
fs.mkdirSync(target, { recursive: true });
fs.cpSync(dist, target, { recursive: true });
fs.copyFileSync(path.join(root, 'THIRD_PARTY_NOTICES.md'), path.join(target, 'THIRD_PARTY_NOTICES.txt'));
const csvLicenses = path.join(target, 'licenses');
fs.mkdirSync(csvLicenses, { recursive: true });
for (const component of ['commons-csv', 'commons-io', 'commons-codec']) {
  for (const notice of ['LICENSE.txt', 'NOTICE.txt']) {
    const name = `${component}-${notice}`;
    fs.copyFileSync(path.join(root, 'resources/licenses', name), path.join(csvLicenses, name));
  }
}
// Native-only extraction code, never served by the trusted /assets/web/ handler.
for (const file of ['reader.js', 'translation-page.js', 'video.js', 'userscript-runtime.js', 'credential-form.js', 'credential-monitor.js']) fs.copyFileSync(path.join(root, 'shared', file), path.join(assets, file));
process.stdout.write(`Prepared ${target}\n`);
