# EDCBook 字体工具 2.0.1

将 TTF、OTF 或 TTC 首个字面制作为 **EDB-BIN** 点阵字体。V2 是默认选项，兼容旧固件时可选 V1。两者的文件后缀都是 `.bin`，已有字体不需要改名或重新生成。

## 使用

1. Windows x64 用户解压发布包后运行 `EDCBook_FontTool_2.0.1.exe`。其他平台可用下方源码入口。
2. 选择你有权使用的源字体、输出文件和像素字号。普通屏可选 24–64 px，HD 屏可选 30–64 px。可从普通屏 30 px、HD 屏 38 px 开始试读。
3. 选择格式、字符集，点击“生成字体”。白色门限默认 32，黑色门限默认 223。提高白色门限会去除更多浅色边缘，降低黑色门限会加深笔画。
4. 将文件放到 TF 卡的 `/font/` 目录。也可通过支持的在线配置或 NFC 推送上传。建议使用 `字体名_30.bin`、`字体名_38.bin` 等文件名。数字须与实际像素大小一致，固件会将相同前缀的多个字号归为同一字体。

| 选项 | 适用场景 |
| --- | --- |
| V2 | 当前支持 FNT2、codec 2 的固件，索引每字 12 字节 |
| V1 | 兼容只识别旧版字库的固件，索引每字 20 字节 |
| 常用 | GBK 及常用西文、符号，可额外指定 Unicode 范围 |
| 全部 BMP | 源字体在 U+0000–U+FFFF 中可用的字符，含韩文 |
| 自定义 | 仅取指定范围，例如 `0x20-0x7E, U+4E00-U+9FFF` |
| 内置字库范围 | 延续原 V2 生成器的筛选规则，去除韩文区段 |
| 完整 GBK | GBK 双字节字符与可打印 ASCII，要求源字体全部覆盖 |
| 继承 V1 | 从 V1 读取原字符表并去除韩文区段，缺字时停止 |

“常用”和“自定义”跳过缺失字形并显示数量。取消或生成失败会保留原文件。若 V2 位图偏移超过 24 位，请缩小字号或缩减字符范围。设备内置字库分区和上传通道还可能有各自的容量限制。

## 从源码运行

在本目录使用带 Tk 的 Python 3.10 以上，推荐 3.12。

```sh
python -m pip install -r requirements.txt
python main.py
python main.py --source-font MyFont.ttf --output MyFont_30.bin --font-size 30 --charset common
python main.py --source-font MyFont.ttf --output Legacy_30.bin --font-size 30 --format v1 --charset common
python main.py --source-font MyFont.ttf --output New_38.bin --base-v1 Legacy_30.bin --font-size 38
python main.py --help
```

无参数启动中英双语界面，界面默认 30 px 和常用字符集。命令行沿用原 V2 工具的参数，默认 36 px、`--charset full`。完整保留 BMP 用 `--charset all`。命令行只在指定 `--force` 时覆盖已有文件。格式细节见 [EDB-BIN 文件规范](FORMAT.md)。

## Windows 构建

在仓库根目录使用 64 位 CPython 3.12 执行以下命令。

```powershell
python -m pip install -r apps/font-tool/requirements.txt "pyinstaller>=6.11,<7"
python scripts/package_font_tool.py
```

发布包、独立 EXE 和 SHA-256 清单位于 `dist/`。打包前请核对依赖的许可证及版本。发布包不含源字体或生成的字库，分发这些文件前请单独核对字体授权。
