# EDC 烧录 · Android

用手机的 USB Host / OTG 接口烧录 M5Burner 分享固件或本地完整 BIN。支持 Android 8.0 及以上，正式包名 `cn.edc.flash`，版本 1.0.4。

**烧录前请备份。** EDCBook 完整包会覆盖 Flash 的前 16 MiB，包括原固件、内部设置、字库和文件系统。请先确认分享码来源、设备型号和屏幕版本。多个型号可能使用同一芯片或 USB 串口桥。

## 使用

1. 用支持数据传输的 OTG 线连接手机和设备。已有完整固件可直接跳到第 3 步。使用 M5Burner 时，输入或粘贴分享码，保留大小写。
2. **网页分享码**可直接点「M5 网页烧录」。核对官方分享页上的版本，下滑点 `Burn to device`，阅读提示后点 `Continue` 和 `Select COM`。在 App 中选择串口，按提示授权 USB，确认「允许本次烧录」。跟随网页完成验证和烧录，保持连接至网页提示完成。此模式由 M5 网页控制读写，退出网页即断开串口。
3. **桌面分享码**点「下载并校验」。已有完整固件时可直接点「选择本地 BIN」。两种方式都可以先准备固件，再接入设备。允许 USB 访问后，核对名称、目标串口和写入范围。本地文件可展开查看整包 SHA-256。确认已备份后点击「确认烧录」，保持连接至「MD5 校验通过」。重试时需再次确认。
4. 按完成提示启动或复位设备。Sticky 首次启动时，长按电源或 AI 键，看到开机画面再松手。

右上角的问号可打开烧录指南。界面跟随系统深浅色设置，宽屏横向使用时显示双栏。

如果 M5 网页提示「当前固件版本不可下载」，请向发布者获取可下载的版本或对应机型的完整 BIN。已有文件时，返回首页点「选择本地 BIN」即可，无需分享码。

## 兼容范围

- 「下载并校验」先解析桌面分享码。6 位公开码和 16 位私有码也可进入官方网页。M5 拒绝直接下载的请求签名（403）时，主按钮切换为「M5 网页烧录」。分享码和下载链接请勿放入公开问题报告。
- 网页模式需要较新的 Android System WebView。App 仅为当前 M5 官方分享页提供串口，授权只限本次选定的设备。请自行核对版本和机型。以下镜像、芯片和写后校验适用于 App 直接下载及本地文件模式。
- 支持 ESP32、ESP32-S2、S3、C3、C6、H2 的合并 BIN。EDCBook 需要完整的 16 MiB ESP32-S3 镜像，引导、分区表和应用分别位于 `0x0`、`0x8000`、`0x10000`。单独的应用、字库和 EDB-BIN 字体不能用作完整固件。
- 识别 Espressif 原生 USB Serial/JTAG 和 USB 串口桥。Sticky 的 CH343P（`1A86:55D3`）按 CDC-ACM 配置，使用 DTR/RTS 控制复位。界面列出的每项对应一个串口。
- 校验镜像段、分区边界和镜像携带的校验信息。连接后核对芯片和 Flash 容量。以 115200 握手，优先使用 921600，提速失败时可在写入前降速重连。写入完成后比较本地和设备端的 MD5。

## 构建

使用 JDK 17、Android SDK Platform 35、Build Tools 35.0.0。设置 `ANDROID_HOME` 或在 Android Studio 中打开本目录并配置 SDK。以下命令在本目录执行，Windows PowerShell 将 `./gradlew` 换成 `.\gradlew.bat`。

```sh
./gradlew :app:assembleDebug :app:assembleLocal :app:assembleRelease
./gradlew :app:testLocalUnitTest :app:lintLocal
```

| 变体 | 输出文件（相对 `app/build/outputs/apk/`） | 用途 |
| --- | --- | --- |
| Debug | `debug/app-debug.apk` | 开发调试 |
| Local | `local/app-local.apk` | 包名 `cn.edc.flash.local`，使用本机调试密钥签名，关闭应用调试，可与正式版并存 |
| Release | `release/app-release-unsigned.apk` | 发布前须使用仓外密钥签名并核验 |

1.0.3 首次使用独立的正式签名。旧版如使用调试签名或其他签名，需先卸载旧版。仓内不含签名密钥、分享码配置或阅读器固件。

## 主机回归

进入本应用目录，使用 Node.js 22 或更高版本执行 `node --test test/web-serial.test.cjs`，检查网页串口的来源限制、读写、重连和拔线。

在 Linux 或 WSL 中使用 Bash 和 JDK 17。下列检查无需连接设备、访问分享服务或下载固件。

```sh
sha256sum -c SHA256SUMS
./test/run.sh
# 可选，使用已有完整包进行一次模拟写入
./test/run.sh /path/to/edcbook_full.bin
```

[主机测试](test/FlashRegression.java)模拟串口、ROM 和 Flash，检查复位顺序、写入内容、末尾扇区、范围外数据、降速、芯片不匹配、断线和摘要错误。[分享码单测](app/src/test/java/cn/edc/flash/ShareSourceTest.java)使用本地模拟响应检查下载路径和版本绑定。设备供电、USB 时序和启动仍需实机验证。

USB 驱动和六个 RAM 烧录程序随项目提供。[校验清单](SHA256SUMS)记录导入文件的 SHA-256，来源及许可见[第三方声明](../../THIRD_PARTY_NOTICES.md)。
