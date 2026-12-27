"""EDCBook 字体工具。无参数启动图形界面，也可用命令行批量生成。"""
import argparse
from pathlib import Path
import sys

from edb_bin import CHARSETS, VERSION, generate


def main(argv):
    if not argv:
        from gui import run
        run()
        return 0
    parser = argparse.ArgumentParser(description="把 TTF、OTF 或 TTC 的首个字面生成 EDB-BIN 点阵字体。")
    parser.add_argument("--version", action="version", version=f"EDCBook Font Tool {VERSION}")
    parser.add_argument("--source-font", type=Path, required=True, help="输入字体路径")
    parser.add_argument("--output", type=Path, required=True, help="输出 .bin 文件")
    parser.add_argument("--format", choices=("v1", "v2"), type=str.lower, default="v2", help="默认 v2")
    parser.add_argument("--font-size", type=int, default=36, help="像素字号，默认 36")
    parser.add_argument("--charset", choices=CHARSETS, default="full",
                        help="默认 full，沿用原 V2 取字策略。all 包含韩文，gbk 要求完整覆盖")
    parser.add_argument("--custom", default="", help="自定义范围或补充常用字，例如 0x41-0x5A,U+4E00")
    parser.add_argument("--base-v1", type=Path, help="沿用已有 V1 的字符表，配合 full 使用")
    parser.add_argument("--white", type=int, default=32, help="白色门限 16–92")
    parser.add_argument("--black", type=int, default=223, help="黑色门限 159–239")
    parser.add_argument("--force", action="store_true", help="允许覆盖已存在的输出文件")
    args = parser.parse_args(argv)
    try:
        result = generate(args.source_font, args.output, args.base_v1, args.font_size, args.charset,
                          version=int(args.format[1]), custom=args.custom, white=args.white,
                          black=args.black, force=args.force)
    except Exception as error:
        parser.exit(1, f"生成失败，{error}\n")
    print(f"EDB-BIN {args.format.upper()}  {result.path}  "
          f"{result.count} 条  跳过 {result.missing} 个缺字  {result.size} 字节")
    return 0


if __name__ == "__main__":
    # Windows 管道可能按本地代码页编码。输出中文状态不能让成功生成变为失败。
    for stream in (sys.stdout, sys.stderr):
        if stream is not None and not stream.isatty():
            stream.reconfigure(encoding="utf-8")
    raise SystemExit(main(sys.argv[1:]))
