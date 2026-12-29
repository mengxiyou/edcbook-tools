# EDCBook Tools

用手机为 EDCBook 阅读器烧录固件、推送文件，或在电脑上制作字体、处理图片和投屏。各工具可以独立构建，无需检出固件仓库。

**[Release 1.0.1](https://github.com/mengxiyou/edcbook-tools/releases/tag/v1.0.1)** 更新 EDC 烧录，支持本地 BIN 和 M5 网页烧录。其他工具继续使用 [Release 1.0](https://github.com/mengxiyou/edcbook-tools/releases/tag/v1.0) 的安装包。Android 直接安装 APK，Windows x64 解压 ZIP 后运行，Gray16 在终端里使用。

| 想做的事 | 工具和说明 | 平台 | 版本与下载 |
| --- | --- | --- | --- |
| 手机贴近 PaperMono，发送书籍、图片和字体 | [EDCBook NFC](apps/nfc-android/) | Android 8.0+，需 NFC 和 BLE | [0.9.6 APK](https://github.com/mengxiyou/edcbook-tools/releases/download/v1.0/EDCBook_NFC_0.9.6.apk) |
| 用本地 BIN 或 M5Burner 分享码通过 USB 烧录固件 | [EDC 烧录](apps/flash-android/) | Android 8.0+，需 USB Host / OTG | [1.0.4 APK](https://github.com/mengxiyou/edcbook-tools/releases/download/v1.0.1/EDC_Flash_1.0.4.apk) |
| 将 TTF、OTF、TTC 转为 `.bin` 点阵字体 | [EDB-BIN 字体工具](apps/font-tool/) | Windows x64、Python GUI / CLI | [2.0.1 ZIP](https://github.com/mengxiyou/edcbook-tools/releases/download/v1.0/EDCBook_FontTool_2.0.1_windows-x64.zip) |
| 在阅读器上显示电脑画面，可选鼠标反控 | [EDCBook Caster](apps/caster/) | Windows 桌面，需设备支持互动投屏 | [1.2.1 ZIP](https://github.com/mengxiyou/edcbook-tools/releases/download/v1.0/EDCBook_Caster_1.2.1_windows-x64.zip) |
| 将单张图片转为保留透明度的 16 灰 PNG | [Gray16](tools/gray16/) | Windows x64、Python CLI | [1.0.0 ZIP](https://github.com/mengxiyou/edcbook-tools/releases/download/v1.0/Gray16_1.0.0_windows-x64.zip) |

可用 PowerShell 的 `Get-FileHash 文件名 -Algorithm SHA256` 对照[烧录器校验清单](https://github.com/mengxiyou/edcbook-tools/releases/download/v1.0.1/SHA256SUMS)或[其他工具校验清单](https://github.com/mengxiyou/edcbook-tools/releases/download/v1.0/SHA256SUMS)。若已装过调试版或使用其他签名的旧版，请先备份需要保留的数据，签名不一致时需先卸载旧版。

## 从源码运行

**Android**　两个应用各自独立。用 Android Studio 打开对应目录，使用 JDK 17、Android SDK 35 和项目自带的 Gradle Wrapper。

- [EDCBook NFC](apps/nfc-android/README.md) 需要设备支持 NFC 推送。单开走 NFC-A，同时模拟有效 NFC 标签时推送走 NFC-F。蓝牙接力可用于大文件。
- [EDC 烧录](apps/flash-android/README.md) 通过 OTG 连接 USB 串口。**完整烧录会覆盖原固件和内部设置**，请先备份并核对设备型号、屏幕版本和分享码来源。

**桌面与命令行**　推荐 Python 3.12。字体界面和投屏需要 Tk，投屏还需要 Windows 桌面。可在仓库根目录运行以下命令，仅安装自己需要的工具依赖。

```sh
python -m venv .venv
# Windows PowerShell 运行 .\.venv\Scripts\Activate.ps1
# Linux / macOS 运行 source .venv/bin/activate

python -m pip install -r apps/font-tool/requirements.txt
python apps/font-tool/main.py

python -m pip install -r apps/caster/requirements.txt
python apps/caster/main.py

python -m pip install -r tools/gray16/requirements.txt
python tools/gray16/gray16.py cover.jpg cover.png
```

### EDB-BIN

EDB-BIN 是 EDCBook 点阵字体格式的名称，文件扩展名仍为 **`.bin`**。2.0 工具默认导出 V2，旧固件可选 V1。原有文件无需转换。参考[格式规范](apps/font-tool/FORMAT.md)和[取字选项](apps/font-tool/README.md)。

```sh
python apps/font-tool/main.py --source-font MyFont.ttf --output MyFont_30.bin --font-size 30 --charset common
```

## 开发与发布

- [贡献指南](CONTRIBUTING.md)说明如何验证改动。[维护手册](docs/MAINTAINERS.md)记录目录边界、版本策略与发版清单。
- [更新记录](CHANGELOG.md)按工具分开记录。[安全说明](SECURITY.md)包括日志脱敏和投屏使用注意事项。
- `apps/` 存放独立应用，`tools/` 存放单用途命令，`scripts/` 仅用于构建和维护，`tests/` 放跨工具可复用的主机测试。Android 专用测试随应用维护。

## 授权

原创代码和文档按 [MIT + NO CLAUDE 1.0](LICENSE)（`LicenseRef-MITNC-1.0`）提供。该许可允许非排除方商用，排除 Anthropic 及条款列明的相关方。项目以源码可用（source-available）方式发布。完整授权范围以许可证原文为准。

第三方项目保留各自许可，见[第三方声明](THIRD_PARTY_NOTICES.md)。本仓不分发阅读器固件、源字体、个人书籍或签名密钥。
