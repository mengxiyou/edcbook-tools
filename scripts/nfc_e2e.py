"""Android + PaperMono 实机回归。通过串口验证接收端的实际文件。"""
import argparse
from contextlib import contextmanager
from hashlib import sha256
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time

import reader_e2e
from reader_e2e import Blocked

APP = Path(__file__).resolve().parents[1] / "apps/nfc-android"
PACKAGE = "cn.edcbook.nfc.e2e"
RUNNER = PACKAGE + ".test/android.test.InstrumentationTestRunner"


def find_adb():
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(key):
            adb = Path(os.environ[key]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
            if adb.is_file():
                return str(adb)
    if adb := shutil.which("adb"):
        return adb
    raise Blocked("手机缺少 Android SDK platform-tools 或 adb")


def adb(*args, timeout=12):
    # 设备列表、dumpsys、Instrumentation 堆栈可能包含用户标识，不写入控制台或报告。
    try:
        result = subprocess.run([find_adb(), *args], capture_output=True, timeout=timeout, check=True)
    except (OSError, subprocess.SubprocessError):
        raise RuntimeError("ADB 命令失败或超时，请检查手机连接") from None
    return result.stdout.decode("utf-8", "replace")


def phone_ready(serial):
    try:
        devices = [line.split()[:2] for line in adb("devices").splitlines()
                   if len(line.split()) >= 2 and not line.startswith(("List of devices", "*"))]
        if not serial:
            if len(devices) > 1:
                raise Blocked("ADB 有多个目标，请用 --phone 指定测试手机")
            serial = devices[0][0] if devices else None
        if [serial, "device"] not in devices:
            raise Blocked("测试手机未连接、离线或未授权 ADB")
        shell = ("-s", serial, "shell")
        if serial.startswith("emulator-") or adb(*shell, "getprop", "ro.kernel.qemu").strip() == "1":
            raise Blocked("需要支持 NFC 的实体手机")
        nfc = adb(*shell, "dumpsys", "nfc")
        if not re.search(r"(?im)^\s*mState\s*=\s*(?:on|3)\b", nfc):
            raise Blocked("无法确认手机 NFC 已开启")
        if (re.search(r"mScreenState\s*=\s*(?:ON_LOCKED|OFF_\w+)", nfc)
                or "mWakefulness=Awake" not in adb(*shell, "dumpsys", "power")):
            raise Blocked("请点亮并解锁测试手机")
    except Blocked:
        raise
    except RuntimeError:
        raise Blocked("无法确认手机 ADB 和 NFC 状态") from None
    return serial


def require_ready(state):
    if state.get("page") in (None, "", "none", "locked", "nfc_push"):
        raise Blocked("Mono 未就绪、已锁定或有未退出的推送，不能接管")
    if state.get("sd_mounted") is not True:
        raise Blocked("Mono 未挂载用于保存测试文件的 TF 卡")
    if (any(state.get(k) for k in ("nfc_card", "web", "pager", "cast_active"))
            or type(state.get("nfc_push")) is not bool or type(state.get("nfc_active")) is not bool
            or state["nfc_push"] != state["nfc_active"]):
        raise Blocked("Mono NFC 或网络服务已占用，或固件缺少推送状态")


@contextmanager
def connected(phone, port, firmware, *, preflight=False):
    """先确认手机和指定的 Mono，再启用本轮需要的推送开关。"""
    issues = []
    try:
        phone = phone_ready(phone)
    except Blocked as error:
        issues.append(str(error))
    try:
        serial, source = reader_e2e.config(port, firmware, "Mono")
    except Blocked as error:
        issues.append(str(error))
    if issues:
        raise Blocked("。".join(issues))

    protocol = reader_e2e.load_module(source)
    with reader_e2e.session(serial, protocol, port, "PaperMono") as (client, hello):
        state = client.request("state", timeout=8)
        require_ready(state)
        if preflight:
            yield phone, client
            return
        client.stable(timeout=15)
        if state["page"] == "startup":
            client.request("library", timeout=12)
            client.stable({"page": "library"}, timeout=15)
        enabled_here = not state["nfc_push"]
        if enabled_here:
            client.request("nfc_push", enabled=True, timeout=10)
        phone_error = None
        try:
            client.stable({"nfc_push": True, "nfc_active": True}, timeout=20)
            yield phone, client
        except protocol.E2eError:
            raise
        except RuntimeError as error:
            phone_error = error
            raise
        finally:
            if enabled_here:
                try:
                    client.stable(timeout=15)
                    client.request("nfc_push", enabled=False, timeout=10)
                    client.stable({"nfc_push": False, "nfc_active": False}, timeout=20)
                except (OSError, protocol.E2eError):
                    if phone_error is not None:
                        raise RuntimeError(f"{phone_error}。同时无法确认 Mono 已恢复原推送开关") from None
                    raise


def instrument(phone, case, *extras):
    # -w 等待结束，-r 保留 Android 的原始状态码，便于区分正常结束和截断的控制台输出。
    result = adb("-s", phone, "shell", "am", "instrument", "-w", "-r", "-e", "class",
                 "cn.edcbook.nfc." + case, *extras, RUNNER, timeout=240)
    if "Process crashed" in result:
        raise RuntimeError(case + " 手机测试进程崩溃")
    # am instrument 在断言失败或找不到测试类时也可能返回进程退出码 0。
    summary = re.search(r"(?m)^\s*OK \(([1-9]\d*) tests?\)\s*$", result)
    if (not summary or not re.search(r"(?m)^INSTRUMENTATION_CODE: -1\s*$", result)
            or re.search(r"(?m)^INSTRUMENTATION_STATUS_CODE: -", result)
            or "FAILURES!!!" in result or "INSTRUMENTATION_FAILED" in result):
        raise RuntimeError(case + " 未全部通过，请在设备端检查测试结果")
    return int(summary[1])


def transfer(phone, client):
    phone_ready(phone)
    state = client.request("state", timeout=8)
    require_ready(state)
    if not state["nfc_active"] or state["page"] == "startup":
        raise Blocked("Mono 推送服务尚未就绪")
    run_id = secrets.token_hex(8)
    print("开始实机贴卡传输，校验手机提交确认和 Mono 上的文件。", flush=True)
    if instrument(phone, "MonoTransferTest", "-e", "monoRun", run_id) != 1:
        raise RuntimeError("实机贴卡用例数量异常")
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        # 每条响应都由同一个 Client 验证序号、会话号和开机身份。
        if client.request("state", timeout=5).get("page") == "nfc_push":
            break
        time.sleep(0.4)
    else:
        raise RuntimeError("手机已收到提交确认，但指定的 Mono 未进入推送页")

    # 仅退出本轮推送，恢复常规串口命令后从 TF 卡独立核对实际字节。
    client.stable({"page": "nfc_push"}, timeout=12)
    client.request("key", key="page_prev", timeout=8)
    client.stable({"page": state["page"]}, timeout=15)
    saved = client.request("file_hash", path=f"/book/EDC_E2E_{run_id}.txt", timeout=12)
    expected = "".join(f"EDCBook 贴卡回归 {run_id} / {i}\n" for i in range(64)).encode()
    if saved.get("size") != len(expected) or saved.get("sha256") != sha256(expected).hexdigest():
        raise RuntimeError("Mono 上的文件长度或 SHA-256 不匹配")


def run(phone, port, firmware, *, preflight=False, ui=False):
    with connected(phone, port, firmware, preflight=preflight) as (phone, client):
        if preflight:
            return phone
        base = APP / "app/build/outputs/apk"
        for apk in ("e2e/app-e2e.apk", "androidTest/e2e/app-e2e-androidTest.apk"):
            if "Success" not in adb("-s", phone, "install", "-r", "-t", str(base / apk), timeout=90):
                raise RuntimeError("无法安装隔离的 NFC 测试包")
        if ui:
            print("正在验证手机界面，请保持手机远离标签和 Mono。", flush=True)
            for case in ("EditableImageTest", "NfcForegroundTest"):
                print(f"{case} 通过 {instrument(phone, case)} 项", flush=True)
        transfer(phone, client)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mono-port", required=True, help="PaperMono 的 USB 串口")
    parser.add_argument("--edcbook", type=Path, required=True, help="可信的 edcbook 固件工程")
    parser.add_argument("--phone", help="多台 ADB 设备时指定测试机")
    parser.add_argument("--preflight", action="store_true", help="只读检查两端状态")
    parser.add_argument("--offline", action="store_true", help="使用 Gradle 本地缓存")
    args = parser.parse_args(argv)
    try:
        phone = run(args.phone, args.mono_port, args.edcbook, preflight=True)
        if not args.preflight:
            wrapper = APP / ("gradlew.bat" if os.name == "nt" else "gradlew")
            options = ["--offline"] if args.offline else []
            subprocess.run([wrapper, *options, "-PmonoE2e", ":app:assembleE2e",
                            ":app:assembleE2eAndroidTest"], cwd=APP, timeout=1200, check=True)
            run(phone, args.mono_port, args.edcbook)
    except Blocked as error:
        print(f"[BLOCKED] {error}")
        return 2
    except (OSError, subprocess.SubprocessError):
        print("[FAIL] 请检查 Gradle、JDK 和 Android SDK 环境")
        return 1
    except RuntimeError as error:
        print(f"[FAIL] {error}")
        return 1
    print("[PASS] 双设备预检" if args.preflight else "[PASS] NFC 传输和文件校验")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
