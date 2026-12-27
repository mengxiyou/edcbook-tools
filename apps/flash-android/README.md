# EDC 烧录 · Android

通过 M5Burner 分享码下载完整固件，用手机的 USB Host / OTG 接口写入设备。支持 Android 8.0 及以上，包名 `cn.edc.flash`，版本 1.0.3。

**烧录前请备份。** EDCBook 完整包会覆盖 Flash 的前 16 MiB，包括原固件、内部设置、字库和文件系统。请先确认分享码来源、设备型号和屏幕版本。多个型号可能使用同一芯片或 USB 串口桥。

## 使用

1. 用支持数据传输的 OTG 线连接手机和设备。在应用中输入或粘贴 M5Burner 分享码，保留大小写。
2. 点击「下载并校验」。有多个串口时选择目标串口。按提示完成点选验证和 USB 授权。也可以先下载，应用会等待设备接入。
3. 核对固件名称、版本、目标串口和展开的写入范围。如有额外擦除，界面会显示擦除终点。确认已备份后点击「确认烧录」。重试或重新选择设备时需再次确认。进度到 100% 后继续保持连接，直到显示「MD5 校验通过」。
4. 按完成提示启动或复位设备。Sticky 首次启动时，长按电源或 AI 键，看到开机画面再松手。

右上角的问号可打开烧录指南。界面跟随系统深浅色设置，宽屏横向使用时显示双栏。

## 兼容范围

- 先解析 M5Burner 桌面分享码。网页分享支持 6 位公开码和 16 位私有码，按分享绑定的版本下载。绑定的版本不可用时停止。分享码和下载链接请勿放入公开问题报告。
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
| Local | `local/app-local.apk` | 使用本机调试密钥签名，关闭应用调试，供本地验证 |
| Release | `release/app-release-unsigned.apk` | 发布前须使用仓外密钥签名并核验 |

1.0.3 首次使用独立的正式签名。旧版如使用调试签名或其他签名，需先卸载旧版。仓内不含签名密钥、分享码配置或阅读器固件。

## 主机回归

在 Linux 或 WSL 中使用 Bash 和 JDK 17。下列检查无需连接设备、访问分享服务或下载固件。

```sh
sha256sum -c SHA256SUMS
./test/run.sh
# 可选，使用已有完整包进行一次模拟写入
./test/run.sh /path/to/edcbook_full.bin
```

[主机测试](test/FlashRegression.java)模拟串口、ROM 和 Flash，检查复位顺序、写入内容、末尾扇区、范围外数据、降速、芯片不匹配、断线和摘要错误。[分享码单测](app/src/test/java/cn/edc/flash/ShareSourceTest.java)使用本地模拟响应检查下载路径和版本绑定。设备供电、USB 时序和启动仍需实机验证。

USB 驱动和六个 RAM 烧录程序随项目提供。[校验清单](SHA256SUMS)记录导入文件的 SHA-256，来源及许可见[第三方声明](../../THIRD_PARTY_NOTICES.md)。
