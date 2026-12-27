# Gray16

把一张静态图片转为墨水屏适用的 16 灰 PNG。使用 4×4 Bayer 有序抖动，输出灰值为 0、17、34，一直到 255。按照片方向校正画面，保留尺寸和透明度。透明度组合较多时使用 RGBA 存储，灰度仍只有 16 档。

输入和输出必须为不同文件。默认保留已有输出，需要替换时加 `--force`。

Windows x64 用户解压后，在该目录打开 PowerShell。将示例中的 `cover.jpg` 换成自己的图片路径。

```powershell
.\Gray16_1.0.0.exe cover.jpg cover-gray.png
.\Gray16_1.0.0.exe --check cover-gray.png
```

使用 Python 时，在源码目录执行以下命令。

```sh
python -m pip install -r requirements.txt
python gray16.py cover.jpg cover-gray.png
python gray16.py --check cover-gray.png
```

只处理明确指定的单个文件。不会自动裁剪或缩放，不读取固件资源目录。
