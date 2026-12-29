"""Tests for panel_update and artifacts_sync / core artifact management."""

from __future__ import annotations

import io
import json
import os
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest import mock

PANEL_DIR = Path(__file__).resolve().parent.parent
if str(PANEL_DIR) not in sys.path:
    sys.path.insert(0, str(PANEL_DIR))

from app import artifacts_sync, core, panel_update


class TestPanelUpdate(unittest.TestCase):
    def test_is_newer(self):
        self.assertTrue(panel_update.is_newer("4.0.7", "4.0.6"))
        self.assertTrue(panel_update.is_newer("v4.1.0", "4.0.9"))
        self.assertFalse(panel_update.is_newer("4.0.6", "4.0.6"))
        self.assertFalse(panel_update.is_newer("4.0.5", "4.0.6"))

    def test_update_command(self):
        self.assertIn("/main/panel/update.sh", panel_update.update_command("release"))
        self.assertIn("/Beta/panel/update.sh", panel_update.update_command("beta"))

    def test_check_update_release_mocked(self):
        fake = {"tag_name": "v4.9.0", "html_url": "https://github.com/yanisplugg/yptun/releases/tag/v4.9.0"}
        with mock.patch.object(artifacts_sync, "_fetch_json", return_value=fake), \
             mock.patch.object(artifacts_sync, "panel_version", return_value="4.0.6"):
            info = panel_update.check_update("release")
        self.assertTrue(info["has_update"])
        self.assertEqual(info["remote"], "4.9.0")
        self.assertEqual(info["channel"], "release")

    def test_check_update_beta_mocked(self):
        def fake_text(url, token=""):
            if "panel/VERSION" in url:
                return "4.0.7"
            return json.dumps({"sha": "abcdef1234567890"})

        with mock.patch.object(panel_update, "_fetch_text", side_effect=fake_text), \
             mock.patch.object(artifacts_sync, "panel_version", return_value="4.0.6"):
            info = panel_update.check_update("beta")
        self.assertTrue(info["has_update"])
        self.assertEqual(info["ref_label"], "Beta (abcdef1)")

    def test_check_update_release_atom_fallback_and_cache(self):
        atom = '<feed><entry><id>tag:github.com,2008:Repository/12345/v4.8.1</id></entry></feed>'
        panel_update._CHECK_CACHE.clear()
        with mock.patch.object(artifacts_sync, "_fetch_json", side_effect=RuntimeError("403 rate limit")), \
             mock.patch.object(panel_update, "_fetch_text", return_value=atom), \
             mock.patch.object(artifacts_sync, "panel_version", return_value="4.0.6"):
            info = panel_update.check_update("release", force=True)
            self.assertTrue(info["has_update"])
            self.assertEqual(info["remote"], "4.8.1")
            self.assertEqual(info["ref_label"], "v4.8.1")
        with mock.patch.object(artifacts_sync, "_fetch_json", side_effect=AssertionError("should use cache")):
            cached = panel_update.check_update("release", force=False)
            self.assertEqual(cached["remote"], "4.8.1")


class TestArtifacts(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_env = os.environ.get("PANEL_DATA")
        os.environ["PANEL_DATA"] = self.tmp.name
        self._dir_patch = mock.patch.object(core, "artifact_dir", return_value=self.tmp.name)
        self._dir_patch.start()

    def tearDown(self):
        self._dir_patch.stop()
        if self.old_env is None:
            os.environ.pop("PANEL_DATA", None)
        else:
            os.environ["PANEL_DATA"] = self.old_env
        self.tmp.cleanup()

    def test_save_list_delete_and_traversal_blocked(self):
        data = b"x" * 2048
        core.save_artifact("snolc-server-linux-amd64.gz", data)
        items = core.list_artifacts()
        self.assertEqual([x["name"] for x in items], ["snolc-server-linux-amd64.gz"])
        self.assertTrue(core.delete_artifact("snolc-server-linux-amd64.gz"))
        self.assertFalse(core.delete_artifact("snolc-server-linux-amd64.gz"))
        self.assertEqual(core.list_artifacts(), [])
        with self.assertRaises(core.PanelError):
            core.delete_artifact("../evil.gz")

    def test_sync_from_github_bundle_arch_filter(self):
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w:gz") as tf:
            for name in ("snolc-server-linux-amd64.gz", "snolc-server-linux-arm64.gz", "ignored.txt"):
                raw = b"z" * 2048
                ti = tarfile.TarInfo(name=name)
                ti.size = len(raw)
                tf.addfile(ti, io.BytesIO(raw))
        bundle_bytes = buf.getvalue()
        fake_release = {
            "tag_name": "v4.0.6",
            "assets": [{"name": "yptun-panel-artifacts-linux.tar.gz", "browser_download_url": "https://example.invalid/bundle.tar.gz"}],
        }
        db = core.connect(os.path.join(self.tmp.name, "test.db"))
        try:
            op = core.Op("test", "admin", "127.0.0.1")
            with mock.patch.object(artifacts_sync, "_resolve_release", return_value=fake_release), \
                 mock.patch.object(artifacts_sync, "_download_bytes", return_value=bundle_bytes), \
                 mock.patch.object(artifacts_sync, "_sync_xray", return_value=[]):
                tag, saved = artifacts_sync.sync_from_github(db, op, tag="v4.0.6", arch_filter="amd64")
            self.assertEqual(tag, "v4.0.6")
            self.assertEqual(saved, ["snolc-server-linux-amd64.gz"])
        finally:
            db.close()

    def test_sync_xray_extracts_elf(self):
        import zipfile
        zbuf = io.BytesIO()
        with zipfile.ZipFile(zbuf, "w") as zf:
            zf.writestr("xray", b"\x7fELF" + os.urandom(4096))
        fake_rel = {"assets": [{"name": "Xray-linux-64.zip", "browser_download_url": "https://example.invalid/xray.zip"}]}
        saved = []
        with mock.patch.object(artifacts_sync, "_fetch_json", return_value=fake_rel), \
             mock.patch.object(artifacts_sync, "_download_bytes", return_value=zbuf.getvalue()):
            saved = artifacts_sync._sync_xray(arch_filter="amd64")
        self.assertEqual(saved, ["xray-server-linux-amd64.gz"])
        self.assertIn("xray-server-linux-amd64.gz", [x["name"] for x in core.list_artifacts()])
        core.delete_artifact("xray-server-linux-amd64.gz")


if __name__ == "__main__":
    unittest.main()
