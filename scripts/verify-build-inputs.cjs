const fs = require("node:fs");
const path = require("node:path");
const zlib = require("node:zlib");
const cp = require("node:child_process");
const { verifyCoreFile, verifySourceInputs } = require("./fetch-cores.cjs");
const root = path.resolve(__dirname, "..");
function findElectronExecutable() {
  const file = path.join(
    root,
    "node_modules/electron/dist",
    process.platform === "win32" ? "electron.exe" : "electron",
  );
  if (!fs.existsSync(file))
    throw new Error(
      "Electron runtime missing. Run npm ci with Electron download enabled.",
    );
  const expected = require(path.join(root, "package.json")).devDependencies
    .electron;
  const actual = fs
    .readFileSync(path.join(path.dirname(file), "version"), "utf8")
    .trim()
    .replace(/^v/, "");
  if (actual !== expected)
    throw new Error(
      `Electron runtime ${actual} differs from pinned version ${expected}`,
    );
  return file;
}
function crc32(data) {
  let crc = 0xffffffff;
  for (const byte of data) {
    crc ^= byte;
    for (let i = 0; i < 8; i++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
  }
  return (crc ^ 0xffffffff) >>> 0;
}
function chunk(name, data) {
  const type = Buffer.from(name);
  const length = Buffer.alloc(4);
  length.writeUInt32BE(data.length);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(Buffer.concat([type, data])));
  return Buffer.concat([length, type, data, crc]);
}
function ensureIcon() {
  const size = 256;
  const pixels = Buffer.alloc((size * 4 + 1) * size);
  const polygon = (x, y, points) => {
    let inside = false;
    for (let i = 0, j = points.length - 1; i < points.length; j = i++) {
      const a = points[i],
        b = points[j];
      if (
        a[1] > y !== b[1] > y &&
        x < ((b[0] - a[0]) * (y - a[1])) / (b[1] - a[1]) + a[0]
      )
        inside = !inside;
    }
    return inside;
  };
  const sheets = [
    {
      points: [
        [49, 99],
        [108, 74],
        [108, 180],
        [49, 205],
      ],
      rgb: [104, 128, 166],
    },
    {
      points: [
        [98, 76],
        [157, 51],
        [157, 157],
        [98, 182],
      ],
      rgb: [145, 167, 199],
    },
    {
      points: [
        [147, 53],
        [206, 28],
        [206, 134],
        [147, 159],
      ],
      rgb: [185, 204, 227],
    },
  ];
  for (let y = 0; y < size; y++)
    for (let x = 0; x < size; x++) {
      const round =
        Math.hypot(
          Math.max(0, Math.abs(x - 127.5) - 77.5),
          Math.max(0, Math.abs(y - 127.5) - 77.5),
        ) <= 46;
      let color = round
        ? [
            230 - Math.round(y / 48),
            237 - Math.round(y / 58),
            248 - Math.round(y / 72),
            255,
          ]
        : [0, 0, 0, 0];
      for (const sheet of sheets)
        if (round && polygon(x, y, sheet.points)) color = [...sheet.rgb, 255];
      const at = y * (size * 4 + 1) + 1 + x * 4;
      for (let i = 0; i < 4; i++) pixels[at + i] = color[i];
    }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(size, 0);
  ihdr.writeUInt32BE(size, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  const png = Buffer.concat([
    Buffer.from("89504e470d0a1a0a", "hex"),
    chunk("IHDR", ihdr),
    chunk("IDAT", zlib.deflateSync(pixels)),
    chunk("IEND", Buffer.alloc(0)),
  ]);
  const head = Buffer.alloc(22);
  head.writeUInt16LE(1, 2);
  head.writeUInt16LE(1, 4);
  head.writeUInt16LE(1, 10);
  head.writeUInt16LE(32, 12);
  head.writeUInt32LE(png.length, 14);
  head.writeUInt32LE(22, 18);
  const file = path.join(root, "build/icon.ico");
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, Buffer.concat([head, png]));
  return file;
}
function verifyAndSync() {
  const electron = findElectronExecutable();
  const core = verifyCoreFile("windows");
  const source = verifySourceInputs();
  const notices = path.join(root, "resources/licenses");
  fs.mkdirSync(notices, { recursive: true });
  for (const file of ["LICENSE", "LICENSES.chromium.html"]) {
    const input = path.join(path.dirname(electron), file);
    if (!fs.existsSync(input))
      throw new Error(`Required upstream license missing: ${file}`);
    fs.copyFileSync(input, path.join(notices, file));
  }
  fs.copyFileSync(
    path.join(root, "LICENSE"),
    path.join(notices, "Mica-GPL-3.0.txt"),
  );
  fs.copyFileSync(
    path.join(root, "THIRD_PARTY_NOTICES.md"),
    path.join(notices, "THIRD_PARTY_NOTICES.md"),
  );
  const check = cp.spawnSync(
    process.execPath,
    [path.join(root, "scripts/check-legal.cjs")],
    { cwd: root, stdio: "inherit" },
  );
  if (check.status !== 0)
    throw new Error("Dependency notice verification failed");
  ensureIcon();
  console.log(
    `BUILD_INPUTS_OK Electron=${require(path.join(root, "package.json")).devDependencies.electron} mihomoSHA256=${core.sha256} sourceSHA256=${source.sha256}`,
  );
  return { electronDist: path.dirname(electron), core, source };
}
if (require.main === module) {
  try {
    verifyAndSync();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
module.exports = { findElectronExecutable, ensureIcon, verifyAndSync };
