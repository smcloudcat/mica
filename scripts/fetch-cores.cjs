const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const crypto = require("node:crypto");
const zlib = require("node:zlib");

const root = path.resolve(__dirname, "..");
const MIHOMO_VERSION = "1.19.35";
const MIHOMO_COMMIT = "af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0";
const targets = {
  windows: {
    name: `mihomo-windows-amd64-compatible-v${MIHOMO_VERSION}.zip`,
    archiveSha256: "ef7dd4dfd66a3c0f89325b6a69a946ca0962f5419c2e35df70d64647cde5dc6a",
    binarySha256: "c9fd94ddd922bbf0151d046f3b3db4f4be02da9f8bfc32cf288acde0cd507f27",
    destination: "resources/mihomo/windows/mihomo.exe",
  },
  android: {
    name: `mihomo-android-arm64-v8-v${MIHOMO_VERSION}.gz`,
    archiveSha256: "e4392f29e9f9858772570c5bac5e5e21d64e8cd7794759c2fdffad17a3201824",
    binarySha256: "e46bfa99847ccfd88e68cd5b3afc522d90b132fd7b699ea92f4527ef13f86a79",
    destination: "android/app/src/main/jniLibs/arm64-v8a/libmihomo.so",
  },
};
const sourceName = `mihomo-v${MIHOMO_VERSION}-SOURCE.tar.gz`;
const sourceFile = path.join(root, "release", sourceName);
const noticeFile = path.join(root, "resources/licenses/mihomo-NOTICE.txt");
const licenseFile = path.join(root, "resources/licenses/mihomo-LICENSE.txt");
const sha256 = (data) => crypto.createHash("sha256").update(data).digest("hex");

function checkedWrite(file, data) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const tmp = `${file}.${process.pid}.tmp`;
  fs.writeFileSync(tmp, data);
  fs.renameSync(tmp, file);
}

function githubHeaders(binary = false) {
  const headers = {
    "User-Agent": "Mica-reproducible-build",
    Accept: binary ? "application/octet-stream" : "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
  };
  if (process.env.GH_TOKEN || process.env.GITHUB_TOKEN)
    headers.Authorization = `Bearer ${process.env.GH_TOKEN || process.env.GITHUB_TOKEN}`;
  return headers;
}

async function request(url, binary = false) {
  const response = await fetch(url, {
    headers: githubHeaders(binary && url.includes('/releases/assets/')),
    signal: AbortSignal.timeout(binary ? 240000 : 45000),
    redirect: "follow",
  });
  if (!response.ok) throw new Error(`GitHub HTTP ${response.status}: ${url}`);
  if (!binary) return response.json();
  const buffer = Buffer.from(await response.arrayBuffer());
  if (!buffer.length || buffer.length > 200 * 1024 * 1024)
    throw new Error(`Unexpected download size: ${url}`);
  return buffer;
}

// Extract only the expected executable, never arbitrary ZIP entry paths.
function windowsExecutable(zip) {
  let end = zip.length - 22;
  const lower = Math.max(0, zip.length - 65557);
  while (end >= lower && zip.readUInt32LE(end) !== 0x06054b50) end--;
  if (end < lower) throw new Error("Invalid mihomo ZIP central directory");
  const count = zip.readUInt16LE(end + 10);
  let offset = zip.readUInt32LE(end + 16);
  for (let index = 0; index < count; index++) {
    if (offset + 46 > zip.length || zip.readUInt32LE(offset) !== 0x02014b50)
      throw new Error("Invalid mihomo ZIP entry");
    const flags = zip.readUInt16LE(offset + 8);
    const method = zip.readUInt16LE(offset + 10);
    const size = zip.readUInt32LE(offset + 20);
    const outputSize = zip.readUInt32LE(offset + 24);
    const nameLength = zip.readUInt16LE(offset + 28);
    const extraLength = zip.readUInt16LE(offset + 30);
    const commentLength = zip.readUInt16LE(offset + 32);
    const local = zip.readUInt32LE(offset + 42);
    const name = zip.subarray(offset + 46, offset + 46 + nameLength).toString("utf8");
    offset += 46 + nameLength + extraLength + commentLength;
    if (!/^(?:.*\/)?(?:mihomo-windows-amd64-compatible|mihomo)\.exe$/.test(name)) continue;
    if (flags & 1 || outputSize > 150 * 1024 * 1024 || local + 30 > zip.length || zip.readUInt32LE(local) !== 0x04034b50)
      throw new Error("Unsupported mihomo ZIP entry");
    const start = local + 30 + zip.readUInt16LE(local + 26) + zip.readUInt16LE(local + 28);
    if (start + size > zip.length) throw new Error("Truncated mihomo ZIP executable");
    const compressed = zip.subarray(start, start + size);
    const binary = method === 0 ? compressed : method === 8 ? zlib.inflateRawSync(compressed, { maxOutputLength: 150 * 1024 * 1024 }) : null;
    if (!binary || binary.length !== outputSize) throw new Error("Invalid mihomo ZIP executable size");
    return binary;
  }
  throw new Error("Windows release archive does not contain the expected mihomo executable");
}

