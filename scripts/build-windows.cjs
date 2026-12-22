const path = require("node:path");
const { build, Platform, Arch } = require("electron-builder");
const { verifyAndSync } = require("./verify-build-inputs.cjs");
async function main() {
  if (process.platform !== "win32")
    throw new Error("Build Windows installer on a Windows host.");
  const inputs = verifyAndSync();
  process.env.CSC_IDENTITY_AUTO_DISCOVERY = "false";
  const result = await build({
    projectDir: path.resolve(__dirname, ".."),
    targets: Platform.WINDOWS.createTarget("nsis", Arch.x64),
    publish: "never",
    config: { electronDist: inputs.electronDist },
  });
  console.log("WINDOWS_INSTALLER_BUILT", JSON.stringify(result));
}
main().catch((error) => {
  console.error(error.stack || error.message);
  process.exitCode = 1;
});
