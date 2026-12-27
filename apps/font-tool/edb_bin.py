"""EDB-BIN V1/V2 共用的字形、量化与写入逻辑。无需桌面环境。"""
from __future__ import annotations

import os
import re
import struct
import tempfile
from dataclasses import dataclass
from pathlib import Path

import freetype

VERSION = "2.0.1"
V2_MAGIC = b"FNT2"
V2_CODEC = 2
HEADERS = {1: struct.Struct("<IB"), 2: struct.Struct("<I4sBB2x")}
ENTRIES = {1: struct.Struct("<HHBBbbIII"), 2: struct.Struct("<HBBBbb3sH")}
CHARSETS = ("common", "all", "custom", "full", "gbk")
# full 沿用设备内置字体的取字范围。all 保留源字体支持的全部 BMP 字符。
KOREAN_RANGES = ((0x1100, 0x11FF), (0x3130, 0x318F), (0x3200, 0x321E),
                 (0x3260, 0x327F), (0xA960, 0xA97F), (0xAC00, 0xD7AF),
                 (0xD7B0, 0xD7FF), (0xFFA0, 0xFFDC))


class Cancelled(Exception):
    """用户在提交文件前取消。"""


@dataclass(frozen=True)
class Result:
    path: Path
    count: int
    missing: int
    size: int


def custom_codepoints(text: str) -> set[int]:
    codes = set()
    point = r"(?:0x|U\+)([0-9a-fA-F]{1,4})"
    for value in re.split(r"[,，;\s]+", re.sub(r"\s*-\s*", "-", text.strip())):
        m = re.fullmatch(point + "(?:-" + point + ")?", value, re.I)
        if not m:
            raise ValueError(f"无效的 BMP 范围 {value!r}，例如 0x41-0x5A, U+4E00")
        first = int(m[1], 16)
        last = int(m[2], 16) if m[2] else first
        codes.update(range(min(first, last), max(first, last) + 1))
    return codes


def gbk_codepoints() -> set[int]:
    codes = set(range(0x20, 0x7F))
    for lead in range(0x81, 0xFF):
        for trail in range(0x40, 0xFF):
            try:
                codes.add(ord(bytes((lead, trail)).decode("gbk")))
            except UnicodeDecodeError:
                continue
    return codes


def read_v1_table(path: Path) -> set[int]:
    """只读取有界的旧索引，不读取位图或历史指针。"""
    size = path.stat().st_size
    with path.open("rb") as stream:
        head = stream.read(HEADERS[1].size)
        if len(head) != HEADERS[1].size:
            raise ValueError("V1 文件头不完整")
        count, pixels = HEADERS[1].unpack(head)
        start = len(head) + count * ENTRIES[1].size
        if not (1 <= count <= 65536 and 24 <= pixels <= 64 and start <= size):
            raise ValueError("请选择有效的 EDB-BIN V1 字体")
        codes = set()
        for _ in range(count):
            record = stream.read(ENTRIES[1].size)
            cp, _, w, h, _, _, offset, length, _ = ENTRIES[1].unpack(record)
            if (w and h and not length) or (length and (offset < start or offset + length > size)):
                raise ValueError(f"V1 位图越界 U+{cp:04X}")
            codes.add(cp)
    return codes


def select_codes(face, charset: str, custom: str, base: Path | None, version: int):
    if charset not in CHARSETS:
        raise ValueError("未知字符集")
    if base and charset != "full":
        raise ValueError("继承 V1 字符集时请使用 full")
    if custom and charset not in ("custom", "common"):
        raise ValueError("自定义范围仅适用于常用或自定义字符集")
    if base:
        codes = read_v1_table(base)
    elif charset in ("all", "full"):
        codes = {cp for cp, glyph in face.get_chars() if glyph and cp <= 0xFFFF}
    elif charset == "custom":
        codes = custom_codepoints(custom)
    else:
        codes = gbk_codepoints()
        if charset == "common":
            for lo, hi in ((0xA0, 0x2B0), (0x2000, 0x2070), (0x20A0, 0x20D0),
                           (0x2100, 0x2420), (0x25A0, 0x2750)):
                codes.update(range(lo, hi))
            if custom:
                codes.update(custom_codepoints(custom))
    if charset == "full":
        codes = {cp for cp in codes if not any(a <= cp <= b for a, b in KOREAN_RANGES)}
    if version == 1:
        codes.update(range(32))
        codes.add(0xFEFF)
    missing = {cp for cp in codes if cp >= 32 and cp != 0xFEFF
               and (0xD800 <= cp <= 0xDFFF or not face.get_char_index(cp))}
    if missing and (base or charset == "gbk"):
        raise ValueError(f"源字体缺少 U+{min(missing):04X} 等 {len(missing)} 个字符")
    codes -= missing
    if not any(cp >= 32 and cp != 0xFEFF for cp in codes):
        raise ValueError("选定范围内没有可用字形")
    return sorted(codes), len(missing)


def quantize(value: int, white_threshold: int = 32, black_threshold: int = 223) -> int:
    if value < white_threshold:
        return 15
    if value > black_threshold:
        return 0
    return (black_threshold - value) // 14


# 先写高位。白色 0、黑色 10、中间灰 11 + 4 位原始量化值。
_CODES = [(2, 2)] + [(48 | n, 6) for n in range(1, 15)] + [(0, 1)]


