"""复用指定 edcbook 工作树的 E2E v2 串口协议。禁止自动探测其他端口或输出原始设备日志。"""
from contextlib import contextmanager
import importlib.util
import os
from pathlib import Path


class Blocked(RuntimeError):
    """实机前置条件不满足。"""


def config(port, firmware, name):
    if not port:
        raise Blocked(f"未指定 {name} 的 USB 串口")
    try:
        import serial
        from serial.tools import list_ports
    except ImportError:
        raise Blocked("实机检查需要 pyserial 3.5") from None
    if not any(p.device == port for p in list_ports.comports()):
        raise Blocked(f"指定的 {name} 串口未连接")
    source = Path(firmware) / "test/e2e/protocol.py" if firmware else None
    if not source or not source.is_file():
        raise Blocked("请用 --edcbook 指向可信的 edcbook 工程，需含 test/e2e/protocol.py")
    return serial, source


def load_module(source):
    spec = importlib.util.spec_from_file_location(source.stem, source)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


@contextmanager
def session(serial, protocol, port, model):
    with open(os.devnull, "w", encoding="utf-8") as log:
        link = serial.Serial(port=None, baudrate=115200, timeout=0.1, write_timeout=2)
        link.dtr = link.rts = False
        link.port = port
        transport = None
        try:
            try:
                link.open()
                transport = protocol.SerialTransport(link, log, background=True)
                client = protocol.Client(transport)
                hello = client.request("hello", timeout=8)
                if (hello.get("hardware") != "M5 " + model or hello.get("protocol") != 2
                        or hello.get("debug_e2e") is not True):
                    raise Blocked(f"串口目标不是启用 E2E v2 的 {model}")
            except (OSError, protocol.E2eError):
                raise Blocked(f"{model} 握手失败，请检查串口和 Debug E2E v2 固件") from None
            try:
                yield client, hello
            except (OSError, protocol.E2eError):
                raise RuntimeError(f"{model} 断开、重启或 E2E 响应异常") from None
        finally:
            if transport:
                transport.close()
            else:
                link.close()
