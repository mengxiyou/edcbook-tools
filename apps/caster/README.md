# EDCBook Caster 1.2.1

将 Windows 桌面的指定区域投到支持互动投屏的阅读器。Windows x64 用户解压后运行 `EDCBook_Caster_1.2.1.exe`。从源码运行需要带 Tk 的 Python 3.10 以上和可用的桌面会话，推荐 Python 3.12。

```powershell
python -m pip install -r requirements.txt
python main.py
```

1. 电脑与设备接入同一个可信局域网。在阅读器上启动“互动投屏”。没有此入口的设备不支持该功能。
2. 先调整截图框，确保里面没有敏感内容。输入阅读器显示的地址或 IP，默认主机名为 `edcbook.local`。
3. 点击播放按钮。收到匹配的模式确认后开始投屏。若出现 `Mode ACK timeout`，请核对地址和设备模式后重试。TEXT 适合阅读，VIDEO 更偏向刷新速度。
4. 如需让设备控制电脑，在电脑上勾选「鼠标反控」。点击和滑动可操作鼠标，断开后自动关闭反控。双击全刷、长按断开、双指缩放截图框需要设备支持相应手势。

## 连接与隐私

本版本按 540×960 编码，使用明文 WebSocket，端口为 80。请核对设备地址，关闭包含敏感信息的窗口，避免在公共网络上使用。测试用例仅对合成图像计算差分和触控映射，不会截取桌面或发送点击。

## Windows 打包

在仓库根目录使用 64 位 Python 3.12。发行包的 `source/pynput` 保留所用版本的源码。要替换此库，安装依赖后在隔离环境中换用自己的版本，再运行打包命令。

```powershell
python -m pip install -r scripts/windows-requirements.txt
python scripts/package_windows.py --tool caster
```

## English quick start

Run the Windows x64 app or install the packages listed in `requirements.txt` and run `python main.py`. Enable interactive casting on the reader. Select the capture area before connecting and use a trusted LAN. Mouse control is off by default and resets on disconnect.
