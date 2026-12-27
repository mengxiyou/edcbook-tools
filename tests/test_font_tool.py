"""EDB-BIN 的二进制契约、命令行和文件保护回归。"""
import os
from pathlib import Path
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import threading
import unittest

APP = Path(__file__).resolve().parents[1] / "apps/font-tool"
sys.path.insert(0, str(APP))
import edb_bin as binfont


def available_font():
    candidates = [Path(os.environ.get("WINDIR", "C:/Windows")) / "Fonts/arial.ttf",
                  Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
                  Path("/System/Library/Fonts/Supplemental/Arial.ttf")]
    if os.environ.get("EDB_TEST_FONT"):
        candidates.insert(0, Path(os.environ["EDB_TEST_FONT"]))
    return next((p for p in candidates if p.is_file()), None)


def entries(path):
    raw = path.read_bytes()
    count, = struct.unpack_from("<I", raw)
    v2 = raw[4:8] == b"FNT2"
    if v2:
        assert raw[9:12] == b"\x02\0\0"
    start, step = (12, 12) if v2 else (5, 20)
    pos = start + step * count
    result = {}
    for i in range(count):
        index = start + i * step
        if v2:
            cp, width, w, h, x, y, addr, length = struct.unpack_from("<HBBBbb3sH", raw, index)
            addr = int.from_bytes(addr, "little")
        else:
            cp, width, w, h, x, y, addr, length, pointer = struct.unpack_from("<HHBBbbIII", raw, index)
            assert pointer == 0
        assert pos == addr and addr + length <= len(raw)
        assert bool(w * h) == bool(length)
        pos += length
        result[cp] = width, w, h, x, y, raw[addr:pos]
    assert pos == len(raw) and count == len(result) and list(result) == sorted(result)
    return result


class CodecTests(unittest.TestCase):
    def test_pixels(self):
        self.assertEqual([binfont.quantize(x) for x in (31, 32, 41, 42, 209, 210, 223, 224)],
                         [15, 13, 13, 12, 1, 0, 0, 0])
        bits = "0" + "10" + "".join(f"11{v:04b}" for v in range(1, 15))
        blob = binfont.encode_bitmap([15, 0, *range(1, 15)])
        self.assertEqual("".join(f"{b:08b}" for b in blob), bits + "0")

    def test_bounds(self):
        self.assertEqual(binfont.custom_codepoints("0x43 - 0x41, U+0045 0x0041"), {65, 66, 67, 69})
        for text in ("", "U+1F600", "0xGG", "0x4E-"):
            with self.assertRaises(ValueError):
                binfont.custom_codepoints(text)
        for off, size in ((1 << 24, 4), (10, 1 << 16)):
            with self.assertRaises(ValueError):
                binfont.pack_entry(2, 65, (18, 1, 1, 0, 0), off, size)
        self.assertEqual(len(binfont.gbk_codepoints()), 21886)

    def test_reject_invalid_v1(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "bad.bin"
            for blob in (b"", struct.pack("<IB", 2, 30), struct.pack("<I4sBB2x", 1, b"FNT2", 38, 2),
                         struct.pack("<IBHHBBbbIII", 1, 30, 65, 1, 1, 1, 0, 0, 25, 2, 0)):
                path.write_bytes(blob)
                with self.assertRaises(ValueError):
                    binfont.read_v1_table(path)


class GenerationTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name)
        src = available_font()
        self.assertIsNotNone(src, "请设置 EDB_TEST_FONT，指向本地包含 ASCII 的可用字体")
        self.src = self.path / "输入字体.ttf"
        self.src.write_bytes(src.read_bytes())

    def test_formats_and_legacy_options(self):
        v1, v2 = self.path / "V1_30.bin", self.path / "V2_30.bin"
        binfont.generate(self.src, v1, version=1, charset="custom", custom="0x20-0x7E", font_size=30)
        result = subprocess.run(
            [sys.executable, str(APP / "main.py"), "--source-font", str(self.src),
             "--output", str(v2), "--font-size", "30", "--base-v1", str(v1)],
            check=True, timeout=45, cwd=self.path, stdout=subprocess.PIPE,
            env={**os.environ, "PYTHONIOENCODING": "cp1252"})
        self.assertIn("128 条", result.stdout.decode("utf-8"))
        old, new = entries(v1), entries(v2)
        self.assertEqual(v1.read_bytes()[4], 30)
        self.assertEqual(v2.read_bytes()[4:10], b"FNT2\x1e\x02")
        self.assertEqual(old, new)
        self.assertEqual(len(old), 128)
        self.assertEqual(len(v1.read_bytes()) - len(v2.read_bytes()), 8 * len(old) - 7)
        self.assertTrue(new[65][-1])
        self.assertTrue(new[32][0] and not new[32][-1])

    def test_cancel_and_collision_do_not_truncate(self):
        output = self.path / "old.bin"
        output.write_bytes(b"old")
        with self.assertRaises(FileExistsError):
            binfont.generate(self.src, output)
        stop = threading.Event()
        with self.assertRaises(binfont.Cancelled):
            binfont.generate(self.src, output, charset="custom", custom="0x41-0x5A",
                             cancel=stop, progress=lambda *_: stop.set(), force=True)
        self.assertEqual(output.read_bytes(), b"old")
        self.assertFalse(list(self.path.glob("*.tmp")))
        with self.assertRaises(ValueError):
            binfont.generate(self.src, output, base_v1=output, force=True)

    def test_missing_and_invalid(self):
        output = self.path / "test.bin"
        for bad in ({"font_size": 65}, {"white": 0}, {"version": 3}, {"charset": "custom", "custom": "U+D800"}):
            with self.assertRaises(ValueError):
                binfont.generate(self.src, output, **bad)
        self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