def encode_bitmap(pixels) -> bytes:
    output = bytearray()
    pending = used = 0
    for level in pixels:
        code, width = _CODES[level]
        pending = (pending << width) | code
        used += width
        if used >= 8:
            used -= 8
            output.append(pending >> used)
            pending &= (1 << used) - 1
    if used:
        output.append(pending << (8 - used))
    return bytes(output)


def render(face, cp, ascender, white, gray):
    if cp < 32 or cp == 0xFEFF:
        return 0, 0, 0, 0, 0, b""
    face.load_char(chr(cp), freetype.FT_LOAD_RENDER | freetype.FT_LOAD_TARGET_NORMAL)
    glyph = face.glyph
    bmp = glyph.bitmap
    advance = glyph.metrics.horiAdvance >> 6
    xo = glyph.metrics.horiBearingX >> 6
    yo = ascender - glyph.bitmap_top
    if not bmp.width or not bmp.rows:
        return advance, 0, 0, xo, yo, b""
    if bmp.pitch <= 0 or bmp.pixel_mode not in (freetype.FT_PIXEL_MODE_GRAY, freetype.FT_PIXEL_MODE_MONO):
        raise ValueError(f"不支持的源字形位图 U+{cp:04X}")
    raw = bytes(bmp.buffer)
    rows = [raw[i * bmp.pitch:(i + 1) * bmp.pitch] for i in range(bmp.rows)]
    if bmp.pixel_mode == freetype.FT_PIXEL_MODE_MONO:
        rows = [bytes(255 if row[x // 8] & (128 >> (x % 8)) else 0
                      for x in range(bmp.width)) for row in rows]
    else:
        rows = [row[:bmp.width] for row in rows]
    active = [i for i, row in enumerate(rows) if max(row) >= white]
    if not active:
        return advance, 0, 0, xo, yo, b""
    top = active[0]
    rows = rows[top:active[-1] + 1]
    columns = [i for i, col in enumerate(zip(*rows)) if max(col) >= white]
    left, right = columns[0], columns[-1] + 1
    payload = encode_bitmap(v for row in rows for v in row[left:right].translate(gray))
    return advance, right - left, len(rows), xo + left, yo + top, payload


def pack_entry(version, cp, metrics, offset, length):
    advance, w, h, xo, yo = metrics
    if version == 2:
        if offset > 0xFFFFFF or length > 0xFFFF:
            raise ValueError(f"U+{cp:04X} 超过 V2 位图限制，请缩小字号或字符集")
        fields = (offset.to_bytes(3, "little"), length)
    else:
        fields = (offset, length, 0)
    try:
        return ENTRIES[version].pack(cp, advance, w, h, xo, yo, *fields)
    except struct.error as error:
        raise ValueError(f"U+{cp:04X} 度量超出 V{version} 范围") from error


def generate(source_font: Path, output: Path, base_v1: Path | None = None, font_size: int = 36,
             charset: str = "full", *, version: int = 2, custom: str = "", white: int = 32,
             black: int = 223, force: bool = False, progress=None, cancel=None) -> Result:
    """将已校验的索引和位图写入同目录临时文件，成功后再发布。"""
    source_font, output = Path(source_font), Path(output)
    if version not in HEADERS or not 24 <= font_size <= 64:
        raise ValueError("格式须为 V1 或 V2，字号须在 24 到 64 px 之间")
    if not 16 <= white <= 92 or not 159 <= black <= 239:
        raise ValueError("白色门限须为 16 到 92，黑色门限须为 159 到 239")
    if output.suffix.lower() != ".bin":
        raise ValueError("EDB-BIN 文件后缀必须是 .bin")
    if output.exists():
        if output.samefile(source_font) or (base_v1 and output.samefile(base_v1)):
            raise ValueError("输出文件与输入文件相同")
        if not force:
            raise FileExistsError(f"输出已存在 {output}")
    # 通过文件流打开，兼容 Windows 上的中文路径。
    with source_font.open("rb") as stream:
        face = freetype.Face(stream)
    face.set_pixel_sizes(0, font_size)
    ascender = face.size.ascender >> 6
    codes, missing = select_codes(face, charset, custom, base_v1, version)
    gray = bytes(quantize(i, white, black) for i in range(256))
    extra = (font_size,) if version == 1 else (V2_MAGIC, font_size, V2_CODEC)
    header = HEADERS[version].pack(len(codes), *extra)
    offset = len(header) + len(codes) * ENTRIES[version].size
    entries = bytearray()
    output.parent.mkdir(parents=True, exist_ok=True)
    tmp = tempfile.NamedTemporaryFile(dir=output.parent, suffix=".tmp", delete=False)
    try:
        with tmp:
            tmp.seek(offset)
            for i, cp in enumerate(codes, 1):
                if cancel and cancel.is_set():
                    raise Cancelled()
                *metrics, bitmap = render(face, cp, ascender, white, gray)
                entries.extend(pack_entry(version, cp, metrics, offset, len(bitmap)))
                tmp.write(bitmap)
                offset += len(bitmap)
                if progress and (i % 64 == 0 or i == len(codes)):
                    progress(i, len(codes))
            tmp.seek(0)
            tmp.write(header)
            tmp.write(entries)
        if cancel and cancel.is_set():
            raise Cancelled()
        if not force and output.exists():
            raise FileExistsError(f"输出已存在 {output}")
        os.replace(tmp.name, output)
    finally:
        Path(tmp.name).unlink(missing_ok=True)
    return Result(output, len(codes), missing, offset)
