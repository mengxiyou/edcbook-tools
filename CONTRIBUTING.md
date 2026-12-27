# 贡献指南

在 Issue 中描述目标、工具版本、系统、复现方法和预期结果。涉及设备时提供阅读器型号与固件版本。请使用可公开的最小样本，提交前阅读[安全说明](SECURITY.md)和[行为准则](CODE_OF_CONDUCT.md)。

## 提交要求

1. 从 `main` 建分支。一个改动聚焦一种行为，说明影响的工具和兼容性。
2. 保留各工具独立的构建入口和依赖清单。避免引入对私有仓、固定盘符、用户目录、私有镜像或本机密钥的依赖。
3. 修复缺陷时添加能复现旧行为的测试。改动格式、无线协议、权限或持久化规则时同步文档，并说明旧设备如何继续使用。
4. 提交前检查 `git diff --check` 和暂存区。图形界面附脱敏截图，未测试的平台明确列出。
5. 只提交可按[项目许可](LICENSE)分发的原创内容或许可兼容的第三方内容。新增依赖或引入外部文件时记录来源、版本和原许可。提交贡献表明你有权按适用条款提供该内容。

## 本地检查

在 Windows 和 Python 3.12 的隔离环境中运行以下命令。需要 JDK 17 的 `java` 和 `javac` 位于 PATH。

```powershell
python -m pip install -r apps/font-tool/requirements.txt -r apps/caster/requirements.txt -r tools/gray16/requirements.txt
python -m unittest discover -s tests -v
python apps/nfc-android/tests/host/verify.py
```

字体测试只在临时目录中使用本机字体。默认查找系统 Arial 或 DejaVu Sans。可通过 `EDB_TEST_FONT` 指定包含可打印 ASCII 的本地字体。仅改动字体工具时可以单独运行 `python tests/test_font_tool.py`。

安装 Android SDK 35 后，在对应的应用目录运行检查。Linux 使用 `./gradlew`，Windows 使用 `.\gradlew.bat`。

```powershell
# apps/nfc-android/
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest :app:lintDebug

# apps/flash-android/
.\gradlew.bat :app:assembleDebug :app:assembleLocal :app:assembleRelease :app:testLocalUnitTest :app:lintLocal
```

EDC 烧录还需在 Linux 或 WSL 的 `apps/flash-android/` 目录校验依赖并运行[模拟串口回归](apps/flash-android/README.md)。此步骤不会访问 USB 设备。

```sh
sha256sum -c SHA256SUMS
./test/run.sh
```

有测试手机时，在 NFC 应用目录执行 `:app:connectedDebugAndroidTest`。涉及烧录、无线传输或触控反控的改动还需按[维护手册](docs/MAINTAINERS.md)记录实机结果。代码合入前更新 [CHANGELOG](CHANGELOG.md)。
