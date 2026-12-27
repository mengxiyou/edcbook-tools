import asyncio
import importlib.util
import io
import json
from pathlib import Path
import queue
import sys
import tempfile
import threading
import unittest
from unittest.mock import Mock, patch

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]


def module(name, relative_path):
    spec = importlib.util.spec_from_file_location(name, ROOT / relative_path)
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


gray = module("gray16", "tools/gray16/gray16.py")
caster = module("caster", "apps/caster/main.py")


class CasterTests(unittest.TestCase):
    def test_levels(self):
        proc = caster.ScreenProcessor(8, 8)
        for value, expected in ((0, 0), (100, 6), (179, 6), (180, 15), (255, 15)):
            img = np.full((8, 8, 3), value, np.uint8)
            self.assertEqual(set(proc.quantize(img, 0).flat), {expected})
            self.assertLessEqual(set(proc.quantize(img, 1).flat), {0, 15})

    def test_diff_against_last_white_and_black(self):
        proc = caster.ScreenProcessor(8, 8)
        for mode, groups, bitmap in [(0, 16, 2), (1, 8, 1)]:
            white = np.full((8, 8), 15, np.uint8)
            black = np.zeros_like(white)
            proc.reset_last_to_white()
            self.assertEqual(proc.diff(white, mode), (bytes(bitmap), 0))
            self.assertEqual(proc.diff(black, mode), (b"\xff" * bitmap + bytes(groups), groups))
            self.assertEqual(proc.forced_diff(black, mode), (caster.DIFF_FROM_BLACK, bytes(bitmap)))
            self.assertEqual(proc.forced_diff(white, mode), (caster.DIFF_FROM_WHITE, bytes(bitmap)))
            single = white.copy()
            single[0, -1] = 0
            data, count = proc.diff(single, mode)
            self.assertEqual(count, 1)
            self.assertEqual(data, b"\x80" + bytes(bitmap - 1) + (b"\x7f" if mode else b"\x2a"))

    def test_mapping(self):
        proc = caster.ScreenProcessor(540, 960)
        self.assertEqual(proc.scale_coords(270, 480, (0, 0, 540, 960)), (270, 480))
        self.assertEqual(proc.scale_coords(0, 0, (10, 10, 970, 550)), (10, 549))


class MockSocket:
    def __init__(self, offset=0):
        self.messages = asyncio.Queue()
        self.offset = offset

    async def send(self, data):
        message = json.loads(data)
        self.messages.put_nowait(json.dumps({"type": "ack", "seq": message["seq"] + self.offset}))

    async def close(self):
        self.messages.put_nowait(None)

    def __aiter__(self):
        return self

    async def __anext__(self):
        message = await self.messages.get()
        if message is None:
            raise StopAsyncIteration
        return message


class CasterConnectionTests(unittest.IsolatedAsyncioTestCase):
    """用内存队列代替网络和 Tk，不启动截图线程或操作真实鼠标。"""
    def setUp(self):
        self.app = app = caster.App.__new__(caster.App)
        app._closing = app.connected = app.is_capturing = False
        app._seq_counter = app.mode = 0
        app._pending_seq = app._mode_task = app.ws = None
        app._seq_lock = threading.Lock()
        app.lock = threading.Lock()
        app.gui_queue = queue.Queue()
        app.conn_status_var = Mock()
        app.refresh_btn = Mock()
        app._on_connected = Mock()
        app._on_disconnected = Mock()
        app._on_connect_failed = Mock()
        app.start_capture = Mock()

    def dispatch(self):
        item = self.app.gui_queue.get_nowait()
        if callable(item):
            item()
        else:
            callback, args, kwargs = item
            callback(*args, **kwargs)

    async def connect(self, socket):
        async def fake(*args, **kwargs):
            if isinstance(socket, Exception):
                raise socket
            return socket

        with patch.object(caster, "connect", fake):
            await self.app._async_connect("ws://mock/")

    async def test_immediate_ack(self):
        ws = MockSocket()
        task = asyncio.create_task(self.connect(ws))
        try:
            async def handshake():
                while self.app.gui_queue.qsize() < 2 and not task.done():
                    await asyncio.sleep(0)
            await asyncio.wait_for(handshake(), timeout=1)
            self.dispatch()
            self.dispatch()
            self.app.start_capture.assert_called_once_with(0)
        finally:
            await ws.close()
            await asyncio.wait_for(task, 1)

    async def test_unrelated_ack_never_starts_capture(self):
        with patch.object(caster, "MODE_TIMEOUT", 0.03):
            await asyncio.wait_for(self.connect(MockSocket(offset=1)), 1)
        self.dispatch()
        self.dispatch()
        self.app._on_disconnected.assert_called_once_with("Mode ACK timeout")
        self.app.start_capture.assert_not_called()

    async def test_error_survives_gui_dispatch(self):
        await self.connect(OSError("connection refused"))
        self.dispatch()
        self.app._on_connect_failed.assert_called_once_with("connection refused")
        self.assertTrue(self.app.gui_queue.empty())

    async def test_frame_ack_arriving_before_send_returns(self):
        app = self.app
        app.is_capturing = True
        app._mode_seq = 10
        app._frame_send_count = 0
        app._async_ack_event = asyncio.Event()
        app._record_frame_send = Mock()
        app.proc = Mock()

        async def send(payload):
            seq = int.from_bytes(payload[:2], "little")
            await app._handle_msg(json.dumps({"type": "ack", "seq": seq}))

        app.ws = Mock(send=send)
        for full in (True, False):
            await asyncio.wait_for(app._send_frame(app.ws, "frame", 1, b"", full=full), 0.5)
        self.assertEqual(app.proc.update_last_frame.call_count, 2)
        app._record_frame_send.assert_called_once()

    async def test_control_requires_consent_and_live_capture(self):
        app = self.app
        app.mouse = Mock()
        app.connected = app.is_capturing = True
        app.control_var = Mock()
        app.control_var.get.return_value = False
        app._perform_click(11, 15)
        app._perform_scroll(1, 2)
        app.mouse.click.assert_not_called()
        app.mouse.scroll.assert_not_called()
        app.control_var.get.return_value = True
        app._perform_click(11, 15)
        app._perform_scroll(1, 2)
        app.connected = False
        app._perform_click(20, 25)
        app._perform_scroll(2, 3)
        app.mouse.click.assert_called_once()
        app.mouse.scroll.assert_called_once_with(1, 2)
        self.assertEqual(app.mouse.position, (11, 15))


class GrayTests(unittest.TestCase):
    def test_gray_and_alpha(self):
        for amount in (1, 8, 256):
            image = Image.new("RGBA", (16, 16))
            image.putdata([(i, 255 - i, i // 2, 255 - (i % amount)) for i in range(256)])
            with Image.open(io.BytesIO(gray.encode(image))) as encoded:
                gray.validate(encoded)
                self.assertEqual(image.getchannel("A").tobytes(), encoded.convert("RGBA").getchannel("A").tobytes())
                self.assertEqual(image.size, encoded.size)

    def test_file_protection(self):
        with tempfile.TemporaryDirectory() as folder:
            src = Path(folder) / "source.png"
            dest = Path(folder) / "output.png"
            Image.new("RGB", (2, 3), "red").save(src)
            with Image.open(src) as image, self.assertRaises(ValueError):
                gray.validate(image)
            with self.assertRaises(ValueError):
                gray.convert(src, src, force=True)
            self.assertGreater(gray.convert(src, dest), 0)
            with self.assertRaises(FileExistsError):
                gray.convert(src, dest)


if __name__ == "__main__":
    unittest.main()
