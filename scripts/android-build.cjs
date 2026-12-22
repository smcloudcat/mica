const cp = require("node:child_process");
const path = require("node:path");
const fs = require("node:fs");
const root = path.resolve(__dirname, "..", "android");
const windows = process.platform === "win32";
const wrapper = path.join(root, windows ? "gradlew.bat" : "gradlew");
if (!fs.existsSync(wrapper))
  throw new Error(
    "Android Gradle Wrapper missing; restore android/gradlew and gradle/wrapper from source.",
  );
const env = { ...process.env };
if (!env.ANDROID_HOME && windows)
  env.ANDROID_HOME = path.join(process.env.LOCALAPPDATA, "Android", "Sdk");
const args = process.argv.slice(2);
const configured = process.env.MICA_GRADLE;
const executable =
  configured && fs.existsSync(configured) ? configured : wrapper;
const result = cp.spawnSync(
  executable,
  ["-p", root, ...(args.length ? args : ["assembleDebug"]), "--no-daemon"],
  { cwd: root, stdio: "inherit", shell: windows, env },
);
if (result.error) console.error(result.error.message);
process.exitCode = result.status ?? 1;
