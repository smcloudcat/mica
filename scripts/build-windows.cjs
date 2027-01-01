const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const root = path.resolve(__dirname, "..");

function createOutputDirectory(releaseRoot = path.join(root, "release")) {
  // Never clean or reuse an earlier output directory. Failed builds remain inspectable.
  fs.mkdirSync(releaseRoot, { recursive: true });
  return fs.mkdtempSync(path.join(releaseRoot, "windows-"));
}

async function digest(file, algorithm = "sha256") {
  const hash = crypto.createHash(algorithm);
  for await (const chunk of fs.createReadStream(file)) hash.update(chunk);
  return hash.digest("hex");
}

async function main() {
  if (process.platform !== "win32")
    throw new Error("Build Windows installer on a Windows host.");
  const { build, Platform, Arch } = require("electron-builder");
  const { verifyAndSync } = require("./verify-build-inputs.cjs");
  const inputs = verifyAndSync();
  const { parseBuildInfo } = require('../shared/build-info.cjs');
  const { sourceDigest } = require('./build-identity.cjs');
  const identity = parseBuildInfo(JSON.parse(fs.readFileSync(path.join(root, 'dist/build-info.json'), 'utf8')),
    require('../package.json').version);
  if (!identity || identity.sourceSha256 !== sourceDigest(root))
    throw new Error('Build identity is missing or stale. Rebuild the shared UI.');
  const output = createOutputDirectory();
  console.log("WINDOWS_BUILD_DIRECTORY", output);
  process.env.CSC_IDENTITY_AUTO_DISCOVERY = "false";
  const result = await build({
    projectDir: root,
    targets: Platform.WINDOWS.createTarget("nsis", Arch.x64),
    publish: "never",
    config: {
      electronDist: inputs.electronDist,
      directories: { output },
    },
  });
  const installer = result.find((file) => /-Windows-x64-Setup\.exe$/i.test(file));
  if (!installer || fs.statSync(installer).size < 30000000)
    throw new Error("Installer missing or unexpectedly small; build not verified.");
  if (!fs.existsSync(path.join(output, "win-unpacked", "Mica.exe")))
    throw new Error("Packaged Mica executable missing.");
  if (await digest(path.join(output, 'win-unpacked/resources/mihomo/subscription.exe')) !==
      await digest(path.join(root, 'resources/mihomo/windows/subscription.exe')))
    throw new Error('Packaged subscription decoder differs from the current build.');
  const sha256 = await digest(installer);
  const md5 = await digest(installer, "md5");
  fs.writeFileSync(`${installer}.sha256`, `${sha256}  ${path.basename(installer)}\n`);
  for (const [source, name] of [
    [path.join(root, "LICENSE"), "LICENSE-Mica.txt"],
    [path.join(root, "resources/licenses/mihomo-LICENSE.txt"), "LICENSE-mihomo.txt"],
    [path.join(root, "resources/licenses/mihomo-NOTICE.txt"), "NOTICE-mihomo.txt"],
    [path.join(root, "THIRD_PARTY_NOTICES.md"), "THIRD_PARTY_NOTICES.md"],
    [inputs.source.file, path.basename(inputs.source.file)],
    [`${inputs.source.file}.sha256`, `${path.basename(inputs.source.file)}.sha256`],
  ]) fs.copyFileSync(source, path.join(output, name));
  const manifest = {
    version: require("../package.json").version,
    platform: "windows-x64",
    signed: false,
    output: path.relative(root, output).replaceAll("\\", "/"),
    installer: path.relative(root, installer).replaceAll("\\", "/"),
    bytes: fs.statSync(installer).size,
    sha256,
    md5,
    sourceSha256: inputs.source.sha256,
    build: identity,
    builtAt: new Date().toISOString(),
  };
  fs.writeFileSync(path.join(output, "build-manifest.json"), JSON.stringify(manifest, null, 2));
  fs.writeFileSync(path.join(root, "release/windows-build.json"), JSON.stringify(manifest, null, 2));
  if (process.env.GITHUB_OUTPUT)
    fs.appendFileSync(process.env.GITHUB_OUTPUT, `directory=${manifest.output}\n`);
  console.log("WINDOWS_INSTALLER_BUILT", JSON.stringify(manifest));
  return manifest;
}

if (require.main === module) main().catch((error) => {
  console.error(error.stack || error.message);
  process.exitCode = 1;
});
module.exports = { createOutputDirectory, digest, main };
