"""Self-update check helper for YPtun Panel (release / Beta channels)."""

from __future__ import annotations

import json
import os
import re
import time
import urllib.error
import urllib.request

from app import artifacts_sync, core

CHANNELS = ("release", "beta")
_CHECK_CACHE: dict[tuple[str, str], tuple[float, dict]] = {}
_CACHE_TTL_SEC = 600


def _parse_ver(v: str) -> tuple[int, ...]:
    clean = v.strip().lstrip("vV")
    parts: list[int] = []
    for chunk in clean.split("."):
        digits = ""
        for ch in chunk:
            if ch.isdigit():
                digits += ch
            else:
                break
        if digits:
            parts.append(int(digits))
        else:
            break
    return tuple(parts)


def is_newer(remote: str, current: str) -> bool:
    r = _parse_ver(remote)
    c = _parse_ver(current)
    if not r or not c:
        return bool(remote.strip() and remote.strip() != current.strip())
    return r > c


def update_command(channel: str = "release", repo: str = "") -> str:
    ch = "beta" if (channel or "").strip().lower() == "beta" else "release"
    branch = "Beta" if ch == "beta" else "main"
    repo_name = (repo or os.environ.get("YPTUN_GITHUB_REPO", artifacts_sync.DEFAULT_REPO)).strip()
    return f"curl -fsSL https://raw.githubusercontent.com/{repo_name}/{branch}/panel/update.sh | sudo bash -s -- {ch}"


def _fetch_text(url: str, token: str = "") -> str:
    headers = {"User-Agent": f"YPtun-Panel/{artifacts_sync.panel_version()}"}
    tok = (token or os.environ.get("GITHUB_TOKEN", "") or os.environ.get("YPTUN_GITHUB_TOKEN", "")).strip()
    if tok and "api.github.com" in url:
        headers["Authorization"] = f"Bearer {tok}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=15) as resp:
        return resp.read().decode("utf-8").strip()


def _fetch_latest_from_atom(repo_name: str, token: str = "") -> tuple[str, str]:
    """Fallback через Atom-ленту GitHub (работает без лимитов GitHub REST API)."""
    feed = _fetch_text(f"https://github.com/{repo_name}/releases.atom", token=token)
    m = re.search(r"<id>tag:github\.com,2008:Repository/\d+/([^<]+)</id>", feed)
    if m:
        tag = m.group(1).strip()
        return tag, f"https://github.com/{repo_name}/releases/tag/{tag}"
    return "", ""


def check_update(channel: str = "release", repo: str = "", token: str = "", force: bool = True) -> dict:
    ch = (channel or "release").strip().lower()
    if ch not in CHANNELS:
        ch = "release"
    repo_name = (repo or os.environ.get("YPTUN_GITHUB_REPO", artifacts_sync.DEFAULT_REPO)).strip()
    cache_key = (ch, repo_name)
    if not force:
        cached = _CHECK_CACHE.get(cache_key)
        if cached and time.time() - cached[0] < _CACHE_TTL_SEC:
            return cached[1]
    current = artifacts_sync.panel_version()

    try:
        if ch == "beta":
            remote_version = _fetch_text(
                f"https://raw.githubusercontent.com/{repo_name}/Beta/panel/VERSION",
                token=token,
            ).lstrip("vV")
            commit_sha = ""
            try:
                commit_raw = _fetch_text(
                    f"https://api.github.com/repos/{repo_name}/commits/Beta",
                    token=token,
                )
                commit_sha = (json.loads(commit_raw).get("sha") or "")[:7]
            except Exception:
                commit_sha = ""
            ref_label = f"Beta ({commit_sha})" if commit_sha else "Beta"
            html_url = f"https://github.com/{repo_name}/tree/Beta/panel"
        else:
            ref_label = ""
            html_url = ""
            remote_version = ""
            try:
                release = artifacts_sync._fetch_json(
                    f"https://api.github.com/repos/{repo_name}/releases/latest",
                    token=token,
                )
                ref_label = (release.get("tag_name") or "").strip()
                remote_version = ref_label.lstrip("vV")
                html_url = release.get("html_url") or f"https://github.com/{repo_name}/releases/latest"
            except Exception:
                atom_tag, atom_url = _fetch_latest_from_atom(repo_name, token=token)
                if not atom_tag:
                    raise
                ref_label = atom_tag
                remote_version = atom_tag.lstrip("vV")
                html_url = atom_url
    except urllib.error.HTTPError as e:
        raise core.PanelError("github_error", f"GitHub API вернул HTTP {e.code} при проверке обновлений", 502) from e
    except Exception as e:
        raise core.PanelError("github_error", f"Не удалось проверить обновления панели: {e}", 502) from e

    info = {
        "channel": ch,
        "current": current,
        "remote": remote_version,
        "ref_label": ref_label or f"v{remote_version}",
        "has_update": is_newer(remote_version, current),
        "command": update_command(ch, repo_name),
        "url": html_url,
    }
    _CHECK_CACHE[cache_key] = (time.time(), info)
    return info
