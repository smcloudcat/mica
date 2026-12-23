const fs = require("node:fs");
const path = require("node:path");
const { compareVersions } = require("../shared/core.cjs");
const root = path.resolve(__dirname, "..");

function validateReleaseInputs(pkg, gradle, ref = "") {
  const version = pkg.version;
  if (typeof version !== "string" || !/^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/.test(version))
    throw new Error("package.json must contain a stable semantic base version.");
  compareVersions(version, version);
  const androidVersion = /\bversionName\s+['"]([^'"]+)['"]/.exec(gradle)?.[1];
  const versionCode = Number(/\bversionCode\s+(\d+)/.exec(gradle)?.[1]);
  if (androidVersion !== version)
    throw new Error(`Android version ${androidVersion} differs from package.json ${version}.`);
  if (!Number.isSafeInteger(versionCode) || versionCode < 1 || versionCode > 2100000000)
    throw new Error("Android versionCode must be a positive Play-compatible integer.");
  if (!/applicationIdSuffix\s+['"]\.dev['"]/.test(gradle) || !/versionNameSuffix\s+['"]-dev['"]/.test(gradle))
    throw new Error("Development APK must retain its separate .dev identity and -dev version.");
  if (ref.startsWith("refs/tags/") && ref !== `refs/tags/v${version}`)
    throw new Error(`Release tag ${ref} does not match application version v${version}.`);
  return { version, versionCode, androidArtifact: `Mica-${version}-dev-Android-arm64.apk`, androidReleaseArtifact: `Mica-${version}-Android-arm64.apk` };
}

function main() {
  const result = validateReleaseInputs(
    JSON.parse(fs.readFileSync(path.join(root, "package.json"), "utf8")),
    fs.readFileSync(path.join(root, "android/app/build.gradle"), "utf8"),
    process.env.GITHUB_REF || "",
  );
  if (process.env.GITHUB_OUTPUT)
    fs.appendFileSync(process.env.GITHUB_OUTPUT, `version=${result.version}\nandroid_artifact=${result.androidArtifact}\nandroid_release_artifact=${result.androidReleaseArtifact}\n`);
  console.log("RELEASE_INPUTS_OK", JSON.stringify(result));
  return result;
}
if (require.main === module) {
  try { main(); } catch (error) { console.error(error.message); process.exitCode = 1; }
}
module.exports = { validateReleaseInputs, main };
