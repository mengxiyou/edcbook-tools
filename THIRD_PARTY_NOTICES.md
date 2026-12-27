# 第三方声明

本仓的 MITNC-1.0 条款限于项目原创部分。第三方代码、运行时和依赖沿用各自授权。未单独列出的依赖可在对应发行包中查阅作者和许可。

| 项目 | 用途与来源 | 许可文件 |
| --- | --- | --- |
| Gradle Wrapper 8.13 | [Gradle](https://gradle.org/release-checksums/) 的启动脚本与 JAR，Android 构建时下载 Gradle 分发包 | [Gradle LICENSE](LICENSES/Gradle-8.13-LICENSE.txt)、[NOTICE](LICENSES/Gradle-8.13-NOTICE.txt) |
| usb-serial-for-android 3.10.0 | [USB 串口驱动](https://github.com/mik3y/usb-serial-for-android/tree/v3.10.0)，EDC 烧录的本地 AAR | [MIT](apps/flash-android/app/src/main/assets/licenses/usb-serial-MIT.txt) |
| esp-flasher-stub 1.3.0 | [Espressif RAM 烧录程序](https://github.com/espressif/esp-flasher-stub/releases/tag/v1.3.0)，取自 esp-serial-flasher 2.1.0 的六种芯片二进制段 | [MIT](apps/flash-android/app/src/main/assets/licenses/esp-flasher-stub-MIT.txt) |
| FreeType | [FreeType](https://freetype.org/) 字形光栅化，Windows 字体工具通过 freetype-py 加载 | [FreeType Project License](LICENSES/FreeType-FTL.txt) |
| Tcl/Tk | Python 图形界面依赖 | [Tcl](LICENSES/Tcl.txt)、[Tk](LICENSES/Tk.txt) |
| pySerial 3.5 | [pySerial](https://github.com/pyserial/pyserial)，仅用于 NFC 实测时访问指定的 Mono 串口，不随应用分发 | BSD |

两个 APK 的 `assets/licenses/` 均包含项目许可。EDC 烧录还包含 USB 驱动与 RAM 烧录程序的许可原文。每个 `.stub` 文件按大端 32 位整数记录入口地址，随后为两段地址、长度和原始字节。更新依赖时同步核对原许可和[校验清单](apps/flash-android/SHA256SUMS)。JUnit、Mockito 和 org.json 仅用于主机单元测试。

Windows 发行包随附 Python、PyInstaller 及对应 Python 依赖的许可和版本清单。Release 1.0 使用 64 位 CPython 3.12.13，运行库包含 [OpenSSL 3.5.5](LICENSES/OpenSSL-3.5.5.txt) 和 [libffi 3.4.6](LICENSES/libffi-3.4.6.txt)。PyInstaller 启动器随应用分发。参阅[字体工具声明](apps/font-tool/NOTICE.txt)。

投屏依赖 NumPy、Pillow、mss、pynput、six 和 websockets。Gray16 使用 Pillow。投屏 ZIP 附带 pynput 的未修改源码及 LGPLv3，GPLv3 全文见包内的 NumPy 许可。替换和重新打包方法见[投屏说明](apps/caster/README.md)。第三方库及其修改仍适用各自许可。重新分发时请核对实际运行库版本与随附声明。

[MITNC-1.0 许可模板](https://github.com/the-shop/mitnc)按上游使用说明替换了项目版权行。
