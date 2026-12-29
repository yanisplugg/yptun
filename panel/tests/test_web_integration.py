"""FastAPI integration tests for YPtun Panel routes."""

from __future__ import annotations

import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

PANEL_DIR = Path(__file__).resolve().parent.parent
if str(PANEL_DIR) not in sys.path:
    sys.path.insert(0, str(PANEL_DIR))

try:
    from fastapi.testclient import TestClient
    from app import core, panel_update, web
    HAS_FASTAPI = True
except ModuleNotFoundError:
    HAS_FASTAPI = False


@unittest.skipUnless(HAS_FASTAPI, "fastapi is not installed in this environment")
class TestWebIntegration(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmp.name, "panel.db")
        os.environ["PANEL_DATA"] = self.tmp.name
        os.environ["PANEL_SECRET"] = "a" * 32
        os.environ["PANEL_SESSION_SECRET"] = "b" * 32
        os.environ["PANEL_PUBLIC_URL"] = "https://panel.example.test"
        conn = core.connect(self.db_path)
        conn.execute(
            "INSERT INTO admins(login, password_hash, role, created_at) VALUES(?,?,?,?)",
            ("admin", core.hash_password("StrongTestPass!123"), "admin", core.now()),
        )
        conn.commit()
        conn.close()
        self.app = web.create_app(db_path=self.db_path)
        self.client = TestClient(self.app)
        resp = self.client.post(
            "/admin/login",
            data={"login": "admin", "password": "StrongTestPass!123"},
            follow_redirects=False,
        )
        self.assertEqual(resp.status_code, 303)

    def tearDown(self):
        os.environ.pop("PANEL_DATA", None)
        self.tmp.cleanup()

    def test_health(self):
        r = self.client.get("/api/v1/health")
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.json()["ok"], True)

    def test_import_link_single_and_preview_and_bad_port(self):
        link = "tuic://11111111-2222-4333-8444-555555555555:pw@tuic.example.com:443?congestion_control=bbr&udp_relay_mode=native#EU-TUIC"
        r = self.client.post("/admin/nodes/import-link", data={"links": link}, follow_redirects=False)
        self.assertEqual(r.status_code, 303)
        self.assertIn("/admin/nodes/", r.headers["location"])
        node_url = r.headers["location"]
        page = self.client.get(node_url)
        self.assertEqual(page.status_code, 200)
        self.assertIn("tuic://", page.text)
        self.assertIn("Предпросмотр ссылки", page.text)

        bad = self.client.post(
            f"{node_url}/settings",
            data={"name": "EU-TUIC", "host": "tuic.example.com", "port": "99999", "enabled": "1"},
        )
        self.assertEqual(bad.status_code, 400)

    def test_import_link_batch_dedup(self):
        links = "\n".join([
            "ss://YWVzLTI1Ni1nY206cHc=@ss.example.com:8388#SameName",
            "hysteria2://pw@hy.example.com:443?sni=hy.example.com#SameName",
        ])
        r = self.client.post("/admin/nodes/import-link", data={"links": links}, follow_redirects=False)
        self.assertEqual(r.status_code, 303)
        self.assertEqual(r.headers["location"], "/admin/nodes")
        nodes_page = self.client.get("/admin/nodes")
        self.assertIn("SameName", nodes_page.text)
        self.assertIn("SameName #2", nodes_page.text)

    def test_artifacts_matrix_upload_delete_and_panel_update_check(self):
        upload = self.client.post(
            "/admin/artifacts",
            files={"file": ("snolc-server-linux-amd64.gz", b"a" * 2048, "application/gzip")},
            follow_redirects=False,
        )
        self.assertEqual(upload.status_code, 303)
        art_page = self.client.get("/admin/artifacts")
        self.assertEqual(art_page.status_code, 200)
        self.assertIn("Готовность ядер", art_page.text)
        self.assertIn("snolc-server-linux-amd64.gz", art_page.text)

        fake_info = {
            "channel": "beta",
            "current": "4.0.6",
            "remote": "4.0.7",
            "ref_label": "Beta (abc1234)",
            "has_update": True,
            "command": panel_update.update_command("beta"),
            "url": "https://github.com/yanisplugg/yptun/tree/Beta/panel",
        }
        with mock.patch.object(panel_update, "check_update", return_value=fake_info):
            chk = self.client.post("/admin/panel/check-update", data={"channel": "beta"}, follow_redirects=True)
        self.assertEqual(chk.status_code, 200)
        self.assertIn("Beta (abc1234)", chk.text)

        dele = self.client.post(
            "/admin/artifacts/delete",
            data={"name": "snolc-server-linux-amd64.gz"},
            follow_redirects=False,
        )
        self.assertEqual(dele.status_code, 303)
        self.assertEqual(core.list_artifacts(), [])


if __name__ == "__main__":
    unittest.main()