function sourceLicense(archive) {
  const tar = zlib.gunzipSync(archive, { maxOutputLength: 150 * 1024 * 1024 });
  for (let offset = 0; offset + 512 <= tar.length;) {
    const header = tar.subarray(offset, offset + 512);
    if (header.every((byte) => byte === 0)) break;
    const name = header.subarray(0, 100).toString("utf8").replace(/\0.*$/, "");
    const size = Number.parseInt(header.subarray(124, 136).toString("ascii").replace(/\0.*$/, "").trim(), 8);
    if (!Number.isSafeInteger(size) || size < 0 || offset + 512 + size > tar.length)
      throw new Error("Invalid mihomo source TAR entry");
    if (/^[^/]+\/LICENSE$/.test(name)) {
      const license = tar.subarray(offset + 512, offset + 512 + size);
      if (!license.toString("utf8").includes("GNU GENERAL PUBLIC LICENSE"))
        throw new Error("The exact upstream source has no recognizable GPL license");
      return license;
    }
    offset += 512 + Math.ceil(size / 512) * 512;
  }
  throw new Error("The mihomo source archive is missing its root LICENSE");
}

function verifyCoreFile(platform) {
  const target = targets[platform];
  if (!target) throw new Error(`Unknown mihomo platform: ${platform}`);
  const file = path.join(root, target.destination);
  if (!fs.existsSync(file)) throw new Error(`Required mihomo core missing: ${target.destination}. Run npm run cores.`);
  const data = fs.readFileSync(file);
  if (sha256(data) !== target.binarySha256)
    throw new Error(`Bundled ${platform} mihomo does not match pinned v${MIHOMO_VERSION}. Run npm run cores.`);
  if (platform === "windows" && data.subarray(0, 2).toString("ascii") !== "MZ")
    throw new Error("Windows mihomo is not a PE executable");
  if (platform === "android" && (data.subarray(0, 4).toString("hex") !== "7f454c46" || data[4] !== 2 || data.readUInt16LE(18) !== 183))
    throw new Error("Android mihomo is not an ARM64 ELF executable");
  return { file, sha256: target.binarySha256, bytes: data.length };
}

function verifySourceInputs() {
  for (const file of [sourceFile, `${sourceFile}.sha256`, noticeFile, licenseFile])
    if (!fs.existsSync(file)) throw new Error(`Required corresponding-source or GPL notice missing: ${path.relative(root, file)}. Run npm run cores.`);
  const expected = fs.readFileSync(`${sourceFile}.sha256`, "utf8").trim().split(/\s+/)[0];
  const actual = sha256(fs.readFileSync(sourceFile));
  if (!/^[a-f0-9]{64}$/.test(expected) || actual !== expected)
    throw new Error("mihomo corresponding-source archive checksum mismatch. Run npm run cores.");
  if (!fs.readFileSync(noticeFile, "utf8").includes(MIHOMO_COMMIT))
    throw new Error("mihomo corresponding-source provenance does not match the pinned commit");
  if (!fs.readFileSync(licenseFile).equals(sourceLicense(fs.readFileSync(sourceFile))))
    throw new Error("mihomo GPL notice does not match the bundled corresponding source");
  return { file: sourceFile, sha256: actual };
}

