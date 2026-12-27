"""保留原有的 Windows 字体工具打包命令。"""
from package_windows import build


if __name__ == "__main__":
    build("font-tool")
