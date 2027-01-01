const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { commandLineUrls } = require('../desktop/external-links.cjs');

test('browser launches accept only standalone HTTP(S) URLs, including local web sites', () => {
  assert.deepEqual(commandLineUrls(['Mica.exe', '--', 'https://EXAMPLE.com:443/a?x=1#b', 'http://localhost:8080/']),
    ['https://example.com/a?x=1#b', 'http://localhost:8080/']);
  assert.deepEqual(commandLineUrls(['Mica.exe', 'http://192.168.1.1/', 'https://example.com/a%20b']),
    ['http://192.168.1.1/', 'https://example.com/a%20b']);
});

test('browser launches never interpret files, switches, credentials or privileged URLs', () => {
  const bad = [null, {}, 'file:///C:/private.html', 'C:\\private.html', 'javascript:alert(1)', 'mica://newtab',
    'intent://example.com', '--proxy-server=https://example.com', 'https://user:pass@example.com/',
    'https://example.com/a b', 'https://example.com/\nb', 'https://example.com/\\other',
    'https://appassets.androidplatform.net/assets/web/index.html', 'https://sub.appassets.androidplatform.net./',
    'https://', 'https://example.com:65536/', 'https://example.com/' + 'x'.repeat(8192)];
  assert.deepEqual(commandLineUrls(['Mica.exe', ...bad]), []);
  assert.deepEqual(commandLineUrls(null), []);
});

test('browser launch batches have fixed work and tab bounds', () => {
  assert.equal(commandLineUrls(['Mica.exe', ...Array(1000).fill('https://example.com/')]).length, 16);
  assert.deepEqual(commandLineUrls(['Mica.exe', ...Array(128).fill('--ignored'), 'https://example.com/']), []);
});

test('Windows installation advertises supported protocols without rewriting default choices', () => {
  const installer = fs.readFileSync(path.join(__dirname, '../build/installer.nsh'), 'utf8');
  assert.match(installer, /WriteRegStr SHELL_CONTEXT "Software\\RegisteredApplications" "Mica"/);
  for (const scheme of ['http', 'https'])
    assert.ok(installer.includes(`Capabilities\\URLAssociations" "${scheme}" "Mica.Url"`));
  assert.ok(installer.includes('$\\"$INSTDIR\\${APP_EXECUTABLE_FILENAME}$\\" -- $\\"%1$\\"'));
  assert.doesNotMatch(installer, /WriteReg\w+[^\r\n]*UserChoice|FileAssociations/);
  assert.match(installer, /DeleteRegValue SHELL_CONTEXT "Software\\RegisteredApplications" "Mica"/);
});

test('Android browser entry handles both warm and cold launches without replaying a recreation', () => {
  const manifest = fs.readFileSync(path.join(__dirname, '../android/app/src/main/AndroidManifest.xml'), 'utf8');
  const main = fs.readFileSync(path.join(__dirname, '../android/app/src/main/java/cn/czzu/mica/MainActivity.java'), 'utf8');
  for (const value of ['android.intent.action.VIEW', 'android.intent.category.DEFAULT', 'android.intent.category.BROWSABLE'])
    assert.ok(manifest.includes(`android:name="${value}"`));
  for (const scheme of ['http', 'https']) assert.ok(manifest.includes(`android:scheme="${scheme}"`));
  assert.match(main, /if \(saved == null\) openBrowserIntent\(getIntent\(\)\)/);
  assert.match(main, /onNewIntent\(Intent intent\)[\s\S]*?super\.onNewIntent\(intent\)[\s\S]*?openBrowserIntent\(intent\)/);
  assert.match(main, /navigate\(newTab\(false\), url\)/);
});
