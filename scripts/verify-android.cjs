const fs = require("node:fs");
const path = require("node:path");
const cp = require("node:child_process");
const crypto = require("node:crypto");
const root = path.resolve(__dirname, "..");
function tools(sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || (process.env.LOCALAPPDATA && path.join(process.env.LOCALAPPDATA, "Android/Sdk"))) {
  if (!sdk) throw new Error("Set ANDROID_HOME to the Android SDK directory.");
  const directory = path.join(sdk, "build-tools/36.0.0");
  const aapt = path.join(directory, process.platform === "win32" ? "aapt.exe" : "aapt");
  const signer = path.join(directory, "lib/apksigner.jar");
  if (!fs.existsSync(aapt) || !fs.existsSync(signer)) throw new Error("Android build-tools 36.0.0 are required for independent verification.");
  return { aapt, signer };
}
function run(command, args) {
  const result = cp.spawnSync(command, args, { encoding: "utf8", windowsHide: true, maxBuffer: 4 * 1024 * 1024 });
  if (result.error || result.status !== 0) throw new Error("Android package verification tool failed; no package has been approved.");
  return result.stdout;
}
function parseVerification(badging, signatures, expected, development = false, legacySignatures = null) {
  const metadata = /package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'/.exec(badging);
  if (!metadata) throw new Error("APK package metadata is missing.");
  if (metadata[1] !== (development ? "cn.czzu.mica.dev" : "cn.czzu.mica")) throw new Error("Unexpected Android application identity.");
  if (metadata[2] !== String(expected.versionCode) || metadata[3] !== expected.version + (development ? "-dev" : "")) throw new Error("APK version does not match the paired source version.");
  const debuggable = /^application-debuggable\s*$/m.test(badging);
  if (debuggable !== development) throw new Error("APK debuggable flag does not match its intended channel.");
  // apksigner only reports schemes exercised by the requested platform range.
  // API 28+ chooses v3 when present; verify v2 separately using API 24–27.
  const v2Report = legacySignatures === null ? signatures : legacySignatures;
  if (!/Verified using v2 scheme[^\r\n]*:\s*true/.test(v2Report)) throw new Error("APK Signature Scheme v2 verification did not succeed.");
  if (!development && !/Verified using v3 scheme[^\r\n]*:\s*true/.test(signatures)) throw new Error("Release APK Signature Scheme v3 verification did not succeed.");
  const certs = [...signatures.matchAll(/Signer #(\d+) certificate SHA-256 digest:\s*([a-fA-F0-9:]+)/g)];
  if (certs.length !== 1 || certs[0][1] !== "1") throw new Error("APK must have exactly one verified signer.");
  const certificateSha256 = certs[0][2].replaceAll(":", "").toLowerCase();
  if (!/^[a-f0-9]{64}$/.test(certificateSha256)) throw new Error("Invalid signer certificate digest.");
  if (!development && certificateSha256 !== expected.certificateSha256) throw new Error("APK signer does not match the persistent public release identity.");
  if (legacySignatures !== null) {
    const legacyCerts = [...legacySignatures.matchAll(/Signer #(\d+) certificate SHA-256 digest:\s*([a-fA-F0-9:]+)/g)];
    if (legacyCerts.length !== 1 || legacyCerts[0][1] !== "1" || legacyCerts[0][2].replaceAll(":", "").toLowerCase() !== certificateSha256)
      throw new Error("APK v2 and v3 verification must identify the same single persistent signer.");
  }
  return { package: metadata[1], version: metadata[3], versionCode: Number(metadata[2]), debuggable, certificateSha256, v2Verified: true, v3Verified: !development, channel: development ? "development" : "release-signed-preview" };
}
async function checkWebAssets(entries, expected) {
  const remaining = new Map(expected);
  if (!remaining.has('assets/web/index.html')) throw new Error('Build the shared UI first.');
  for (const entry of entries) {
    if (entry.type === 'Directory' || !entry.path.startsWith('assets/web/')) continue;
    const bytes = remaining.get(entry.path);
    if (!bytes) throw new Error(`Unexpected or duplicate APK web asset: ${entry.path}`);
    if (entry.uncompressedSize !== bytes.length || !bytes.equals(await entry.buffer())) {
      throw new Error(`APK web asset differs from the current build: ${entry.path}`);
    }
    remaining.delete(entry.path);
  }
  if (remaining.size) throw new Error(`Missing APK web asset: ${remaining.keys().next().value}`);
  return expected.size;
}
async function checkTranslationAsset(entries, expected, name = 'translation-page.js') {
  const matches = entries.filter(entry => entry.path === 'assets/' + name);
  if (matches.length !== 1 || matches[0].uncompressedSize !== expected.length || !expected.equals(await matches[0].buffer()))
    throw new Error('APK bundled script is missing, duplicated or different from the current source: ' + name);
  return true;
}

async function verify(apk, development = false) {
  apk = path.resolve(apk);
  const { aapt, signer } = tools();
  const { validateReleaseInputs } = require("./verify-release.cjs");
  const expected = validateReleaseInputs(JSON.parse(fs.readFileSync(path.join(root, "package.json"), "utf8")), fs.readFileSync(path.join(root, "android/app/build.gradle"), "utf8"));
  if (!development) expected.certificateSha256 = fs.readFileSync(path.join(root, "resources/android-release-certificate.sha256"), "utf8").trim().split(/\s+/)[0];
  const badging = run(aapt, ["dump", "badging", apk]);
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", process.platform === "win32" ? "java.exe" : "java") : "java";
  const signatures = run(java, ["-jar", signer, "verify", "--verbose", "--print-certs", apk]);
  const legacySignatures = development ? null : run(java, ["-jar", signer, "verify", "--verbose", "--print-certs", "--min-sdk-version", "24", "--max-sdk-version", "27", apk]);
  const result = parseVerification(badging, signatures, expected, development, legacySignatures);
  const dist = path.join(root, 'dist');
  const assets = new Map();
  for (const name of fs.readdirSync(dist, { recursive: true })) {
    const file = path.join(dist, name);
    if (fs.statSync(file).isFile()) assets.set('assets/web/' + name.split(path.sep).join('/'), fs.readFileSync(file));
  }
  assets.set('assets/web/THIRD_PARTY_NOTICES.txt', fs.readFileSync(path.join(root, 'THIRD_PARTY_NOTICES.md')));
  for (const component of ['commons-csv', 'commons-io', 'commons-codec']) {
    for (const notice of ['LICENSE.txt', 'NOTICE.txt']) {
      const name = `${component}-${notice}`;
      assets.set('assets/web/licenses/' + name, fs.readFileSync(path.join(root, 'resources/licenses', name)));
    }
  }
  const archive = await require('unzipper').Open.file(apk);
  const decoders = archive.files.filter(entry => entry.path === 'lib/arm64-v8a/libsubscription.so');
  const decoder = fs.readFileSync(path.join(root, 'android/app/src/main/jniLibs/arm64-v8a/libsubscription.so'));
  if (decoders.length !== 1 || decoders[0].uncompressedSize !== decoder.length || !decoder.equals(await decoders[0].buffer())) {
    throw new Error('APK subscription decoder missing or different from the current build.');
  }
  result.webAssetsVerified = await checkWebAssets(archive.files, assets);
  result.translationAssetVerified = await checkTranslationAsset(archive.files, fs.readFileSync(path.join(root, 'shared/translation-page.js')));
  result.credentialMonitorAssetVerified = await checkTranslationAsset(archive.files, fs.readFileSync(path.join(root, 'shared/credential-monitor.js')), 'credential-monitor.js');
  result.credentialFormAssetVerified = await checkTranslationAsset(archive.files, fs.readFileSync(path.join(root, 'shared/credential-form.js')), 'credential-form.js');
  result.bytes = fs.statSync(apk).size;
  result.sha256 = crypto.createHash("sha256").update(fs.readFileSync(apk)).digest("hex");
  return result;
}
if (require.main === module) {
  const apk = process.argv[2];
  if (!apk) {
    console.error("Usage: node scripts/verify-android.cjs <APK> [--debug]");
    process.exitCode = 1;
  } else verify(apk, process.argv.includes("--debug"))
    .then(result => console.log("ANDROID_APK_VERIFIED", JSON.stringify(result)))
    .catch(error => { console.error(error.message); process.exitCode = 1; });
}
module.exports = { parseVerification, checkWebAssets, checkTranslationAsset, verify, tools };
