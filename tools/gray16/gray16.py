"""将单张静态图片转为 16 灰 PNG，使用 4×4 有序抖动，保留透明度。"""
from pathlib import Path
import argparse
import io
import sys

from PIL import Image, ImageOps

VERSION = "1.0.0"
LEVELS = tuple(range(0, 256, 17))
BAYER = ((0, 8, 2, 10), (12, 4, 14, 6), (3, 11, 1, 9), (15, 7, 13, 5))
PALETTE = [channel for gray in LEVELS for channel in (gray, gray, gray)]
TABLES = tuple(tuple(bytes(min(15, value // 17 + ((value % 17) * 32 > (2 * rank + 1) * 17))
                          for value in range(256)) for rank in row) for row in BAYER)


def dither(image):
    """在最终像素尺寸抖动；不改变 alpha，也不将透明边缘提前铺底。"""
    rgba = image.convert('RGBA')
    luminance = rgba.convert('L').tobytes()
    width, height = image.size
    pixels = bytearray(width * height)
    for y in range(height):
        start = y * width
        row = luminance[start:start + width]
        mapped = bytearray(width)
        for phase in range(4):
            mapped[phase::4] = row[phase::4].translate(TABLES[y % 4][phase])
        pixels[start:start + width] = mapped
    indexed = Image.frombytes('P', image.size, bytes(pixels))
    indexed.putpalette(PALETTE)
    result = indexed.convert('RGBA')
    result.putalpha(rgba.getchannel('A'))
    return indexed, result


def encode(image):
    indexed, rgba = dither(image)
    output = io.BytesIO()
    if rgba.getchannel('A').getextrema() == (255, 255):
        indexed.info.clear()
        indexed.save(output, format='PNG', bits=4, optimize=True)
    else:
        colors = rgba.getcolors(16)
        if colors is None:
            # 16 灰与连续透明度是独立维度，不能再将 RGBA 聚类成 16 种组合。
            rgba.save(output, format='PNG', optimize=True)
        else:
            entries = sorted(color for count, color in colors)
            lookup = {bytes(color): index for index, color in enumerate(entries)}
            raw = rgba.tobytes()
            indices = bytes(lookup[raw[i:i + 4]] for i in range(0, len(raw), 4))
            indexed = Image.frombytes('P', rgba.size, indices)
            indexed.putpalette([channel for color in entries for channel in color[:3]])
            indexed.save(output, format='PNG', bits=4, optimize=True,
                         transparency=bytes(color[3] for color in entries))
    return output.getvalue()


def validate(image):
    """检查实际解码像素，包括透明像素的颜色。"""
    red, green, blue, _ = image.convert("RGBA").split()
    if red.tobytes() != green.tobytes() or red.tobytes() != blue.tobytes():
        raise ValueError("图片包含彩色像素")
    if any(count and level not in LEVELS for level, count in enumerate(red.histogram())):
        raise ValueError("图片包含 16 灰以外的亮度值")


def convert(source: Path, output: Path, force=False):
    if output.suffix.lower() != ".png":
        raise ValueError("输出文件须使用 .png 后缀")
    if output.exists() and output.samefile(source):
        raise ValueError("输入和输出不能为同一文件")
    with Image.open(source) as image:
        if getattr(image, "is_animated", False):
            raise ValueError("请提供静态图片")
        image = ImageOps.exif_transpose(image)
        blob = encode(image)
        with Image.open(io.BytesIO(blob)) as result:
            validate(result)
            if result.size != image.size or (result.convert("RGBA").getchannel("A").tobytes()
                                            != image.convert("RGBA").getchannel("A").tobytes()):
                raise ValueError("输出图片的尺寸或透明度发生变化")
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("wb" if force else "xb") as stream:
        stream.write(blob)
    return len(blob)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", action="version", version=f"Gray16 {VERSION}")
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--check", action="store_true", help="只检查灰阶，不写文件")
    parser.add_argument("--force", action="store_true", help="允许覆盖已有输出文件")
    args = parser.parse_args()
    try:
        if args.check:
            if args.output or args.force:
                parser.error("检查模式只接受输入文件")
            with Image.open(args.input) as image:
                if getattr(image, "is_animated", False):
                    raise ValueError("请提供静态图片")
                validate(image)
            print(f"灰阶检查通过  {args.input}")
        else:
            if not args.output:
                parser.error("转换时请指定输出 PNG 文件")
            size = convert(args.input, args.output, args.force)
            print(f"{args.output}  {size:,} 字节")
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        if stream is not None and not stream.isatty():
            stream.reconfigure(encoding="utf-8")
    main()
