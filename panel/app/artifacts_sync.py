"""Sync Linux server core artifacts into the panel from GitHub releases."""

from __future__ import annotations

import gzip
import io
import json
import os
import re
import tarfile
import urllib.error
import urllib.request
import zipfile

from app import core

DEFAULT_REPO = "yanisplugg/yptun"
XRAY_REPO = "XTLS/Xray-core"
XRAY_ASSETS = {"amd64": "Xray-linux-64.zip", "arm64": "Xray-linux-arm64-v8a.zip"}
GZ_ARTIFACT_RE = re.compile(r"^([A-Za-z0-9][A-Za-z0-9._-]*-linux-(amd64|arm64)\.gz)$")


def panel_version() -> str:
    for candidate in (
        os.path.join(os.path.dirname(os.path.dirname(__file__)), "VERSION"),
        "/srv/VERSION",
    ):
        if os.path.isfile(candidate):
            with open(candidate, "r", encoding="utf-8") as f:
                v = f.read().strip()
                if v:
                    return v.lstrip("vV")
    return os.environ.get("YPTUN_PANEL_VERSION", "4.0.6").strip().lstrip("vV")


def _gh_headers(token: str = "") -> dict[str, str]:
    headers = {
        "User-Agent": f"YPtun-Panel/{panel_version()}",
        "Accept": "application/vnd.github+json",
    }
    tok = (token or os.environ.get("GITHUB_TOKEN", "") or os.environ.get("YPTUN_GITHUB_TOKEN", "")).strip()
    if tok:
        headers["Authorization"] = f"Bearer {tok}"
    return headers


def _fetch_json(url: str, token: str = "") -> dict:
    req = urllib.request.Request(url, headers=_gh_headers(token))
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _download_bytes(url: str, token: str = "", timeout: int = 180) -> bytes:
    headers = {"User-Agent": f"YPtun-Panel/{panel_version()}"}
    if token and "api.github.com" in url:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read()


def _resolve_release(repo: str, tag: str, token: str = "") -> dict:
    clean_tag = tag.strip()
    if clean_tag:
        norm = clean_tag if clean_tag.startswith("v") else f"v{clean_tag}"
        try:
            return _fetch_json(f"https://api.github.com/repos/{repo}/releases/tags/{norm}", token)
        except urllib.error.HTTPError as e:
            if e.code == 404 and norm != clean_tag:
                return _fetch_json(f"https://api.github.com/repos/{repo}/releases/tags/{clean_tag}", token)
            raise

    version = panel_version()
    for candidate in (f"v{version}", version):
        try:
            return _fetch_json(f"https://api.github.com/repos/{repo}/releases/tags/{candidate}", token)
        except urllib.error.HTTPError as e:
            if e.code != 404:
                raise
    return _fetch_json(f"https://api.github.com/repos/{repo}/releases/latest", token)


def sync_from_github(
    conn,
    actor: str,
    tag: str = "",
    arch_filter: str = "all",
    repo: str = "",
    token: str = "",
) -> tuple[str, list[str]]:
    repo = (repo or os.environ.get("YPTUN_GITHUB_REPO", DEFAULT_REPO)).strip()
    arch_filter = (arch_filter or "all").strip().lower()
    if arch_filter not in ("all", "amd64", "arm64"):
        arch_filter = "all"

    try:
        release = _resolve_release(repo, tag, token)
    except urllib.error.HTTPError as e:
        raise core.PanelError("github_error", f"GitHub API вернул HTTP {e.code} для {repo}", 502) from e
    except Exception as e:
        raise core.PanelError("github_error", f"Не удалось получить релиз с GitHub: {e}", 502) from e

    rel_tag = release.get("tag_name") or tag or f"v{panel_version()}"
    assets = release.get("assets") or []
    saved: list[str] = []

    bundle = next(
        (a for a in assets if re.match(r"^yptun-panel-artifacts-linux.*\.tar\.gz$", a.get("name", ""))),
        None,
    )
    if bundle:
        raw = _download_bytes(bundle["browser_download_url"], token, timeout=300)
        with tarfile.open(fileobj=io.BytesIO(raw), mode="r:gz") as tf:
            for member in tf.getmembers():
                if not member.isfile():
                    continue
                base = os.path.basename(member.name)
                m = GZ_ARTIFACT_RE.match(base)
                if not m:
                    continue
                if arch_filter != "all" and m.group(2) != arch_filter:
                    continue
                extracted = tf.extractfile(member)
                if extracted is None:
                    continue
                data = extracted.read()
                core.save_artifact(base, data)
                saved.append(base)

    for asset in assets:
        name = asset.get("name", "")
        m = GZ_ARTIFACT_RE.match(name)
        if not m:
            continue
        if arch_filter != "all" and m.group(2) != arch_filter:
            continue
        if name in saved:
            continue
        data = _download_bytes(asset["browser_download_url"], token, timeout=180)
        core.save_artifact(name, data)
        saved.append(name)

    saved += _sync_xray(token, arch_filter)

    if not saved:
        raise core.PanelError(
            "no_panel_artifacts",
            f"В релизе {rel_tag} нет серверного пакета yptun-panel-artifacts-linux.tar.gz или *-linux-*.gz. "
            "Запустите workflow panel-artifacts.yml для этой версии или загрузите файлы вручную.",
            404,
        )

    core._audit(conn, actor, "sync_github_artifacts", None, None, {"tag": rel_tag, "count": len(saved), "arch": arch_filter})
    return rel_tag, sorted(saved)


def _sync_xray(token: str = "", arch_filter: str = "all") -> list[str]:
    """Скачивает Xray-core из релизов XTLS/Xray-core и сохраняет как xray-server-linux-<arch>.gz."""
    try:
        rel = _fetch_json(f"https://api.github.com/repos/{XRAY_REPO}/releases/latest", token)
    except Exception:
        return []
    urls = {a.get("name"): a.get("browser_download_url") for a in rel.get("assets") or []}
    saved: list[str] = []
    for arch, zip_name in XRAY_ASSETS.items():
        if arch_filter != "all" and arch != arch_filter:
            continue
        url = urls.get(zip_name)
        if not url:
            continue
        try:
            raw = _download_bytes(url, token, timeout=300)
            with zipfile.ZipFile(io.BytesIO(raw)) as zf:
                member = next(n for n in zf.namelist() if n == "xray" or n.endswith("/xray"))
                data = zf.read(member)
            if data[:4] != b"\x7fELF":
                continue
            core.save_artifact(f"xray-server-linux-{arch}.gz", gzip.compress(data, 9))
            saved.append(f"xray-server-linux-{arch}.gz")
        except Exception:
            continue
    return saved
