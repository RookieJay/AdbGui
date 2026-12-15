# Building ADB GUI distributions

> 自己发布新版本（含 MSI + 便携版 + 自动更新清单上传）见同目录 [`RELEASE.md`](./RELEASE.md)。

## Prerequisites
1. **Full JDK 21 with jmods + `jpackage`** (Temurin/Zulu/Corretto — not a JRE). The Android Studio JBR is a JRE-stripped JDK: it runs and compiles the app fine but **does NOT include `jpackage.exe` or jmods**, so packaging will fail with `Failed to check JDK distribution: 'jpackage.exe' is missing`. Install a full JDK 21 (e.g. [Eclipse Temurin 21](https://adoptium.net/temurin/releases/?version=21)) and set `JAVA_HOME` to it before running the commands below.
2. Run `./gradlew` via the wrapper (no system Gradle needed).
3. **WiX Toolset 3.11 on PATH** — required *only* for the MSI. Install from https://wixtoolset.org. Without WiX, build the portable AppImage instead. (The Compose plugin auto-downloads WiX from GitHub, which may be blocked on restricted networks — install WiX manually in that case.)

## Portable (no-install) — recommended, no extra tooling (still needs the full JDK above)
./gradlew :desktop:packageAppImage
# Output: desktop/build/compose/binaries/main/app/AdbGui/
#   Contains AdbGui.exe + bundled JRE (runtime/) + bundled platform-tools adb
#   (app/resources/adb/win/). Run AdbGui.exe directly — no adb on PATH needed.
# Zip this directory to distribute.

## MSI installer (per-user, Start menu shortcut) — requires WiX + full JDK
./gradlew :desktop:packageMsi
# Output: desktop/build/compose/binaries/main/msi/AdbGui-1.0.0.msi

> **不要"以管理员身份"运行 MSI**（右键 run as admin）。per-user 包提升安装会把 ARP 卸载项
> 写进 HKLM，并可能把安装盘卷根的 `<盘符>\Config.Msi` 留成只授权管理员组的 ACL——之后
> 非提升的覆盖安装/升级备份每个被覆盖文件时，都会逐文件弹 Error 1926（2026-09-22 同版本
> 重装 25 连弹；2026-12-15 跨版本升级上百连弹，实测安装最终仍成功，只是对话框风暴）。
>
> - 应用内升级已传 `MSIFASTINSTALL=7`（DisableRollback），不产生回滚备份，不受此影响；
> - 手动双击 MSI 覆盖安装不走该参数：若设置页出现「系统目录 … 不可写」提示，用管理员权限
>   删除那个 `<盘符>\Config.Msi` 后再装；
> - 正常双击安装、应用内升级都无需管理员。
>
> 详见 CHANGELOG「覆盖安装 Error 1926 风暴」节。
