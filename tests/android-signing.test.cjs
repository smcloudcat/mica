const test = require("node:test");
const assert = require("node:assert/strict");
const { parseVerification, checkWebAssets } = require("../scripts/verify-android.cjs");
const digest = "ab".repeat(32);
const expected = { version: "0.2.0", versionCode: 2, certificateSha256: digest };
function badge(dev = false) { return `package: name='cn.czzu.mica${dev ? ".dev" : ""}' versionCode='2' versionName='0.2.0${dev ? "-dev" : ""}'\n${dev ? "application-debuggable\n" : ""}`; }
function signatures(cert = digest) { return `Verified using v2 scheme (APK Signature Scheme v2): true\nVerified using v3 scheme (APK Signature Scheme v3): true\nSigner #1 certificate SHA-256 digest: ${cert}\n`; }
test("release APK verification requires paired identity, nondebuggable build and persistent signer", () => {
  const result = parseVerification(badge(), signatures(), expected);
  assert.equal(result.package, "cn.czzu.mica");
  assert.equal(result.debuggable, false);
  assert.equal(result.certificateSha256, digest);
  for (const invalid of [badge(true), badge().replace("versionCode='2'", "versionCode='1'"), badge().replace("0.2.0", "0.1.0"), badge() + "application-debuggable\n"])
    assert.throws(() => parseVerification(invalid, signatures(), expected));
  assert.throws(() => parseVerification(badge(), signatures("cd".repeat(32)), expected));
  assert.throws(() => parseVerification(badge(), signatures().replace("v2): true", "v2): false"), expected));
  assert.throws(() => parseVerification(badge(), signatures().replace("v3): true", "v3): false"), expected));
  assert.throws(() => parseVerification(badge(), signatures() + `Signer #2 certificate SHA-256 digest: ${digest}\n`, expected));
});
test("independent platform ranges verify both schemes with the same persistent signer", () => {
  const modern = signatures().replace("v2): true", "v2): false");
  const legacy = signatures().replace("v3): true", "v3): false");
  const result = parseVerification(badge(), modern, expected, false, legacy);
  assert.equal(result.v2Verified, true);
  assert.equal(result.v3Verified, true);
  assert.throws(() => parseVerification(badge(), modern, expected, false));
  assert.throws(() => parseVerification(badge(), modern, expected, false, legacy.replace(digest, "cd".repeat(32))));
  assert.throws(() => parseVerification(badge(), modern, expected, false, legacy.replace("v2): true", "v2): false")));
  assert.throws(() => parseVerification(badge(), modern, expected, false, legacy + `Signer #2 certificate SHA-256 digest: ${digest}\n`));
});
test("development package is explicitly separate and never passes release verification", () => {
  const result = parseVerification(badge(true), signatures(), expected, true);
  assert.equal(result.channel, "development");
  assert.equal(result.debuggable, true);
  assert.throws(() => parseVerification(badge(), signatures(), expected, true));
  assert.throws(() => parseVerification(badge(true), signatures(), expected, false));
});
test('APK must contain the exact shared UI, including filenames and bytes', async () => {
  const index = 'assets/web/index.html', js = 'assets/web/assets/index-new.js';
  const expected = new Map([[index, Buffer.from('html')], [js, Buffer.from('new')]]);
  const entry = (path, bytes) => ({ path, uncompressedSize: bytes.length, buffer: async () => Buffer.from(bytes) });
  const files = [entry('classes.dex', 'native'), entry(index, 'html'), entry(js, 'new')];
  assert.equal(await checkWebAssets(files, expected), 2);
  await assert.rejects(checkWebAssets(files.slice(0, 2), expected), /Missing/);
  await assert.rejects(checkWebAssets([...files, files[2]], expected), /duplicate/);
  await assert.rejects(checkWebAssets([...files, entry('assets/web/assets/old.js', 'old')], expected), /Unexpected/);
  await assert.rejects(checkWebAssets([entry(js, 'old'), files[1]], expected), /differs/);
  await assert.rejects(checkWebAssets([], new Map()), /Build the shared UI/);
  const license='assets/web/licenses/commons-csv-LICENSE.txt';
  const licensed=new Map([...expected,[license,Buffer.from('license fixture')]]);
  assert.equal(await checkWebAssets([...files,entry(license,'license fixture')],licensed),3);
  await assert.rejects(checkWebAssets(files,licensed),/Missing/);
  await assert.rejects(checkWebAssets([...files,entry(license,'altered license')],licensed),/differs/);
});
