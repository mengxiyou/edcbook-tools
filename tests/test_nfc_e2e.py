"""即使没有 adb、串口库和固件仓库也能验证双设备门槛和结果判定。"""
import contextlib
from hashlib import sha256
import io
from pathlib import Path
import sys
import unittest
from unittest.mock import Mock, call, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import nfc_e2e as e2e

HELLO = {"hardware": "M5 PaperMono", "protocol": 2, "debug_e2e": True}
READY = {"sd_mounted": True, "nfc_push": True, "nfc_active": True, "page": "library"}
RUN = "a0" * 8
CONTENT = "".join(f"EDCBook 贴卡回归 {RUN} / {i}\n" for i in range(64)).encode()
FILE = {"size": len(CONTENT), "sha256": sha256(CONTENT).hexdigest()}
OK = "INSTRUMENTATION_RESULT: stream=\n.\nOK (1 test)\n\nINSTRUMENTATION_CODE: -1\n"


class ConnectionTests(unittest.TestCase):
    def setUp(self):
        self.adb = Mock(side_effect=self.respond)
        self.devices = "phone-1\tdevice\n"
        self.nfc = "mState=on"
        self.qemu = "0"
        self.serial = Mock()
        self.protocol = Mock()
        self.protocol.E2eError = type("E2eError", (RuntimeError,), {})
        self.client = self.protocol.Client.return_value
        self.client.request.side_effect = [HELLO, READY, READY, {"page": "nfc_push"}, {}, FILE]
        self.config = Mock(return_value=(self.serial, "fixture"))
        for stub in (patch.object(e2e, "adb", self.adb), patch.object(e2e.reader_e2e, "config", self.config),
                     patch.object(e2e.reader_e2e, "load_module", return_value=self.protocol),
                     patch.object(e2e.secrets, "token_hex", return_value=RUN)):
            stub.start()
            self.addCleanup(stub.stop)

    def respond(self, *args, **kwargs):
        if args == ("devices",):
            return "List of devices attached\n" + self.devices
        self.assertEqual(args[:2], ("-s", "phone-1"))
        if args[2] == "install":
            return "Success\n"
        if args[3] == "am":
            return OK
        return {"ro.kernel.qemu": self.qemu, "nfc": self.nfc, "power": "mWakefulness=Awake"}[args[-1]]

    def run_live(self):
        with contextlib.redirect_stdout(io.StringIO()):
            e2e.run(None, "test-port", "test-root")

    def assert_no_deployment(self):
        self.assertFalse(any("install" in c.args or "instrument" in c.args for c in self.adb.call_args_list))

    def test_missing_offline_unauthorized_or_ambiguous_phone_never_opens_port(self):
        for self.devices in ("", "phone-1\toffline\n", "phone-1\tunauthorized\n",
                             "phone-1\tdevice\nphone-2\tdevice\n", "emulator-5554\tdevice\n"):
            with self.subTest(devices=self.devices), self.assertRaises(e2e.Blocked):
                self.run_live()
        self.serial.Serial.assert_not_called()
        self.assert_no_deployment()

    def test_emulator_lock_screen_or_nfc_disabled(self):
        for self.qemu, self.nfc in [("1", "mState=on"), ("0", "mState=off"), ("0", "unknown"),
                                    ("0", "mState=on\nmScreenState=ON_LOCKED")]:
            with self.assertRaises(e2e.Blocked):
                self.run_live()
        self.serial.Serial.assert_not_called()
        self.assert_no_deployment()

    def test_missing_mono_blocks_even_with_phone(self):
        self.config.side_effect = e2e.Blocked("Mono 未连接")
        with self.assertRaisesRegex(e2e.Blocked, "Mono"):
            self.run_live()
        self.devices = ""
        with self.assertRaisesRegex(e2e.Blocked, "手机.*Mono"):
            self.run_live()
        self.assert_no_deployment()

    def test_incompatible_hardware_protocol_or_busy_mono(self):
        for field, value in [("hardware", "other"), ("protocol", 1), ("debug_e2e", False),
                             ("page", "nfc_push"), ("page", "none"), ("sd_mounted", False), ("nfc_push", False), ("nfc_active", False)]:
            self.client.request.side_effect = [{**HELLO, field: value}, {**READY, field: value}]
            with self.subTest(field=field), self.assertRaises(e2e.Blocked):
                self.run_live()
        self.assert_no_deployment()
        self.assertEqual(self.protocol.SerialTransport.return_value.close.call_count, 8)

    def test_serial_busy_does_not_launch_or_leak(self):
        self.serial.Serial.return_value.open.side_effect = OSError("private")
        with self.assertRaises(e2e.Blocked) as ctx:
            self.run_live()
        self.assertNotIn("private", str(ctx.exception))
        self.serial.Serial.return_value.close.assert_called_once()
        self.assert_no_deployment()

    def test_preflight_is_read_only_and_selects_exact_phone(self):
        self.devices += "other\tdevice\n"
        self.assertEqual(e2e.run("phone-1", "test-port", "test-root", preflight=True), "phone-1")
        self.assert_no_deployment()
        self.assertEqual(self.client.request.call_args_list, [call("hello", timeout=8), call("state", timeout=8)])
        self.assertFalse(self.serial.Serial.return_value.dtr)
        self.assertFalse(self.serial.Serial.return_value.rts)

    def test_standalone_entry_checks_both_devices_before_build(self):
        args = ["--mono-port", "test-port", "--edcbook", "test-root"]
        with patch.object(e2e.subprocess, "run") as build, contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(e2e.main([*args, "--preflight"]), 0)
            self.devices = ""
            self.assertEqual(e2e.main(args), 2)
            build.assert_not_called()
            self.assert_no_deployment()

    def test_standalone_entry_selects_isolated_variant_and_pins_phone(self):
        with patch.object(e2e, "run", return_value="phone-1") as live, \
                patch.object(e2e.subprocess, "run") as build, contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(e2e.main(["--mono-port", "port", "--edcbook", "fw", "--offline"]), 0)
        self.assertEqual(live.call_args_list, [call(None, "port", Path("fw"), preflight=True),
                                              call("phone-1", "port", Path("fw"))])
        self.assertEqual(build.call_args.args[0][1:], [
            "--offline", "-PmonoE2e", ":app:assembleE2e", ":app:assembleE2eAndroidTest"])

    def test_success_requires_both_receipt_and_page_transition(self):
        self.run_live()
        self.assertEqual([c.args[0] for c in self.client.request.call_args_list],
                         ["hello", "state", "state", "state", "key", "file_hash"])
        self.client.request.assert_called_with("file_hash", path=f"/book/EDC_E2E_{RUN}.txt", timeout=12)
        self.assertEqual(sum("install" in c.args for c in self.adb.call_args_list), 2)
        launch, = [c for c in self.adb.call_args_list if "instrument" in c.args]
        self.assertEqual(launch.args[5:7], ("-w", "-r"))
        self.assertEqual(launch.args[-1], "cn.edcbook.nfc.e2e.test/android.test.InstrumentationTestRunner")
        self.assertIn("cn.edcbook.nfc.MonoTransferTest", launch.args)
        self.assertRegex(launch.args[-2], "^[0-9a-f]{16}$")
        self.protocol.SerialTransport.return_value.close.assert_called_once()

    def test_wrong_file_size_or_digest_rejects_receipt(self):
        for saved in (dict(FILE, sha256="0" * 64), dict(FILE, size=len(CONTENT) - 1)):
            self.client.request.side_effect = [HELLO, READY, READY, {"page": "nfc_push"}, {}, saved]
            with self.assertRaisesRegex(RuntimeError, "SHA-256"):
                self.run_live()

    def test_temporarily_enables_push_and_restores_setting(self):
        disabled = dict(READY, nfc_push=False, nfc_active=False, page="startup")
        self.client.request.side_effect = [HELLO, disabled, {}, {}, READY, {"page": "nfc_push"}, {}, FILE, {}]
        self.run_live()
        self.assertEqual([c.args[0] for c in self.client.request.call_args_list],
                         ["hello", "state", "library", "nfc_push", "state", "state", "key", "file_hash", "nfc_push"])
        self.client.request.assert_called_with("nfc_push", enabled=False, timeout=10)

    def test_unrelated_mono_and_unexpected_reset_do_not_pass(self):
        self.client.request.side_effect = [HELLO, READY, READY, READY]
        with patch.object(e2e.time, "monotonic", side_effect=[0, 1, 20]), patch.object(e2e.time, "sleep"):
            with self.assertRaisesRegex(RuntimeError, "未进入推送页"):
                self.run_live()
        self.client.request.side_effect = [HELLO, READY, READY, self.protocol.E2eError("secret")]
        with self.assertRaisesRegex(RuntimeError, "重启") as ctx:
            self.run_live()
        self.assertNotIn("secret", str(ctx.exception))

    def test_instrumentation_zero_tests_failure_and_truncated_run(self):
        for result in (OK.replace("1 test", "0 tests"), "FAILURES!!!\nINSTRUMENTATION_CODE: -1",
                       "INSTRUMENTATION_STATUS_CODE: -2\n" + OK,
                       OK.replace("-1", "0"), "OK (1 test)\n", "INSTRUMENTATION_FAILED: secret\n" + OK):
            with patch.object(e2e, "adb", return_value=result), self.assertRaises(RuntimeError):
                e2e.instrument("phone-1", "MonoTransferTest")

    def test_phone_crash_and_reader_reset_remain_visible_without_raw_log(self):
        disabled = dict(READY, nfc_push=False, nfc_active=False)
        self.client.request.side_effect = [HELLO, disabled, {}, READY, self.protocol.E2eError("secret")]
        def crash(*args, **kwargs):
            if "instrument" in args:
                return "INSTRUMENTATION_RESULT: shortMsg=Process crashed. secret"
            return self.respond(*args, **kwargs)
        self.adb.side_effect = crash
        with self.assertRaisesRegex(RuntimeError, "手机测试进程崩溃.*Mono") as ctx:
            self.run_live()
        self.assertNotIn("secret", str(ctx.exception))
        self.protocol.SerialTransport.return_value.close.assert_called_once()


if __name__ == "__main__":
    unittest.main()
