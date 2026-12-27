from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]


class ReleaseTests(unittest.TestCase):
    def test_android_project_license(self):
        for app in ("nfc-android", "flash-android"):
            path = ROOT / "apps" / app / "app/src/main/assets/licenses/EDCBook-Tools.txt"
            self.assertEqual(path.read_bytes(), (ROOT / "LICENSE").read_bytes(), app)