async function fetchSource() {
  const commit = await request(`https://api.github.com/repos/MetaCubeX/mihomo/commits/v${MIHOMO_VERSION}`);
  if (commit.sha !== MIHOMO_COMMIT) throw new Error("The upstream mihomo tag moved; stop and review the pinned source revision");
  let archive;
  try { verifySourceInputs(); archive = fs.readFileSync(sourceFile); } catch { /* Fetch a fresh exact-commit source archive below. */ }
  if (!archive) archive = await request(`https://api.github.com/repos/MetaCubeX/mihomo/tarball/${MIHOMO_COMMIT}`, true);
  const license = sourceLicense(archive);
  const digest = sha256(archive);
  checkedWrite(sourceFile, archive);
  checkedWrite(`${sourceFile}.sha256`, `${digest}  ${sourceName}\n`);
  checkedWrite(licenseFile, license);
  checkedWrite(noticeFile, [
    `mihomo v${MIHOMO_VERSION} (MetaCubeX/mihomo)`,
    "License: GPL-3.0-or-later; see mihomo-LICENSE.txt and upstream source notices.",
    `Exact upstream source commit: ${MIHOMO_COMMIT}`,
    `Source: https://github.com/MetaCubeX/mihomo/tree/${MIHOMO_COMMIT}`,
    `Corresponding-source archive distributed alongside the installer/APK: ${sourceName}`,
    `Source archive SHA-256: ${digest}`,
    "Binaries are unmodified official release assets; their archive and extracted-file SHA-256 values are pinned in scripts/fetch-cores.cjs.",
    "This provenance check is not an independent audit of all transitive third-party licenses or the reproducibility of upstream binaries.",
    "",
  ].join("\n"));
  process.stdout.write(`SOURCE_VERIFIED ${sourceName} commit=${MIHOMO_COMMIT} SHA256=${digest}\n`);
}

async function main(args = process.argv.slice(2)) {
  let platforms = ["windows", "android"];
  let sourceOnly = false;
  for (let index = 0; index < args.length; index++) {
    if (args[index] === "--platform") {
      const selected = args[++index];
      if (selected !== "all" && !targets[selected]) throw new Error("--platform must be windows, android, or all");
      platforms = selected === "all" ? ["windows", "android"] : [selected];
    } else if (args[index] === "--source-only") sourceOnly = true;
    else throw new Error(`Unknown argument: ${args[index]}`);
  }
  const release = await request(`https://api.github.com/repos/MetaCubeX/mihomo/releases/tags/v${MIHOMO_VERSION}`);
  if (release.tag_name !== `v${MIHOMO_VERSION}` || release.draft) throw new Error("Unexpected upstream mihomo release");
  if (!sourceOnly) for (const platform of platforms) {
    const target = targets[platform];
    const asset = release.assets.find((item) => item.name === target.name);
    if (!asset || asset.digest !== `sha256:${target.archiveSha256}` || !asset.url.startsWith("https://api.github.com/repos/MetaCubeX/mihomo/releases/assets/"))
      throw new Error(`Missing official asset digest or digest differs from the reviewed pin: ${target.name}`);
    try {
      const checked = verifyCoreFile(platform);
      process.stdout.write(`CORE_VERIFIED ${platform} v${MIHOMO_VERSION} SHA256=${checked.sha256} (existing pinned binary)\n`);
      continue;
    } catch { /* Never accept an absent or mismatched binary. Replace only after validation. */ }
    const archive = await request(asset.url, true);
    const digest = sha256(archive);
    if (digest !== target.archiveSha256 || archive.length !== asset.size)
      throw new Error(`Official release archive SHA-256 or length mismatch: ${target.name}`);
    const binary = platform === "windows" ? windowsExecutable(archive) : zlib.gunzipSync(archive, { maxOutputLength: 150 * 1024 * 1024 });
    if (sha256(binary) !== target.binarySha256) throw new Error(`Extracted mihomo binary does not match reviewed pin: ${platform}`);
    checkedWrite(path.join(root, target.destination), binary);
    if (platform !== "windows") fs.chmodSync(path.join(root, target.destination), 0o755);
    verifyCoreFile(platform);
    process.stdout.write(`CORE_VERIFIED ${platform} v${MIHOMO_VERSION} archiveSHA256=${digest} binarySHA256=${target.binarySha256}\n`);
  }
  await fetchSource();
}

if (require.main === module) main().catch((error) => { console.error(error.message); process.exitCode = 1; });
module.exports = { MIHOMO_VERSION, MIHOMO_COMMIT, targets, sourceFile, sourceName, verifyCoreFile, verifySourceInputs, sha256, main };
