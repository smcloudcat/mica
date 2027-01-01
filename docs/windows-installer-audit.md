# Windows 0.8.2 → 0.8.3 离线安装验收

此包只用于内部测试。它包含两个未经修改的、未签名的 Windows 安装器，另有核验脚本、合成样本、Playwright 及候选程序文件清单。不包含用户资料，也不自带 Node.js 或 PowerShell。**不能在日用环境运行安装步骤。**

## 核对离线包

1. 先将 ZIP 的 `Get-FileHash -Algorithm SHA256` 结果与打包端另行记录的摘要核对。摘要不同或来源不明时不要执行其中的任何文件。将 ZIP 解压到本地短路径，例如 `C:\MicaAudit`。
2. 使用 Windows x64、PowerShell 7.2+ 和 Node.js 22+ x64，确保 `pwsh.exe`、`node.exe` 在 PATH 中。打开解压目录（包含 `windows-audit.json` 的一层），不用安装 npm 依赖或下载浏览器。
3. 以下命令只检查两份安装器的 SHA-256、候选字节数、文件清单格式和必需的测试文件，不启动安装器或浏览器，也不访问用户资料：

```powershell
pwsh -NoProfile -File .\scripts\test-windows-installer.ps1 -VerifyOnly
```

应输出两份安装器摘要和 `MICA_INSTALLER_INPUTS_OK ... installed=false`。这只证明输入核对通过。请将候选摘要与实际待验包核对，同版本的不同构建不能互代。

## 在一次性虚拟机中直升

必须使用已获准丢弃的全新 Windows x64 桌面虚拟机，先建快照，断开外网并关闭共享用户目录。仅接受脚本识别的 Hyper-V、VMware 或 VirtualBox 客体型号。**型号不能证明环境可丢弃**，不得在长期使用的虚拟机内执行。没有虚拟机时停止，不要伪造环境变量。不要手动双击两个安装器。

进入正常交互桌面，以普通用户运行。脚本会写入本机注册表、快捷方式和测试用户的 `AppData`，若发现 Mica 安装记录、常用安装路径、资料或运行进程，会拒绝继续。

```powershell
pwsh -NoProfile -File .\scripts\test-windows-installer.ps1 -DisposableVm 2>&1 | Tee-Object -FilePath .\installer.log
if ($LASTEXITCODE -ne 0) { throw '验收未通过，请保留日志并还原虚拟机快照。' }
```

仅在退出码为 0 且日志包含以下全部证据时判定通过：

1. 0.8.2 安装到含空格的自定义路径。写入一次合成资料；`MICA_COLD_START_REGRESSION_REPRODUCED` 表示磁盘和原生数据为 2／3／1，但旧版界面全空。
2. 占用旧版 `app.asar` 并指定另一个安装目录，`MICA_CROSS_VERSION_BLOCKED_OK exit=32` 表示未改原安装文件或三份资料，未在新位置装入 Mica。
3. 解锁后不指定 `/D` 直接升级，不先卸载。安装器返回 0，注册表、可执行文件版本、原目录、每个运行文件和资料标记均符合预期。两次冷启动显示 2 条收藏、3 条足迹、1 条搜索，修订号为 0／0／0，且有 `MICA_INSTALLED_UPGRADE_COLD_OK rounds=2`。
4. 三项 `MICA_UPGRADE_BLOCKED_OK` 覆盖两份 ASAR 和主程序。解锁重装必须修复故意改旧的 `version` 文件，最后输出 `MICA_UPGRADE_OK lockReleased=true payloadRestored=true profilePreserved=true`。

保留验收日志和两个安装器摘要，记录虚拟机型号与 Windows 版本。无论成功或失败，都还原快照或销毁测试机。不要通过手动卸载或清空资料来重试。
