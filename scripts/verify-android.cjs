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
function verify(apk, development = false) {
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
  result.bytes = fs.statSync(apk).size;
  result.sha256 = crypto.createHash("sha256").update(fs.readFileSync(apk)).digest("hex");
  return result;
}
if (require.main === module) {
  try {
    const apk = process.argv[2];
    if (!apk) throw new Error("Usage: node scripts/verify-android.cjs <APK> [--debug]");
    console.log("ANDROID_APK_VERIFIED", JSON.stringify(verify(apk, process.argv.includes("--debug"))));
  } catch (error) { console.error(error.message); process.exitCode = 1; }
}
module.exports = { parseVerification, verify, tools };
