"""Расширение панели по образцу Remnawave: статистика узлов и трафика, хосты, несколько групп
у пользователя, профили подписки, биллинг, API-токены, администраторы, вебхуки и уведомления.

Всё добавлено поверх прежней схемы (новые таблицы и столбцы), старые данные и API не меняются.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import queue
import re
import secrets
import shlex
import threading
import urllib.request
import uuid as uuidlib
import httpx
from zoneinfo import ZoneInfo
from datetime import timedelta

from . import core, protocols
from .core import GIB, Op, PanelError, add_months, iso, parse, run_op, utcnow

ONLINE_SEC = 90          # узел считается живым, если агент выходил на связь не позже
ACTIVE_SEC = 300         # «в сети»: запрос подписки или отчёт узла о пользователе
STATUSES = ("active", "limited", "expired", "disabled")

SCHEMA = """
CREATE TABLE IF NOT EXISTS node_usage(node_id INTEGER NOT NULL, day TEXT NOT NULL,
  bytes_in INTEGER NOT NULL DEFAULT 0, bytes_out INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(node_id, day));
CREATE TABLE IF NOT EXISTS user_squads(user_id TEXT NOT NULL, group_code TEXT NOT NULL, PRIMARY KEY(user_id, group_code));
CREATE TABLE IF NOT EXISTS hosts(id INTEGER PRIMARY KEY, node_id INTEGER NOT NULL, remark TEXT NOT NULL,
  address TEXT NOT NULL DEFAULT '', port INTEGER NOT NULL DEFAULT 0, override TEXT NOT NULL DEFAULT '{}',
  tags TEXT NOT NULL DEFAULT '', description TEXT NOT NULL DEFAULT '', hidden INTEGER NOT NULL DEFAULT 0,
  disabled INTEGER NOT NULL DEFAULT 0, sort INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS providers(id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL, login_url TEXT NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS bills(id INTEGER PRIMARY KEY, node_id INTEGER, name TEXT NOT NULL DEFAULT '', provider_id INTEGER NOT NULL,
  amount REAL NOT NULL DEFAULT 0, period_months INTEGER NOT NULL DEFAULT 1, next_billing_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS bill_history(id INTEGER PRIMARY KEY, provider_id INTEGER NOT NULL, bill_id INTEGER,
  amount REAL NOT NULL, billed_at TEXT NOT NULL, note TEXT NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS sub_requests(id INTEGER PRIMARY KEY, user_id TEXT NOT NULL, ts TEXT NOT NULL,
  ip TEXT, ua TEXT, hwid TEXT);
CREATE INDEX IF NOT EXISTS sub_requests_user ON sub_requests(user_id, id);
CREATE TABLE IF NOT EXISTS sub_profiles(id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL, title TEXT NOT NULL DEFAULT '',
  interval_h INTEGER NOT NULL DEFAULT 0, support_url TEXT NOT NULL DEFAULT '', announce TEXT NOT NULL DEFAULT '',
  headers TEXT NOT NULL DEFAULT '{}');
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS webhooks(id INTEGER PRIMARY KEY, url TEXT NOT NULL, secret TEXT NOT NULL DEFAULT '',
  events TEXT NOT NULL DEFAULT '*', enabled INTEGER NOT NULL DEFAULT 1, last_status TEXT NOT NULL DEFAULT '', last_at TEXT);
CREATE TABLE IF NOT EXISTS sent_events(key TEXT PRIMARY KEY, ts TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS servers(id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL, host TEXT NOT NULL,
  enabled INTEGER NOT NULL DEFAULT 1, country TEXT NOT NULL DEFAULT '', provider_id INTEGER, tags TEXT NOT NULL DEFAULT '',
  note TEXT NOT NULL DEFAULT '', traffic_limit_bytes INTEGER NOT NULL DEFAULT 0, traffic_used_bytes INTEGER NOT NULL DEFAULT 0,
  traffic_reset_day INTEGER NOT NULL DEFAULT 1, multiplier REAL NOT NULL DEFAULT 1.0, notify_percent INTEGER NOT NULL DEFAULT 0,
  sort INTEGER NOT NULL DEFAULT 0, connected INTEGER NOT NULL DEFAULT 0, stats TEXT NOT NULL DEFAULT '{}', stats_at TEXT,
  last_seen TEXT, last_reset_month TEXT NOT NULL DEFAULT '', created_at TEXT NOT NULL);
"""

DEFAULTS = {"brand": "YPtun Panel", "sub_title": "YPtun", "sub_interval": "6", "sub_public_url": "",
            "sub_support_url": "", "sub_announce": "", "sub_web_url": "", "sub_logo_url": "", "hwid_enabled": "1", "sub_encrypt": "0",
            "sub_merge_remnawave": "0", "sub_remnawave_hosts": "",
            "sub_routing_mode": "off", "sub_routing_name": "Россия напрямую",
            "sub_routing_direct_sites": "", "sub_routing_direct_ip": "",
            "sub_routing_block_sites": "", "sub_routing_block_ip": "",
            "sub_routing_raw": "",
            "remark_expired": "срок подписки истёк", "remark_limited": "исчерпан лимит трафика",
            "remark_disabled": "доступ заблокирован", "remark_devices": "достигнут лимит устройств", "tz": "Europe/Moscow",
            "tg_token": "", "tg_chat": "", "expiry_warn_days": "3", "usage_keep_days": "400"}


def _decode_subscription_body(body: str) -> list[str]:
    """Accept both plain URI lists and the usual base64 Remnawave response."""
    text = body.strip()
    if text and "://" not in text:
        try:
            raw = base64.b64decode("".join(text.split()), validate=True).decode("utf-8")
            if "://" in raw:
                text = raw
        except (ValueError, UnicodeDecodeError):
            pass
    return [line.strip() for line in text.splitlines() if line.strip()]


def _happ_subscription_descriptions(body: str) -> dict[str, str]:
    """Extract Remnawave's own remarks/serverDescription pairs from Happ JSON."""
    text = str(body or "").strip()
    if text and not text.startswith(("{", "[")):
        try:
            text = base64.b64decode("".join(text.split()), validate=False).decode("utf-8", "replace")
        except (ValueError, UnicodeDecodeError):
            return {}
    try:
        root = json.loads(text)
    except (ValueError, TypeError):
        return {}
    found: dict[str, str] = {}

    def walk(value):
        if isinstance(value, str):
            nested = value.strip()
            if nested.startswith(("{", "[")):
                try:
                    walk(json.loads(nested))
                except (ValueError, TypeError):
                    pass
        elif isinstance(value, dict):
            name = str(value.get("remarks") or "").strip()
            meta = value.get("meta") if isinstance(value.get("meta"), dict) else {}
            description = str(value.get("serverDescription") or meta.get("serverDescription") or "").strip()
            if name and description:
                found[name] = description
            for child in value.values():
                walk(child)
        elif isinstance(value, list):
            for child in value:
                walk(child)

    walk(root)
    return found


def remnawave_host_rules(value: str) -> dict[str, tuple[int, str]]:
    rules = {}
    for index, raw in enumerate(str(value or "").splitlines()):
        name, sep, description = raw.partition("|")
        name = name.strip()
        if name and name not in rules:
            rules[name] = (index, description.strip() if sep else "")
    return rules


_REMNA_COUNTRIES = {
    "EU": "Европа", "AM": "Армения", "AT": "Австрия", "AU": "Австралия", "BE": "Бельгия",
    "BG": "Болгария", "BY": "Беларусь", "CA": "Канада", "CH": "Швейцария", "CZ": "Чехия",
    "DE": "Германия", "DK": "Дания", "EE": "Эстония", "ES": "Испания", "FI": "Финляндия",
    "FR": "Франция", "GB": "Великобритания", "GR": "Греция", "HK": "Гонконг", "HR": "Хорватия",
    "HU": "Венгрия", "IE": "Ирландия", "IL": "Израиль", "IN": "Индия", "IS": "Исландия",
    "IT": "Италия", "JP": "Япония", "KZ": "Казахстан", "LT": "Литва", "LV": "Латвия",
    "MX": "Мексика", "NL": "Нидерланды", "NO": "Норвегия", "PL": "Польша", "PT": "Португалия",
    "RO": "Румыния", "RS": "Сербия", "RU": "Россия", "SE": "Швеция", "SG": "Сингапур",
    "SI": "Словения", "SK": "Словакия", "TH": "Таиланд", "TR": "Турция", "UA": "Украина",
    "US": "США", "AE": "ОАЭ",
}


def remnawave_host_description(name: str) -> str:
    """Return the client-facing description for Remnawave's stock host names."""
    text = str(name or "").strip()
    if text.startswith("\u23f3") or "\u041e\u0441\u0442\u0430\u043b\u043e\u0441\u044c" in text:
        return "\U0001f4dc \u041f\u0440\u043e\u0434\u043b\u0435\u043d\u0438\u0435"
    if "VPN" in text:
        return "\u267e\ufe0f\u0411\u0415\u0417\u041b\u0418\u041c\u0418\u0422\u041d\u042b\u0419 \u0422\u0420\u0430\u0444\u0438\u043a"
    if "\u0410\u0432\u0442\u043e\u0432\u044b\u0431\u043e\u0440" in text:
        return "\U0001f310 \u041b\u0443\u0447\u0448\u0438\u0439 \u043c\u0430\u0440\u0448\u0440\u0443\u0442"
    if "\u041d\u044e\u0440\u043d\u0431\u0435\u0440\u0433" in text:
        return "\u26a1 \u0412\u044b\u0441\u043e\u043a\u0430\u044f \u0441\u043a\u043e\u0440\u043e\u0441\u0442\u044c"
    flag_match = re.search(r"([\U0001F1E6-\U0001F1FF]){2}", text)
    if flag_match:
        code = "".join(chr(ord(ch) - ord("\U0001F1E6") + ord("A")) for ch in flag_match.group(0))
        if code in _REMNA_COUNTRIES:
            return _REMNA_COUNTRIES[code]
    code, _, _ = remnawave_host_geo(text)
    if code:
        return _REMNA_COUNTRIES[code]
    city_countries = {
        "\u0425\u0435\u043b\u044c\u0441\u0438\u043d\u043a\u0438": "FI", "\u0411\u0430\u0440\u0441\u0435\u043b\u043e\u043d\u0430": "ES",
        "\u0410\u043b\u043c\u0430\u0442\u044b": "KZ", "\u0420\u0438\u0433\u0430": "LV", "\u0421\u0442\u043e\u043a\u0433\u043e\u043b\u044c\u043c": "SE",
        "\u041c\u0430\u043d\u0430\u0441\u0441\u0430\u0441": "US", "\u0420\u043e\u0441\u0441\u0438\u044f": "RU", "\u041b\u043e\u043d\u0434\u043e\u043d": "GB",
        "\u0410\u043c\u0441\u0442\u0435\u0440\u0434\u0430\u043c": "NL", "\u041b\u043e\u0433\u0440\u043e\u043d\u044c\u043e": "ES",
    }
    for city, country_code in city_countries.items():
        if city in text:
            return _REMNA_COUNTRIES[country_code]
    return "\u041b\u043e\u043a\u0430\u0446\u0438\u044f"
    return ""


def remnawave_host_geo(name: str) -> tuple[str, str, str]:
    """Return country code, flag and a useful default description for a location name."""
    text = str(name or "").strip()
    match = re.match(r"^([A-Z]{2})(?=\s|[А-ЯЁ])(?:\s*)(.*)$", text)
    if not match or match.group(1) not in _REMNA_COUNTRIES:
        return "", "", ""
    code, location = match.group(1), match.group(2).strip()
    country = _REMNA_COUNTRIES[code]
    description = f"{country} · {location}" if location else country
    return code, flag(code), description


def remnawave_host_rule_list(value: str) -> list[dict[str, str]]:
    out = []
    for name, sep, description in (raw.partition("|") for raw in str(value or "").splitlines()):
        name = name.strip()
        if not name:
            continue
        _, _, default_description = remnawave_host_geo(name)
        default_description = default_description or remnawave_host_description(name)
        out.append({"name": name, "description": description.strip() if sep and description.strip() else default_description})
    return out


def _remnawave_host_name(line: str) -> str:
    from urllib.parse import unquote, urlsplit
    if "://" not in line:
        return ""
    parsed = urlsplit(line)
    if parsed.hostname in ("127.0.0.1", "localhost") and parsed.port in (None, 1):
        return ""
    return unquote(parsed.fragment).strip() or parsed.hostname or ""


def discover_remnawave_hosts(db, lines: list[str]) -> str:
    """Persist newly seen Remnawave host names/descriptions locally."""
    from urllib.parse import unquote, urlsplit
    names = []
    descriptions = {}
    for line in lines:
        if line.startswith("#desc:"):
            key, _, value = line[6:].partition("=")
            descriptions[unquote(key)] = unquote(value)
        elif "://" in line:
            name = _remnawave_host_name(line)
            if name and name not in names:
                names.append(name)
    current = get_settings(db)["sub_remnawave_hosts"]
    rules = remnawave_host_rule_list(current)
    old_len = len(rules)
    rules = [item for item in rules if "клиент не поддерживается" not in item["name"].lower()]
    known = {item["name"] for item in rules}
    changed = len(rules) != old_len
    for name in names:
        if name not in known:
            _, _, default_description = remnawave_host_geo(name)
            default_description = default_description or remnawave_host_description(name)
            rules.append({"name": name, "description": descriptions.get(name, "") or default_description})
            known.add(name)
            changed = True
        elif descriptions.get(name) or remnawave_host_geo(name)[2] or remnawave_host_description(name):
            for item in rules:
                if item["name"] == name and not item["description"]:
                    item["description"] = descriptions.get(name) or remnawave_host_geo(name)[2] or remnawave_host_description(name)
                    changed = True
    for item in rules:
        if not item["description"]:
            default_description = remnawave_host_geo(item["name"])[2] or remnawave_host_description(item["name"])
            if default_description:
                item["description"] = default_description
                changed = True
    if changed:
        current = "\n".join(f"{item['name']} | {item['description']}" for item in rules)
        db.execute("INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                   ("sub_remnawave_hosts", current))
    return current


def enrich_remnawave_lines(lines: list[str], rules_text: str, include_order: bool = True) -> list[str]:
    """Apply local order/descriptions to Remnawave URLs without changing their URLs."""
    from urllib.parse import quote as urlquote, unquote_plus

    rules = remnawave_host_rules(rules_text)
    remote_descriptions = {}
    from urllib.parse import unquote
    for line in lines:
        if line.startswith("#desc:"):
            key, _, value = line[6:].partition("=")
            remote_descriptions[unquote_plus(key)] = unquote_plus(value)
    items = []
    for source_index, line in enumerate(lines):
        if "://" not in line:
            continue
        name = _remnawave_host_name(line)
        if not name:
            continue
        order, description = rules.get(name, (source_index, ""))
        # Do not invent "Country · city" for ordinary Remnawave locations: the source
        # subscription does not carry that as a description and YPtun shows it as a duplicate.
        description = description or remote_descriptions.get(name, "")
        items.append((order, source_index, line, name, description))
    items.sort(key=lambda item: (item[0], item[1]))
    out = []
    for _, _, line, name, description in items:
        out.append(line)
        if include_order:
            out.append(f"#order:{urlquote(name, safe='')}")
        if description:
            out.append(f"#desc:{urlquote(name, safe='')}={urlquote(description, safe='')}")
    return out


async def remnawave_subscription(u: dict, hwid: str | None = None, device_os: str = "", device_model: str = "") -> list[str]:
    """Read the user's Remnawave subscription without changing Remnawave state."""
    api_url = os.environ.get("REMNAWAVE_API_URL", "").strip().rstrip("/")
    token = os.environ.get("REMNAWAVE_API_TOKEN", "").strip()
    telegram_id = u.get("telegram_id")
    if not api_url or not token or not telegram_id:
        return []
    headers = {"Authorization": f"Bearer {token}"}
    try:
        async with httpx.AsyncClient(timeout=10, follow_redirects=True) as client:
            response = await client.get(f"{api_url}/api/users/by-telegram-id/{telegram_id}", headers=headers)
            response.raise_for_status()
            payload = response.json()
            remote = payload.get("response", payload) if isinstance(payload, dict) else payload
            if isinstance(remote, list):
                remote = remote[0] if remote else None
            url = remote.get("subscriptionUrl") if isinstance(remote, dict) else None
            if not url:
                return []
            subscription_headers = {"User-Agent": "YPtun/4.0.0", "Accept": "text/plain, */*"}
            if hwid:
                subscription_headers["x-hwid"] = str(hwid)
            if device_os:
                subscription_headers["x-device-os"] = str(device_os)
            if device_model:
                subscription_headers["x-device-model"] = str(device_model)
            subscription = await client.get(str(url), headers=subscription_headers)
            subscription.raise_for_status()
            lines = _decode_subscription_body(subscription.text)
            # Remnawave puts the authoritative per-host text in its Happ JSON variant.
            # Keep the YPtun-compatible links above and append metadata for exact name matching.
            happ_headers = {**subscription_headers, "User-Agent": "Happ/1.0", "Accept": "application/json, text/plain, */*"}
            happ = await client.get(str(url), headers=happ_headers)
            if happ.is_success:
                from urllib.parse import quote as urlquote
                for name, description in _happ_subscription_descriptions(happ.text).items():
                    lines.append(f"#desc:{urlquote(name, safe='')}={urlquote(description, safe='')}")
            return lines
    except (httpx.HTTPError, ValueError, TypeError):
        return []


async def remnawave_original_subscription(u: dict, hwid: str | None = None, device_os: str = "", device_model: str = "") -> str:
    """Return Remnawave's original Happ JSON body for non-YPtun clients."""
    api_url = os.environ.get("REMNAWAVE_API_URL", "").strip().rstrip("/")
    token = os.environ.get("REMNAWAVE_API_TOKEN", "").strip()
    telegram_id = u.get("telegram_id")
    if not api_url or not token or not telegram_id:
        return ""
    try:
        async with httpx.AsyncClient(timeout=10, follow_redirects=True) as client:
            response = await client.get(f"{api_url}/api/users/by-telegram-id/{telegram_id}", headers={"Authorization": f"Bearer {token}"})
            response.raise_for_status()
            payload = response.json()
            remote = payload.get("response", payload) if isinstance(payload, dict) else payload
            if isinstance(remote, list):
                remote = remote[0] if remote else None
            url = remote.get("subscriptionUrl") if isinstance(remote, dict) else None
            if not url:
                return ""
            headers = {"User-Agent": "Happ/1.0", "Accept": "application/json, text/plain, */*"}
            if hwid:
                headers["x-hwid"] = str(hwid)
            if device_os:
                headers["x-device-os"] = str(device_os)
            if device_model:
                headers["x-device-model"] = str(device_model)
            original = await client.get(str(url), headers=headers)
            original.raise_for_status()
            body = original.text.strip()
            try:
                payload = json.loads(body)
            except (ValueError, TypeError):
                return ""
            if not isinstance(payload, list):
                return ""
            # Keep Remnawave's original JSON/configs, but only location configs
            # that contain a VLESS outbound. Internal freedom/dns outbounds stay
            # intact because they are routing dependencies of the same VLESS config.
            vless_only = [item for item in payload
                          if isinstance(item, dict) and any(
                              isinstance(outbound, dict) and outbound.get("protocol") == "vless"
                              for outbound in item.get("outbounds", []))]
            return json.dumps(vless_only, ensure_ascii=False, separators=(",", ":"))
    except (httpx.HTTPError, ValueError, TypeError):
        return ""


def migrate(db) -> None:
    db.executescript(SCHEMA)
    core._add_columns(db, "users", {
        "email": "TEXT NOT NULL DEFAULT ''", "online_at": "TEXT", "last_node_id": "INTEGER",
        "lifetime_used_bytes": "INTEGER NOT NULL DEFAULT 0", "profile_id": "INTEGER"})
    core._add_columns(db, "nodes", {
        "country": "TEXT NOT NULL DEFAULT ''", "provider_id": "INTEGER", "tags": "TEXT NOT NULL DEFAULT ''",
        "note": "TEXT NOT NULL DEFAULT ''", "traffic_limit_bytes": "INTEGER NOT NULL DEFAULT 0",
        "traffic_used_bytes": "INTEGER NOT NULL DEFAULT 0", "traffic_reset_day": "INTEGER NOT NULL DEFAULT 1",
        "multiplier": "REAL NOT NULL DEFAULT 1.0", "notify_percent": "INTEGER NOT NULL DEFAULT 0",
        "sort": "INTEGER NOT NULL DEFAULT 0", "connected": "INTEGER NOT NULL DEFAULT 0",
        "stats": "TEXT NOT NULL DEFAULT '{}'", "stats_at": "TEXT", "counters": "TEXT NOT NULL DEFAULT '{}'",
        "last_reset_month": "TEXT NOT NULL DEFAULT ''", "server_id": "INTEGER",
        "cmd_arg": "TEXT NOT NULL DEFAULT ''"})
    core._add_columns(db, "api_clients", {"server_id": "INTEGER"})
    core._add_columns(db, "bills", {"server_id": "INTEGER"})
    backfill_servers(db)
    try:  # часовой пояс показа берётся из настроек
        _tz["z"] = ZoneInfo(get_settings(db)["tz"])
    except Exception:  # noqa: BLE001
        _tz["z"] = ZoneInfo("UTC")
    db.execute("UPDATE bills SET server_id=(SELECT server_id FROM nodes WHERE id=bills.node_id) WHERE server_id IS NULL AND node_id IS NOT NULL")


# ---------------------------------------------------------------- настройки
def get_settings(db) -> dict:
    out = dict(DEFAULTS)
    out.update({r["key"]: r["value"] for r in db.execute("SELECT key,value FROM settings")})
    return out


def save_settings(db, op: Op, values: dict) -> dict:
    if "tz" in values:
        try:
            ZoneInfo(str(values["tz"]).strip())
        except Exception:  # noqa: BLE001 - ZoneInfoNotFoundError, ValueError
            raise PanelError("bad_tz", "неизвестный часовой пояс")

    if "sub_public_url" in values:
        own = str(values["sub_public_url"]).strip().rstrip("/")
        if own and not re.match(r"^https?://[A-Za-z0-9.-]+(:\d+)?$", own):
            raise PanelError("bad_url", "адрес страницы подписки: http(s)://домен без пути, например https://sub.example.com")
        values = {**values, "sub_public_url": own}

    if "sub_logo_url" in values:
        logo = str(values["sub_logo_url"]).strip()
        if logo and not re.match(r"^https?://[^\s]+$", logo):
            raise PanelError("bad_url", "логотип: укажите полный адрес http(s), например https://example.com/logo.png")
        values = {**values, "sub_logo_url": logo}

    def work():
        for k, v in values.items():
            if k in DEFAULTS:
                db.execute("INSERT INTO settings VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", (k, str(v).strip()))
        return {"saved": len(values)}
    res = run_op(db, op, "save_settings", None, work)
    if "tz" in values:
        _tz["z"] = ZoneInfo(str(values["tz"]).strip())
    return res


# ---------------------------------------------------------------- вебхуки и Telegram
_q: queue.Queue = queue.Queue()
_worker = {"t": None}
_results: list = []


def _send(kind: str, target: str, body: bytes, secret: str) -> str:
    """Один HTTP-вызов. Вынесено отдельно, чтобы тесты могли подменить."""
    headers = {"Content-Type": "application/json", "User-Agent": "QuofortpostProtocols"}
    if secret:
        headers["X-Webhook-Signature"] = hmac.new(secret.encode(), body, hashlib.sha256).hexdigest()
    req = urllib.request.Request(target, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return str(r.status)
    except Exception as exc:  # noqa: BLE001
        return f"ошибка: {str(exc)[:80]}"


def _run_worker(db_path_getter):
    while True:
        item = _q.get()
        try:
            status = _send(*item["send"])
            item["done"](status)
        except Exception:  # noqa: BLE001
            pass


def emit(db, event: str, payload: dict | None = None, text: str = "") -> None:
    """Событие уходит всем подходящим вебхукам и, если задан Telegram, в чат."""
    payload = {"event": event, "ts": iso(utcnow()), "data": payload or {}}
    body = json.dumps(payload, ensure_ascii=False).encode()
    jobs = []
    for w in db.execute("SELECT * FROM webhooks WHERE enabled=1").fetchall():
        evs = {e.strip() for e in w["events"].split(",") if e.strip()}
        if "*" in evs or event in evs or event.split(".")[0] + ".*" in evs:
            jobs.append(("web", w["url"], body, w["secret"], w["id"]))
    st = get_settings(db)
    if st["tg_token"] and st["tg_chat"]:
        msg = json.dumps({"chat_id": st["tg_chat"], "text": text or f"{event}"}).encode()
        jobs.append(("tg", f"https://api.telegram.org/bot{st['tg_token']}/sendMessage", msg, "", None))
    if not jobs:
        return
    if _worker["t"] is None:
        t = threading.Thread(target=_run_worker, args=(None,), daemon=True)
        t.start()
        _worker["t"] = t
    for kind, url, data, secret, wid in jobs:
        def done(status, wid=wid):
            if wid:  # в базу результат запишет tick() в основном потоке: соединение у потоков общее
                _results.append((wid, status, iso(utcnow())))
        _q.put({"send": (kind, url, data, secret), "done": done})


def on_audit(db, op: Op, action: str, user_id, after, result: str) -> None:
    """Каждая записанная в аудит операция - событие user.* для вебхуков."""
    if result != "ok":
        return
    emit(db, f"audit.{action}", {"actor": op.actor, "user_id": user_id, "after": after},
         f"{op.actor}: {action}" + (f" ({user_id[:8]})" if user_id else ""))


def webhook_save(db, op: Op, url: str, secret: str, events: str, enabled: bool, wid: int | None = None):
    if not re.match(r"^https?://", url):
        raise PanelError("bad_url", "адрес вебхука должен начинаться с http:// или https://")

    def work():
        if wid:
            db.execute("UPDATE webhooks SET url=?,secret=?,events=?,enabled=? WHERE id=?", (url, secret, events or "*", int(enabled), wid))
        else:
            db.execute("INSERT INTO webhooks(url,secret,events,enabled) VALUES(?,?,?,?)", (url, secret, events or "*", int(enabled)))
        return {"ok": True}
    return run_op(db, op, "save_webhook", None, work)


def webhook_delete(db, op: Op, wid: int):
    return run_op(db, op, "delete_webhook", None, lambda: (db.execute("DELETE FROM webhooks WHERE id=?", (wid,)), {"deleted": wid})[1])


# ---------------------------------------------------------------- пользователи
def parse_telegram_id(text) -> int | None:
    """Telegram ID - число. Пусто: нет привязки. @имя вместо числа - понятная ошибка, а не сбой."""
    t = str(text or "").strip()
    if not t:
        return None
    if not t.isdigit():
        raise PanelError("bad_telegram", "Telegram ID — это число, а не @имя.")
    return int(t)


def user_status(v: dict) -> str:
    if v["status"] == "disabled":
        return "disabled"
    if v["status"] == "expired":
        return "expired"
    return "limited" if v["limited"] else "active"


def user_row(db, raw: dict) -> dict:
    v = core.view(db, raw)
    v.update(email=raw["email"], online_at=raw["online_at"], last_node_id=raw["last_node_id"],
             lifetime_used_bytes=raw["lifetime_used_bytes"], profile_id=raw["profile_id"], full_status=user_status(v))
    v["online"] = bool(raw["online_at"]) and (utcnow() - parse(raw["online_at"])).total_seconds() < ACTIVE_SEC
    v["group_codes"] = user_groups(db, raw)
    v["group_count"] = len(v["group_codes"])
    return v


def users_page(db, q="", status="", group="", sort="created", page=1, per=50) -> dict:
    like = f"%{q}%"
    group_filter = " AND (group_code=? OR id IN (SELECT user_id FROM user_squads WHERE group_code=?))" if group else ""
    rows = db.execute("SELECT * FROM users WHERE (id LIKE ? OR CAST(telegram_id AS TEXT) LIKE ? OR label LIKE ? OR tags LIKE ? "
                      "OR email LIKE ? OR notes LIKE ?)" + group_filter,
                      (like,) * 6 + ((group, group) if group else ())).fetchall()
    items = [user_row(db, dict(r)) for r in rows]
    counts = {s: sum(1 for i in items if i["full_status"] == s) for s in STATUSES}
    counts["online"] = sum(1 for i in items if i["online"])
    if status in STATUSES:
        items = [i for i in items if i["full_status"] == status]
    keys = {"created": (lambda i: i["created_at"], True), "expire": (lambda i: i["expires_at"], False),
            "traffic": (lambda i: i["traffic_used_bytes"], True), "name": (lambda i: i["label"] or i["id"], False),
            "online": (lambda i: i["online_at"] or "", True)}
    fn, rev = keys.get(sort, keys["created"])
    items.sort(key=fn, reverse=rev)
    pages = max(1, -(-len(items) // per))
    page = min(max(1, page), pages)
    return {"items": items[(page - 1) * per: page * per], "total": len(items), "counts": counts, "page": page, "pages": pages}


def edit_user(db, op: Op, uid: str, *, label=None, email=None, notes=None, tags=None, group=None,
              profile_id=..., telegram_id=...) -> dict:
    def work():
        u = core._must(db, uid)
        f = {}
        for k, v in (("label", label), ("email", email), ("notes", notes), ("tags", tags)):
            if v is not None:
                f[k] = core.clean_name(v) if k == "label" else core.clean_tags(v) if k == "tags" else v.strip()
        if email and not re.match(r"^[^@\s]+@[^@\s]+\.[^@\s]+$", email):
            raise PanelError("bad_email", "некорректный адрес почты")
        if group is not None and group != u["group_code"]:
            core._group(db, group)
            f["group_code"] = group
        if profile_id is not ...:
            if profile_id and not db.execute("SELECT 1 FROM sub_profiles WHERE id=?", (profile_id,)).fetchone():
                raise PanelError("not_found", "профиль подписки не найден", 404)
            f["profile_id"] = profile_id or None
        if telegram_id is not ...:
            if telegram_id and db.execute("SELECT 1 FROM users WHERE telegram_id=? AND id<>?", (telegram_id, uid)).fetchone():
                raise PanelError("exists", "этот Telegram ID уже занят", 409)
            if u["kind"] == "service" and telegram_id:
                raise PanelError("bad_kind", "сервисная запись не привязывается к Telegram ID")
            f["telegram_id"] = telegram_id or None
        if f:
            core._touch(db, uid, **f)
        return {"user": core.get_user(db, uid)}
    return run_op(db, op, "edit_user", uid, work)


def save_user(db, op: Op, uid: str, *, label=None, email=None, telegram_id=..., notes=None, tags=None, groups=None,
              profile_id=..., expires_at=None, traffic_limit_bytes=None, reset_strategy=None, device_limit=None,
              error_notice=None) -> dict:
    """Все правки пользователя одной операцией: либо применяются целиком, либо ни одна."""
    if reset_strategy is not None and reset_strategy not in core.RESET_STRATEGIES:
        raise PanelError("bad_strategy", "неизвестная стратегия сброса трафика")
    if email and not re.match(r"^[^@\s]+@[^@\s]+\.[^@\s]+$", email):
        raise PanelError("bad_email", "некорректный адрес почты")
    if groups is not None and not list(groups):
        raise PanelError("no_group", "выберите хотя бы одну группу")

    def work():
        u = core._must(db, uid)
        f = {}
        if label is not None:
            f["label"] = core.clean_name(label)
        if email is not None:
            f["email"] = email.strip()
        if notes is not None:
            f["notes"] = notes.strip()
        if tags is not None:
            f["tags"] = core.clean_tags(tags)
        if error_notice is not None:
            f["error_notice"] = error_notice.strip()
        if expires_at:
            f["expires_at"] = iso(parse(expires_at))
        if traffic_limit_bytes is not None:
            f["traffic_limit_bytes"] = max(0, int(traffic_limit_bytes))
        if device_limit is not None:
            f["device_limit"] = max(0, int(device_limit))
        if reset_strategy is not None:
            f["reset_strategy"] = reset_strategy
        if profile_id is not ...:
            if profile_id and not db.execute("SELECT 1 FROM sub_profiles WHERE id=?", (profile_id,)).fetchone():
                raise PanelError("not_found", "профиль подписки не найден", 404)
            f["profile_id"] = profile_id or None
        if telegram_id is not ...:
            if telegram_id and db.execute("SELECT 1 FROM users WHERE telegram_id=? AND id<>?", (telegram_id, uid)).fetchone():
                raise PanelError("exists", "этот Telegram ID уже занят", 409)
            f["telegram_id"] = telegram_id or None
        if groups is not None:
            codes = list(dict.fromkeys(groups))
            for c in codes:
                core._group(db, c)
            main = u["group_code"] if u["group_code"] in codes else codes[0]
            f["group_code"] = main
            db.execute("DELETE FROM user_squads WHERE user_id=?", (uid,))
            for c in codes:
                if c != main:
                    db.execute("INSERT INTO user_squads VALUES(?,?)", (uid, c))
        if f:
            core._touch(db, uid, **f)
        return {"user": core.get_user(db, uid)}
    return run_op(db, op, "save_user", uid, work)


def user_groups(db, u: dict) -> list[str]:
    """Все группы пользователя: основная первой."""
    return [u["group_code"]] + [c for c in user_squads(db, u["id"]) if c != u["group_code"]]


def expiry_from_date(day: str, current_iso: str | None = None) -> str | None:
    """Дата из календаря (ГГГГ-ММ-ДД) -> срок в UTC. Время суток берётся из прежнего срока (или текущее), часовой пояс - из настроек панели."""
    day = (day or "").strip()
    if not day:
        return None
    try:
        y, m, d = (int(x) for x in day.split("-"))
        t = (_local(current_iso) if current_iso else utcnow().astimezone(_tz["z"]))
        return iso(t.replace(year=y, month=m, day=d))
    except (ValueError, TypeError):
        raise PanelError("bad_date", "дата окончания: ГГГГ-ММ-ДД")


def local_date(ts) -> str:
    """Дата для поля календаря (ГГГГ-ММ-ДД) в часовом поясе панели."""
    d = _local(ts)
    return d.strftime("%Y-%m-%d") if d else ""


def delete_user(db, op: Op, uid: str) -> dict:
    def work():
        core._must(db, uid)
        for t in ("devices", "user_squads", "sub_requests"):
            db.execute(f"DELETE FROM {t} WHERE user_id=?", (uid,))
        db.execute("DELETE FROM users WHERE id=?", (uid,))
        return {"deleted": uid}
    return run_op(db, op, "delete_user", uid, work)


def set_squads(db, op: Op, uid: str, codes: list[str]) -> dict:
    def work():
        u = core._must(db, uid)
        db.execute("DELETE FROM user_squads WHERE user_id=?", (uid,))
        for c in dict.fromkeys(codes):
            core._group(db, c)
            if c != u["group_code"]:
                db.execute("INSERT INTO user_squads VALUES(?,?)", (uid, c))
        return {"user": core.get_user(db, uid)}
    return run_op(db, op, "set_squads", uid, work)


def user_squads(db, uid: str) -> list[str]:
    return [r[0] for r in db.execute("SELECT group_code FROM user_squads WHERE user_id=?", (uid,))]


def set_expiry_bulk_safe(db, op, uid, days):  # вспомогательное для массовых операций
    return core.extend(db, op, uid, days)


def bulk(db, op: Op, ids: list[str], action: str, days: int = 0, group: str = "") -> dict:
    acts = {
        "extend": lambda i: core.extend(db, op, i, days),
        "block": lambda i: core.set_blocked(db, op, i, True),
        "unblock": lambda i: core.set_blocked(db, op, i, False),
        "reset-traffic": lambda i: core.reset_traffic(db, op, i),
        "revoke": lambda i: core.revoke(db, op, i),
        "group": lambda i: save_user(db, op, i, groups=[group]),
        "delete": lambda i: delete_user(db, op, i),
    }
    if action not in acts:
        raise PanelError("bad_action", "неизвестное массовое действие")
    done = failed = 0
    for i in ids:
        try:
            acts[action](i)
            done += 1
        except PanelError:
            failed += 1
    return {"done": done, "failed": failed}


def log_sub_request(db, uid: str, ip: str, ua: str, hwid: str | None) -> None:
    now = iso(utcnow())
    db.execute("INSERT INTO sub_requests(user_id,ts,ip,ua,hwid) VALUES(?,?,?,?,?)", (uid, now, ip[:64], (ua or "")[:200], hwid))
    db.execute("DELETE FROM sub_requests WHERE user_id=? AND id NOT IN (SELECT id FROM sub_requests WHERE user_id=? ORDER BY id DESC LIMIT 100)", (uid, uid))


def sub_requests(db, uid: str, limit=50) -> list[dict]:
    return [dict(r) for r in db.execute("SELECT * FROM sub_requests WHERE user_id=? ORDER BY id DESC LIMIT ?", (uid, limit))]


# ---------------------------------------------------------------- группы
def group_rows(db) -> list[dict]:
    out = []
    for g in db.execute("SELECT * FROM groups ORDER BY code"):
        d = dict(g)
        d["users"] = db.execute("SELECT COUNT(*) FROM users WHERE group_code=?", (g["code"],)).fetchone()[0]
        d["extra_users"] = db.execute("SELECT COUNT(*) FROM user_squads WHERE group_code=?", (g["code"],)).fetchone()[0]
        d["nodes"] = [r[0] for r in db.execute("SELECT node_id FROM group_nodes WHERE group_code=?", (g["code"],))]
        out.append(d)
    return out


def group_save(db, op: Op, code: str, title: str, gb=None, strategy=None, devices=None, create=False) -> dict:
    """Группа - это название и набор инбаундов. Лимиты и стратегия сброса теперь у каждого пользователя;
    столбцы группы остались только для прежнего API бота (выдача по группе)."""
    if not re.match(r"^[a-z0-9_]{2,32}$", code):
        raise PanelError("bad_code", "код группы: латиница в нижнем регистре, цифры, подчёркивание, 2–32 символа")
    if strategy is not None and strategy not in core.RESET_STRATEGIES:
        raise PanelError("bad_strategy", "неизвестная стратегия сброса")

    def work():
        exists = db.execute("SELECT * FROM groups WHERE code=?", (code,)).fetchone()
        if create and exists:
            raise PanelError("exists", "группа с таким кодом уже есть", 409)
        if not create and not exists:
            raise PanelError("not_found", "группа не найдена", 404)
        old = exists or {"traffic_limit_gb": 0, "reset_strategy": "NO_RESET", "device_limit": 3}
        db.execute("INSERT OR REPLACE INTO groups VALUES(?,?,?,?,?)",
                   (code, title.strip() or code, old["traffic_limit_gb"] if gb is None else max(0, gb),
                    old["reset_strategy"] if strategy is None else strategy,
                    old["device_limit"] if devices is None else max(0, devices)))
        return {"group": code}
    return run_op(db, op, "create_group" if create else "update_group", None, work)


def group_apply(db, op: Op, code: str, title: str, node_ids: list[int], create: bool = False) -> dict:
    """Название и инбаунды группы одной операцией (одна кнопка «Сохранить»)."""
    if not re.match(r"^[a-z0-9_]{2,32}$", code):
        raise PanelError("bad_code", "код группы: латиница в нижнем регистре, цифры, подчёркивание, 2–32 символа")

    def work():
        exists = db.execute("SELECT * FROM groups WHERE code=?", (code,)).fetchone()
        if create and exists:
            raise PanelError("exists", "группа с таким кодом уже есть", 409)
        if not create and not exists:
            raise PanelError("not_found", "группа не найдена", 404)
        ids = list(dict.fromkeys(node_ids))
        for nid in ids:
            if not db.execute("SELECT 1 FROM nodes WHERE id=?", (nid,)).fetchone():
                raise PanelError("not_found", "инбаунд не найден", 404)
        if exists:
            db.execute("UPDATE groups SET title=? WHERE code=?", (title.strip() or code, code))
        else:
            db.execute("INSERT INTO groups VALUES(?,?,?,?,?)", (code, title.strip() or code, 0, "NO_RESET", 3))
        db.execute("DELETE FROM group_nodes WHERE group_code=?", (code,))
        for nid in ids:
            db.execute("INSERT INTO group_nodes VALUES(?,?)", (code, nid))
        return {"group": code, "nodes": ids}
    return run_op(db, op, "create_group" if create else "update_group", None, work)


def group_delete(db, op: Op, code: str) -> dict:
    def work():
        if db.execute("SELECT 1 FROM users WHERE group_code=?", (code,)).fetchone():
            raise PanelError("in_use", "в группе есть пользователи: переведите их в другую группу", 409)
        db.execute("DELETE FROM group_nodes WHERE group_code=?", (code,))
        db.execute("DELETE FROM user_squads WHERE group_code=?", (code,))
        if db.execute("DELETE FROM groups WHERE code=?", (code,)).rowcount == 0:
            raise PanelError("not_found", "группа не найдена", 404)
        return {"deleted": code}
    return run_op(db, op, "delete_group", None, work)


# ---------------------------------------------------------------- профили подписки
def profile_save(db, op: Op, pid, name: str, title: str, interval_h: int, support_url: str, announce: str, headers: str) -> dict:
    try:
        hd = json.loads(headers or "{}")
        assert isinstance(hd, dict) and all(isinstance(k, str) and isinstance(v, (str, int)) for k, v in hd.items())
    except (ValueError, AssertionError):
        raise PanelError("bad_json", "заголовки: JSON-объект вида {\"имя\": \"значение\"}")
    if not name.strip():
        raise PanelError("bad_name", "укажите название профиля")

    def work():
        vals = (name.strip(), title.strip(), max(0, interval_h), support_url.strip(), announce.strip(), json.dumps(hd, ensure_ascii=False))
        if pid:
            db.execute("UPDATE sub_profiles SET name=?,title=?,interval_h=?,support_url=?,announce=?,headers=? WHERE id=?", (*vals, pid))
        else:
            db.execute("INSERT INTO sub_profiles(name,title,interval_h,support_url,announce,headers) VALUES(?,?,?,?,?,?)", vals)
        return {"ok": True}
    return run_op(db, op, "save_profile", None, work)


def profile_delete(db, op: Op, pid: int) -> dict:
    def work():
        db.execute("UPDATE users SET profile_id=NULL WHERE profile_id=?", (pid,))
        db.execute("DELETE FROM sub_profiles WHERE id=?", (pid,))
        return {"deleted": pid}
    return run_op(db, op, "delete_profile", None, work)


def profiles(db) -> list[dict]:
    out = []
    for r in db.execute("SELECT * FROM sub_profiles ORDER BY id"):
        d = dict(r)
        d["headers"] = json.loads(d["headers"] or "{}")
        d["users"] = db.execute("SELECT COUNT(*) FROM users WHERE profile_id=?", (r["id"],)).fetchone()[0]
        out.append(d)
    return out


def sub_headers(db, u: dict, headers: dict) -> dict:
    """Заголовки ответа подписки: общие настройки, поверх них профиль пользователя."""
    st = get_settings(db)
    h = dict(headers)
    h["profile-title"] = st["sub_title"] or h.get("profile-title", "")
    h["profile-update-interval"] = st["sub_interval"] or h.get("profile-update-interval", "6")
    ann, sup, web, logo = st["sub_announce"], st["sub_support_url"], st["sub_web_url"], st["sub_logo_url"]
    extra = {}
    if u.get("profile_id"):
        p = db.execute("SELECT * FROM sub_profiles WHERE id=?", (u["profile_id"],)).fetchone()
        if p:
            h["profile-title"] = p["title"] or h["profile-title"]
            h["profile-update-interval"] = str(p["interval_h"] or h["profile-update-interval"])
            ann, sup = p["announce"] or ann, p["support_url"] or sup
            extra = json.loads(p["headers"] or "{}")
    if ann:
        h["announce"] = "base64:" + base64.b64encode(ann.encode()).decode()
    if sup:
        h["support-url"] = sup
    if web:
        h["profile-web-page-url"] = web
    if logo:
        h["profile-icon"] = logo
    rlink = routing_link(db)
    if rlink:
        h["routing"] = rlink
    h.update({str(k): str(v) for k, v in extra.items()})
    # заголовки HTTP только латиницей: непечатное в названии кодируем так же, как announce
    if not h["profile-title"].isascii():
        h["profile-title"] = "base64:" + base64.b64encode(h["profile-title"].encode()).decode()
    return h


def _split_rules(text: str) -> list[str]:
    return [x.strip() for x in re.split(r"[\r\n,;]+", str(text or "")) if x.strip()]


def routing_profile(db) -> dict | None:
    """Профиль маршрутизации провайдера в формате Happ/YPtun (RoutingProfile)."""
    st = get_settings(db)
    mode = str(st.get("sub_routing_mode") or "off").strip().lower()
    if mode in ("", "off", "none", "0"):
        return None
    raw = str(st.get("sub_routing_raw") or "").strip()
    if mode == "custom" and raw:
        if raw.lower().startswith(("happ://routing/add/", "routing://routing/add/", "routing://add/", "routing://")):
            payload = raw.split("://", 1)[1]
            for pref in ("routing/add/", "add/"):
                if payload.lower().startswith(pref):
                    payload = payload[len(pref):]
                    break
            payload = payload.split("#", 1)[0].split("?", 1)[0].strip()
            try:
                decoded = base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)).decode("utf-8")
                obj = json.loads(decoded)
                if isinstance(obj, dict):
                    return obj
            except (ValueError, UnicodeDecodeError):
                return None
        try:
            obj = json.loads(raw)
            if isinstance(obj, dict):
                return obj
        except ValueError:
            return None
    if mode == "ru_direct":
        direct_sites = [
            "geosite:ru", "domain:ru", "domain:рф", "domain:su",
            "domain:vk.com", "domain:vk.ru", "domain:userapi.com",
            "domain:yandex.ru", "domain:ya.ru", "domain:mail.ru",
            "domain:gosuslugi.ru", "domain:sberbank.ru", "domain:tbank.ru",
            "domain:ozon.ru", "domain:wildberries.ru", "domain:avito.ru",
        ]
        direct_ip = ["geoip:private", "geoip:ru"]
        block_sites = _split_rules(st.get("sub_routing_block_sites", ""))
        block_ip = _split_rules(st.get("sub_routing_block_ip", ""))
    else:
        direct_sites = _split_rules(st.get("sub_routing_direct_sites", ""))
        direct_ip = _split_rules(st.get("sub_routing_direct_ip", ""))
        block_sites = _split_rules(st.get("sub_routing_block_sites", ""))
        block_ip = _split_rules(st.get("sub_routing_block_ip", ""))
        if not (direct_sites or direct_ip or block_sites or block_ip):
            return None
    return {
        "name": str(st.get("sub_routing_name") or "Россия напрямую").strip() or "Россия напрямую",
        "directsites": direct_sites,
        "directip": direct_ip,
        "blocksites": block_sites,
        "blockip": block_ip,
        "proxysites": [],
        "proxyip": [],
        "domainstrategy": "IPIfNonMatch",
        "routeorder": "block-direct-proxy",
        "globalproxy": True,
    }


def routing_link(db) -> str:
    """Ссылка happ://routing/add/<base64url-json> для заголовка ответа подписки."""
    prof = routing_profile(db)
    if not prof:
        return ""
    blob = json.dumps(prof, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return "happ://routing/add/" + base64.urlsafe_b64encode(blob).decode("ascii").rstrip("=")


def public_base(db, panel_url: str) -> str:
    """Адрес, на котором живут ссылки подписки: отдельный домен из настроек или адрес самой панели."""
    own = (get_settings(db).get("sub_public_url") or "").strip().rstrip("/")
    return own if re.match(r"^https?://[^\s/]+$", own) else panel_url


def sub_host(db) -> str:
    """Имя хоста отдельного домена подписки (пусто, если не задан)."""
    own = (get_settings(db).get("sub_public_url") or "").strip().rstrip("/")
    m = re.match(r"^https?://([^\s/:]+)(?::\d+)?$", own)
    return m.group(1).lower() if m else ""


def public_info(db, u: dict) -> dict:
    """Что показать пользователю на его странице: название, объявление и поддержка (профиль подписки важнее общих настроек)."""
    st = get_settings(db)
    info = {"title": st["sub_title"] or "YPtun", "announce": st["sub_announce"],
            "support_url": st["sub_support_url"], "logo_url": st["sub_logo_url"]}
    if u.get("profile_id"):
        p = db.execute("SELECT * FROM sub_profiles WHERE id=?", (u["profile_id"],)).fetchone()
        if p:
            info.update(title=p["title"] or info["title"], announce=p["announce"] or info["announce"], support_url=p["support_url"] or info["support_url"])
    if not re.match(r"^https?://", info["support_url"] or ""):
        info["support_url"] = ""  # ссылка поддержки только http(s): чужую схему на странице не выводим
    if not re.match(r"^https?://", info["logo_url"] or ""):
        info["logo_url"] = ""
    return info


# ---------------------------------------------------------------- хосты и узлы подписки
def host_save(db, op: Op, hid, node_id: int, remark: str, address: str, port: int, override: str, tags: str,
              description: str, hidden: bool, disabled: bool) -> dict:
    try:
        ov = json.loads(override or "{}")
        assert isinstance(ov, dict)
    except (ValueError, AssertionError):
        raise PanelError("bad_json", "параметры хоста: JSON-объект")
    if not remark.strip():
        raise PanelError("bad_name", "укажите название хоста")
    if not (0 <= port <= 65535):
        raise PanelError("bad_port", "порт вне диапазона")

    def work():
        if not db.execute("SELECT 1 FROM nodes WHERE id=?", (node_id,)).fetchone():
            raise PanelError("not_found", "узел не найден", 404)
        vals = (node_id, remark.strip(), address.strip(), port, json.dumps(ov, ensure_ascii=False), tags.strip(),
                description.strip(), int(hidden), int(disabled))
        if hid:
            db.execute("UPDATE hosts SET node_id=?,remark=?,address=?,port=?,override=?,tags=?,description=?,hidden=?,disabled=? WHERE id=?", (*vals, hid))
        else:
            db.execute("INSERT INTO hosts(node_id,remark,address,port,override,tags,description,hidden,disabled) VALUES(?,?,?,?,?,?,?,?,?)", vals)
        return {"ok": True}
    return run_op(db, op, "save_host", None, work)


def host_delete(db, op: Op, hid: int) -> dict:
    return run_op(db, op, "delete_host", None, lambda: (db.execute("DELETE FROM hosts WHERE id=?", (hid,)), {"deleted": hid})[1])


def host_reorder(db, op: Op, ids: list[int]) -> dict:
    """Порядок хостов в списке и в подписке: sort = место в переданном списке."""
    def work():
        for i, hid in enumerate(ids):
            db.execute("UPDATE hosts SET sort=? WHERE id=?", (i, hid))
        return {"count": len(ids)}
    return run_op(db, op, "reorder_hosts", None, work)


def host_list(db) -> list[dict]:
    out = []
    for r in db.execute("SELECT h.*, n.name AS node_name, n.protocol, n.host AS node_host, n.port AS node_port, n.server_id AS server_id, "
                        "COALESCE(s.name,'') AS server_name FROM hosts h JOIN nodes n ON n.id=h.node_id "
                        "LEFT JOIN servers s ON s.id=n.server_id ORDER BY h.sort, h.id"):
        d = dict(r)
        d["override"] = json.loads(d["override"] or "{}")
        out.append(d)
    return out


def expand_nodes(db, nodes: list[dict]) -> list[dict]:
    """Узел без хостов выдаётся как есть; с хостами - по одной ссылке на каждый активный хост.
    Хосты разных узлов идут в порядке, заданном на странице «Хосты» (перетаскиванием)."""
    out, slots = [], []
    for n in nodes:
        hosts = db.execute("SELECT * FROM hosts WHERE node_id=? AND disabled=0 ORDER BY sort,id", (n["id"],)).fetchall()
        if not hosts:
            out.append(n)
            continue
        for h in hosts:
            if h["hidden"]:
                continue
            c = dict(n)
            c["name"] = h["remark"]
            c["description"] = h["description"]
            c["host"] = h["address"] or n["host"]
            c["port"] = h["port"] or n["port"]
            c["params"] = {**n["params"], **json.loads(h["override"] or "{}")}
            slots.append(len(out))
            out.append((h["sort"], h["id"], c))
    hosted = sorted((x for x in out if isinstance(x, tuple)), key=lambda x: x[:2])
    for pos, item in zip(slots, hosted):  # места хостов остаются, но заполняются по порядку sort
        out[pos] = item[2]
    return out


def squad_nodes(db, u: dict) -> list[dict]:
    """Узлы дополнительных групп пользователя (основная группа обрабатывается прежним кодом)."""
    codes = user_squads(db, u["id"])
    if not codes:
        return []
    marks = ",".join("?" * len(codes))
    return db.execute(f"SELECT DISTINCT n.* FROM nodes n JOIN group_nodes g ON g.node_id=n.id "
                      f"WHERE g.group_code IN ({marks}) AND n.enabled=1 "
                      f"AND (n.server_id IS NULL OR n.server_id IN (SELECT id FROM servers WHERE enabled=1)) ORDER BY COALESCE((SELECT sort FROM servers WHERE id=n.server_id), 1000000), COALESCE(n.server_id, 0), n.id", codes).fetchall()


# ---------------------------------------------------------------- серверы и их протоколы
# Как в Remnawave: сервер (узел) один, а протоколы (прежние «узлы» панели) отображаются внутри него.
def is_online(row) -> bool:
    return bool(row["last_seen"]) and (utcnow() - parse(row["last_seen"])).total_seconds() < ONLINE_SEC


def ensure_server(db, host: str, name: str | None = None) -> int:
    """Сервер с таким адресом уже есть - берём его; иначе создаём (имя по умолчанию - сам адрес)."""
    row = db.execute("SELECT id FROM servers WHERE lower(host)=lower(?) ORDER BY id LIMIT 1", (host,)).fetchone()
    if row:
        return row["id"]
    base = (name or host).strip()[:60] or host
    title, i = base, 2
    while db.execute("SELECT 1 FROM servers WHERE name=?", (title,)).fetchone():
        title, i = f"{base} {i}", i + 1
    return db.execute("INSERT INTO servers(name,host,created_at) VALUES(?,?,?)", (title, host, iso(utcnow()))).lastrowid


def backfill_servers(db) -> None:
    """Прежние записи без сервера раскладываются по серверам по адресу; данные узла переносятся на сервер."""
    for n in db.execute("SELECT * FROM nodes WHERE server_id IS NULL").fetchall():
        sid = ensure_server(db, n["host"])
        db.execute("UPDATE nodes SET server_id=? WHERE id=?", (sid, n["id"]))
        db.execute("UPDATE servers SET country=CASE WHEN country='' THEN ? ELSE country END, "
                   "provider_id=COALESCE(provider_id,?), tags=CASE WHEN tags='' THEN ? ELSE tags END, "
                   "note=CASE WHEN note='' THEN ? ELSE note END, "
                   "traffic_limit_bytes=CASE WHEN traffic_limit_bytes=0 THEN ? ELSE traffic_limit_bytes END, "
                   "last_seen=COALESCE(last_seen,?) WHERE id=?",
                   (n["country"], n["provider_id"], n["tags"], n["note"], n["traffic_limit_bytes"], n["last_seen"], sid))


def server_create(db, op: Op, name: str, host: str, country: str = "") -> dict:
    name, host, country = name.strip(), host.strip(), country.strip().upper()
    if not name or not host:
        raise PanelError("bad_name", "укажите название и адрес сервера")
    if country and not re.match(r"^[A-Z]{2}$", country):
        raise PanelError("bad_country", "страна: двухбуквенный код, например NL")

    def work():
        if db.execute("SELECT 1 FROM servers WHERE name=?", (name,)).fetchone():
            raise PanelError("exists", "сервер с таким названием уже есть", 409)
        sid = db.execute("INSERT INTO servers(name,host,country,created_at) VALUES(?,?,?,?)", (name, host, country, iso(utcnow()))).lastrowid
        return {"server_id": sid}
    return run_op(db, op, "create_server", None, work)


def server_meta_save(db, op: Op, sid: int, *, name: str, host: str, enabled=True, country="", provider_id=None,
                     tags="", note="", limit_gb=0.0, reset_day=1, multiplier=1.0, notify=0, sort=0) -> dict:
    country, name, host = country.strip().upper(), name.strip(), host.strip()
    if not name or not host:
        raise PanelError("bad_name", "укажите название и адрес сервера")
    if country and not re.match(r"^[A-Z]{2}$", country):
        raise PanelError("bad_country", "страна: двухбуквенный код, например NL")
    if not (1 <= reset_day <= 28):
        raise PanelError("bad_day", "день сброса трафика: от 1 до 28")
    if multiplier <= 0:
        raise PanelError("bad_mult", "множитель трафика должен быть больше нуля")
    if not (0 <= notify <= 100):
        raise PanelError("bad_percent", "порог уведомления: от 0 до 100 %")

    def work():
        old = db.execute("SELECT * FROM servers WHERE id=?", (sid,)).fetchone()
        if not old:
            raise PanelError("not_found", "сервер не найден", 404)
        if db.execute("SELECT 1 FROM servers WHERE name=? AND id<>?", (name, sid)).fetchone():
            raise PanelError("exists", "сервер с таким названием уже есть", 409)
        if provider_id and not db.execute("SELECT 1 FROM providers WHERE id=?", (provider_id,)).fetchone():
            raise PanelError("not_found", "провайдер не найден", 404)
        db.execute("UPDATE servers SET name=?,host=?,enabled=?,country=?,provider_id=?,tags=?,note=?,traffic_limit_bytes=?,"
                   "traffic_reset_day=?,multiplier=?,notify_percent=?,sort=? WHERE id=?",
                   (name, host, int(enabled), country, provider_id or None, tags.strip(), note.strip()[:255], int(limit_gb * GIB),
                    reset_day, multiplier, notify, sort, sid))
        if host.lower() != old["host"].lower():
            # протоколы, жившие по прежнему адресу сервера, переезжают вместе с ним новой версией настроек
            for n in db.execute("SELECT * FROM nodes WHERE server_id=? AND lower(host)=lower(?)", (sid, old["host"])).fetchall():
                ver = n["version"] + 1
                db.execute("UPDATE nodes SET host=?, version=? WHERE id=?", (host, ver, n["id"]))
                db.execute("INSERT INTO node_versions VALUES(?,?,?,?,?,?,?,?)",
                           (n["id"], ver, host, n["port"], n["params"], n["enabled"], op.actor, iso(utcnow())))
        return {"server_id": sid}
    return run_op(db, op, "server_meta", None, work)


def server_delete(db, op: Op, sid: int) -> dict:
    def work():
        if db.execute("SELECT 1 FROM nodes WHERE server_id=?", (sid,)).fetchone():
            raise PanelError("in_use", "на сервере есть протоколы: сначала удалите их", 409)
        db.execute("UPDATE bills SET server_id=NULL WHERE server_id=?", (sid,))
        db.execute("UPDATE api_clients SET revoked=1 WHERE scope='server' AND server_id=?", (sid,))
        if db.execute("DELETE FROM servers WHERE id=?", (sid,)).rowcount == 0:
            raise PanelError("not_found", "сервер не найден", 404)
        return {"deleted": sid}
    return run_op(db, op, "delete_server", None, work)


def server_order_save(db, op: Op, ids: list[int]) -> dict:
    """Порядок серверов в панели (и в подписке): sort = место в списке. Серверы, которых нет в списке, встают в конец в прежнем порядке."""
    def work():
        known = [r[0] for r in db.execute("SELECT id FROM servers ORDER BY sort, id")]
        order = [i for i in dict.fromkeys(ids) if i in known] + [i for i in known if i not in ids]
        for pos, sid in enumerate(order):
            db.execute("UPDATE servers SET sort=? WHERE id=?", (pos, sid))
        return {"order": order}
    return run_op(db, op, "servers_reorder", None, work)


def server_move(db, op: Op, sid: int, direction: str) -> dict:
    """Сдвинуть сервер на одну позицию вверх или вниз."""
    cur = [r[0] for r in db.execute("SELECT id FROM servers ORDER BY sort, id")]
    if sid not in cur:
        raise PanelError("not_found", "сервер не найден", 404)
    i = cur.index(sid)
    j = i - 1 if direction == "up" else i + 1
    if 0 <= j < len(cur):
        cur[i], cur[j] = cur[j], cur[i]
    return server_order_save(db, op, cur)


def reset_server_traffic(db, op: Op, sid: int) -> dict:
    def work():
        db.execute("UPDATE servers SET traffic_used_bytes=0, last_reset_month=? WHERE id=?", (utcnow().strftime("%Y-%m"), sid))
        db.execute("UPDATE nodes SET traffic_used_bytes=0 WHERE server_id=?", (sid,))
        db.execute("DELETE FROM sent_events WHERE key LIKE ?", (f"srvpct:{sid}:%",))
        return {"server_id": sid}
    return run_op(db, op, "server_reset_traffic", None, work)


def server_token(db, op: Op, sid: int) -> str:
    """Токен агента сервера: один агент обслуживает все протоколы сервера. Прежние токены сервера отзываются.
    Токены агентов отдельных протоколов (прежняя схема) продолжают работать."""
    if not db.execute("SELECT 1 FROM servers WHERE id=?", (sid,)).fetchone():
        raise PanelError("not_found", "сервер не найден", 404)
    token = secrets.token_urlsafe(32)
    db.execute("UPDATE api_clients SET revoked=1 WHERE scope='server' AND server_id=?", (sid,))
    db.execute("INSERT INTO api_clients(name,token_hash,scope,node_id,server_id,created_at) VALUES(?,?,?,?,?,?)",
               (f"agent-server-{sid}-{secrets.token_hex(3)}", core.sha(token), "server", None, sid, iso(utcnow())))
    core._audit(db, op, "create_server_token", None, None, {"server_id": sid})
    return token


def add_protocol(db, op: Op, sid: int, name: str, protocol: str, port: int = 0) -> dict:
    """Новый протокол на сервере: адрес берётся у сервера, настройки - значения по умолчанию протокола."""
    sv = db.execute("SELECT * FROM servers WHERE id=?", (sid,)).fetchone()
    if not sv:
        raise PanelError("not_found", "сервер не найден", 404)
    if protocol not in protocols.FORMS or protocol in protocols.HIDDEN:
        raise PanelError("bad_protocol", "неизвестный протокол")
    if not name.strip():
        raise PanelError("bad_name", "укажите название протокола")
    return core.save_node(db, op, name=name.strip(), protocol=protocol, host=sv["host"],
                          port=port or protocols.FORMS[protocol].get("port", 443),
                          params=protocols.form_defaults(protocol), enabled=True, server_id=sid)


# ---------------------------------------------------------------- каскады AmneziaWG
CASCADE_GROUP = "casc"  # техпользователи AmneziaWG (прежний код группы)
CASCADE_GROUPS = {"amneziawg": CASCADE_GROUP, "trusttunnel": "casc_tt", "mieru": "casc_mieru"}  # у каждого протокола своя группа: логин одного каскада не виден на выходах другого
CASCADE_TITLES = {"casc": "Технические (каскады AmneziaWG)", "casc_tt": "Технические (каскады TrustTunnel)", "casc_mieru": "Технические (каскады Mieru)"}
CASC = "(" + ",".join(repr(x) for x in core.CASCADE_PROTOCOLS) + ")"  # для SQL: IN ('amneziawg','trusttunnel')
CASC_ALL = "(" + ",".join(repr(x) for x in (*core.CASCADE_PROTOCOLS, "snolc")) + ")"  # каскады SNOLC без технического пользователя: общий ключ


def _exit_of(params: str) -> str:
    return str(json.loads(params or "{}").get("exit_node", "")).strip()


def cascade_sync(db, op: Op, node_id: int, drop: bool = False) -> None:
    """Каскад держится на техническом пользователе (users.notes = «cascade:<id входа>»): на узле выхода это обычный пир со своим
    ключом и счётчиком трафика. Создаёт или удаляет его по настройке «выход» входного узла и обновляет доступ группы «casc»."""
    n = db.execute("SELECT * FROM nodes WHERE id=? AND protocol IN ('amneziawg','trusttunnel','mieru')", (node_id,)).fetchone()
    if not n:
        return
    ex, tag, grp = "" if drop else _exit_of(n["params"]), f"cascade:{node_id}", CASCADE_GROUPS[n["protocol"]]
    row = db.execute("SELECT id, group_code FROM users WHERE notes=?", (tag,)).fetchone()
    shared_id = str(json.loads(n["params"] or "{}").get("cascade_user_id", "")).strip()
    for code, title in CASCADE_TITLES.items():
        db.execute("INSERT OR IGNORE INTO groups VALUES(?,?,?,?,?)", (code, title, 0, "NO_RESET", 0))
    if row and not ex:
        delete_user(db, Op(op.actor), row["id"])
    elif ex and not row and not shared_id:
        e = db.execute("SELECT name FROM nodes WHERE id=?", (ex,)).fetchone()
        core.create_user(db, Op(op.actor), kind="service", group=grp, days=36500, tags="каскад", notes=tag, device_limit=0,
                         label=f"Каскад {n['name']} - {e['name'] if e else ex}")
    elif row and row["group_code"] != grp:
        db.execute("UPDATE users SET group_code=? WHERE id=?", (grp, row["id"]))  # техпользователь, заведённый до разделения групп

    def work():  # группа каждого протокола видит только узлы выхода действующих каскадов этого протокола
        out = {}
        for proto, code in CASCADE_GROUPS.items():
            exits = {int(_exit_of(m["params"])) for m in db.execute("SELECT id, params FROM nodes WHERE protocol=? AND id!=?", (proto, node_id if drop else 0))
                     if _exit_of(m["params"]).isdigit() and (db.execute("SELECT 1 FROM users WHERE notes=?", (f"cascade:{m['id']}",)).fetchone() or str(json.loads(m["params"] or "{}").get("cascade_user_id", "")).strip())}
            db.execute("DELETE FROM group_nodes WHERE group_code=?", (code,))
            for x in exits:
                db.execute("INSERT OR IGNORE INTO group_nodes SELECT ?, id FROM nodes WHERE id=?", (code, x))
            out[code] = sorted(exits)
        return {"exits": out}
    run_op(db, Op(op.actor), "cascade_group", None, work)


def cascade_regroup(db) -> None:
    """При запуске: техпользователи и доступ групп приводятся к текущей схеме (по группе на протокол)."""
    for r in db.execute("SELECT id, params FROM nodes WHERE protocol IN ('amneziawg','trusttunnel','mieru')").fetchall():
        if _exit_of(r["params"]):
            cascade_sync(db, Op("system"), r["id"])


def _awg_state(e: dict, x: dict | None, f: dict) -> tuple[str, str, str]:
    """(класс, статус, пояснение) каскада по состоянию узлов и данным, которые прислал агент входа."""
    if not x:
        return "bad", "выход удалён", ""
    for role, nd in (("вход", e), ("выход", x)):
        if nd["install"] != "installed" or nd["service"] != "running":
            return "bad", f"{role} не запущен", ""
    if e["protocol"] == "snolc":
        if "casc_up" not in f:
            return "warn", "ждём данные агента", "обновите агент входа"
        if f.get("casc_active") == "0":
            return "bad", "клиент каскада остановлен", ""
        detail = f"туннель к {f.get('casc_exit', '?')}"
        return ("ok", "работает", detail) if f["casc_up"] == "1" else ("warn", "нет связи с выходом", detail)
    if e["protocol"] == "trusttunnel":
        if "casc_state" not in f:
            return "warn", "ждём данные агента", "обновите агент входа"
        if f.get("casc_active") == "0":
            return "bad", "клиент каскада остановлен", ""
        proto = {"http3": "QUIC (HTTP/3)", "http2": "HTTP/2"}.get(f.get("casc_proto", ""), f.get("casc_proto", ""))
        detail = f"туннель к {f.get('casc_exit', '?')}" + (f" · {proto}" if proto else "")
        if f["casc_state"] == "CONNECTED":
            return "ok", "работает", detail
        if f["casc_state"] in ("RECOVERING", "WAITING_RECOVERY", "CONNECTING"):
            return "warn", "переподключается к выходу", detail
        return "warn", "состояние неизвестно", detail
    if "casc_hs" not in f:
        return "warn", "ждём данные агента", "обновите агент входа"
    hs = int(f["casc_hs"])
    if hs == -2:
        return "bad", "туннель не отвечает", ""
    if f.get("casc_route") == "0" or f.get("casc_rule") == "0" or f.get("casc_nat") == "0":
        return "bad", "не настроена маршрутизация на входе", ""
    detail = f"клиентов на входе: {f.get('casc_clients', '0')}"
    if hs < 0:
        return "warn", "рукопожатия не было", detail
    if hs > 300:
        return "warn", "рукопожатие давно не обновлялось", detail
    return "ok", "работает", f"рукопожатие {hs} с назад · {detail}"


def cascade_list(db) -> list[dict]:
    """Каскады, которые ведёт панель (AmneziaWG и TrustTunnel): вход, выход, технический пользователь и общее состояние."""
    out = []
    for r in db.execute("SELECT n.*, COALESCE(s.name,'') AS server_name FROM nodes n LEFT JOIN servers s ON s.id=n.server_id "
                        f"WHERE n.protocol IN {CASC_ALL} ORDER BY n.id"):
        ex = _exit_of(r["params"])
        if not ex.isdigit():
            continue
        x = db.execute("SELECT n.*, COALESCE(s.name,'') AS server_name FROM nodes n LEFT JOIN servers s ON s.id=n.server_id WHERE n.id=?", (int(ex),)).fetchone()
        u = db.execute("SELECT id, label, traffic_used_bytes FROM users WHERE notes=?", (f"cascade:{r['id']}",)).fetchone()
        facts = json.loads(r["facts"] or "{}")
        cls, text, detail = _awg_state(dict(r), dict(x) if x else None, facts)
        out.append({"kind": protocols.PROTOCOLS[r["protocol"]][0], "entry": dict(r), "exit": dict(x) if x else None, "user": dict(u) if u else None,
                    "state_class": cls, "state": text, "detail": detail, "removable": True})
    return out


def tt_cascades(db) -> list[dict]:
    """Каскады TrustTunnel: служба tt-cascade на сервере входа сама присылает адрес выхода и своё состояние (агент v20),
    а панель находит по адресу сервер выхода."""
    out = []
    servers = [dict(r) for r in db.execute("SELECT id, name, host FROM servers")]
    for r in db.execute("SELECT n.*, COALESCE(s.name,'') AS server_name FROM nodes n LEFT JOIN servers s ON s.id=n.server_id WHERE n.protocol='trusttunnel' ORDER BY n.id"):
        if protocols.is_deployed("trusttunnel", r["params"]):
            continue  # узлы, которые ведёт панель, показываются вместе с остальными каскадами
        try:
            info = json.loads(json.loads(r["stats"] or "{}").get("ttcasc") or "null")
        except ValueError:
            info = None
        if not info:
            continue
        host = str(info.get("exit", "")).rsplit(":", 1)[0].strip().lower()
        x = next((s for s in servers if s["host"].strip().lower() == host), None)
        state = str(info.get("state", ""))
        stale = not r["stats_at"] or (utcnow() - parse(r["stats_at"])).total_seconds() > 300
        if stale:
            cls, text = "warn", "нет свежих данных агента"
        elif not info.get("active"):
            cls, text = "bad", "служба каскада остановлена"
        elif state == "CONNECTED":
            cls, text = "ok", "работает"
        elif state in ("RECOVERING", "WAITING_RECOVERY", "CONNECTING"):
            cls, text = "warn", "переподключается к выходу"
        else:
            cls, text = "warn", "состояние неизвестно"
        proto = {"http3": "QUIC (HTTP/3)", "http2": "HTTP/2"}.get(info.get("proto", ""), info.get("proto", ""))
        out.append({"kind": "TrustTunnel", "entry": dict(r), "user": None, "adoptable": True,
                    "exit": {"id": x["id"] if x else None, "server_id": x["id"] if x else None, "name": x["name"] if x else host,
                             "server_name": x["name"] if x else "", "host": host, "port": str(info.get("exit", "")).rsplit(":", 1)[-1], "tt": True},
                    "state_class": cls, "state": text, "detail": f"туннель к {info.get('exit', '?')}" + (f" · {proto}" if proto else ""),
                    "removable": False})
    return out


def cascade_create(db, op: Op, entry_server_id: int, exit_node_id: int, name: str = "", hostname: str = "") -> dict:
    """Две кнопки вместо ручной настройки: на сервере входа появляется узел того же протокола с выходом через другой сервер."""
    x = db.execute("SELECT n.*, COALESCE(s.name, n.host) AS server_name FROM nodes n LEFT JOIN servers s ON s.id=n.server_id "
                   f"WHERE n.id=? AND n.protocol IN {CASC_ALL}", (exit_node_id,)).fetchone()
    if not x:
        raise PanelError("bad_exit", "выход должен быть существующим узлом AmneziaWG, TrustTunnel или SNOLC, который ведёт панель")
    proto = x["protocol"]
    if not protocols.is_deployed(proto, x["params"]):
        raise PanelError("bad_exit", "этот узел поставлен вручную: панель не может выдать ему технического пользователя")
    if x["server_id"] == entry_server_id:
        raise PanelError("bad_exit", "вход и выход каскада должны быть на разных серверах")
    if _exit_of(x["params"]):
        raise PanelError("bad_exit", "этот узел сам работает как вход каскада, выбрать его выходом нельзя")
    sv = db.execute("SELECT host FROM servers WHERE id=?", (entry_server_id,)).fetchone()
    if not sv:
        raise PanelError("not_found", "сервер входа не найден", 404)
    used = {r[0] for r in db.execute("SELECT port FROM nodes WHERE server_id=?", (entry_server_id,))}
    port = {"amneziawg": 51820, "snolc": 8443, "mieru": 8445}.get(proto, 443)
    while port in used:
        port += 1
    extra_params = {}
    if proto == "trusttunnel":
        host = (hostname or sv["host"]).strip().lower()
        if re.fullmatch(r"[0-9.:]+", host):
            raise PanelError("bad_hostname", "для TrustTunnel нужен домен входа (TLS не работает с IP-адресом): укажите его в форме")
        extra_params = {"hostname": host}
    label = {"amneziawg": "AWG", "trusttunnel": "Trust Tunnel", "snolc": "SNOLC", "mieru": "Mieru"}[proto]
    res = add_protocol(db, op, entry_server_id, name.strip() or f"{label} через {x['server_name']}", proto, port)
    n = db.execute("SELECT * FROM nodes WHERE id=?", (res["node_id"],)).fetchone()
    core.save_node(db, op, node_id=n["id"], name=n["name"], protocol=proto, host=n["host"], port=n["port"],
                   params={**json.loads(n["params"] or "{}"), **extra_params, "exit_node": str(exit_node_id)}, enabled=True)
    return {"node_id": n["id"], "protocol": proto}


def cascade_adopt(db, op: Op, entry_id: int, exit_port: int = 4443) -> dict:
    """Ручной каскад TrustTunnel (узел с готовой ссылкой и службой tt-cascade, которую агент нашёл на сервере входа) становится
    управляемым: узел входа переводится на настройки панели с техническим пользователем, а на сервере выхода создаётся узел TrustTunnel."""
    n = db.execute("SELECT * FROM nodes WHERE id=? AND protocol='trusttunnel'", (entry_id,)).fetchone()
    if not n or protocols.is_deployed("trusttunnel", n["params"]):
        raise PanelError("bad_node", "это не ручной узел TrustTunnel с каскадом")
    params = json.loads(n["params"] or "{}")
    try:
        info = json.loads(json.loads(n["stats"] or "{}").get("ttcasc") or "null")
    except ValueError:
        info = None
    if not info:
        raise PanelError("no_cascade", "агент входа не сообщил о каскаде: обновите агент и подождите минуту")
    hostname = str(params.get("tls_hostname") or params.get("hostname") or "").strip().lower()
    if not hostname or re.fullmatch(r"[0-9.:]+", hostname):
        raise PanelError("bad_hostname", "у узла входа нет домена (tls_hostname): задайте его в настройках узла")
    exit_host = str(info.get("exit", "")).rsplit(":", 1)[0].strip().lower()
    sv = next((r for r in db.execute("SELECT * FROM servers") if r["host"].strip().lower() == exit_host), None)
    if not sv:
        raise PanelError("no_exit_server", f"сервер выхода ({exit_host}) не найден среди серверов панели")
    if sv["id"] == n["server_id"]:
        raise PanelError("bad_exit", "вход и выход каскада должны быть на разных серверах")
    if re.fullmatch(r"[0-9.:]+", exit_host):
        raise PanelError("bad_hostname", "для выхода нужен домен, а не IP-адрес")
    if not (1 <= int(exit_port) <= 65535):
        raise PanelError("bad_port", "порт вне диапазона")
    x = next((r for r in db.execute("SELECT * FROM nodes WHERE server_id=? AND protocol='trusttunnel' ORDER BY id", (sv["id"],))
              if protocols.is_deployed("trusttunnel", r["params"]) and not _exit_of(r["params"])), None)
    if x:
        exit_id, created = x["id"], False
    else:
        if db.execute("SELECT 1 FROM nodes WHERE server_id=? AND port=?", (sv["id"], int(exit_port))).fetchone():
            raise PanelError("port_busy", "на сервере выхода этот порт уже занят другим протоколом панели")
        exit_id, created = add_protocol(db, op, sv["id"], "Trust Tunnel (выход каскада)", "trusttunnel", int(exit_port))["node_id"], True
        row = db.execute("SELECT * FROM nodes WHERE id=?", (exit_id,)).fetchone()
        public = int(str(info.get("exit", "")).rsplit(":", 1)[-1] or 0)  # порт, на который ходит каскад сейчас, остаётся прежним
        extra_params = {"public_port": public} if public and public != int(exit_port) else {}
        core.save_node(db, op, node_id=exit_id, name=row["name"], protocol="trusttunnel", host=row["host"], port=row["port"],
                       params={**json.loads(row["params"] or "{}"), "hostname": exit_host, **extra_params}, enabled=True)
    new = {**protocols.form_defaults("trusttunnel"), "hostname": hostname, "exit_node": str(exit_id),
           "cascade_proto": info.get("proto") if info.get("proto") in ("http2", "http3") else "http2", "mem_mb": params.get("mem_mb", 256)}
    core.save_node(db, op, node_id=n["id"], name=n["name"], protocol="trusttunnel", host=n["host"], port=n["port"], params=new, enabled=bool(n["enabled"]))
    core.node_command(db, op, exit_id, "install")
    core.node_command(db, op, n["id"], "install")
    return {"entry": n["id"], "exit": exit_id, "exit_created": created}


def cascade_remove(db, op: Op, node_id: int) -> None:
    n = db.execute(f"SELECT * FROM nodes WHERE id=? AND protocol IN {CASC_ALL}", (node_id,)).fetchone()
    if n:
        core.save_node(db, op, node_id=node_id, name=n["name"], protocol=n["protocol"], host=n["host"], port=n["port"],
                       params={k: v for k, v in json.loads(n["params"] or "{}").items() if k != "exit_node"}, enabled=bool(n["enabled"]))


def agent_scope(db, client: dict) -> dict:
    """Что агенту можно обслуживать: свой протокол (прежний токен) или все протоколы сервера."""
    if client["scope"] == "node":
        return {"scope": "node", "nodes": [client["node_id"]]}
    sv = db.execute("SELECT id,name FROM servers WHERE id=?", (client["server_id"],)).fetchone()
    ids = [r[0] for r in db.execute("SELECT id FROM nodes WHERE server_id=? ORDER BY id", (client["server_id"],))]
    return {"scope": "server", "server": dict(sv) if sv else None, "nodes": ids}


def agent_node(db, client: dict, node) -> int:
    """Номер протокола, к которому обращается агент; токену сервера чужие протоколы недоступны."""
    if client["scope"] == "node":
        return client["node_id"]
    if node is None or not db.execute("SELECT 1 FROM nodes WHERE id=? AND server_id=?", (node, client["server_id"])).fetchone():
        raise PanelError("forbidden", "протокол не принадлежит этому серверу", 403)
    return int(node)


PROTECTED_UNITS = ("ssh", "sshd", "docker", "containerd", "nginx", "dbus", "cron", "rsyslog", "networking", "networkd", "network",
                   "ufw", "fail2ban", "postgres", "redis", "remnawave", "qp-agent", "systemd", "getty", "polkit", "user@")


def check_unit(name: str) -> str:
    """Имя службы для удаления с сервера: только безопасные символы и не системные службы."""
    unit = re.sub(r"\.service$", "", (name or "").strip())
    if not re.fullmatch(r"[A-Za-z0-9_.@-]{1,64}", unit):
        raise PanelError("bad_unit", "Имя службы: латиница, цифры, точка, дефис, подчёркивание, до 64 символов.")
    if unit.startswith("systemd-") or any(unit == p or unit.startswith((p + "-", p + ".", p + "@")) for p in PROTECTED_UNITS):
        raise PanelError("bad_unit", f"Служба {unit} системная или нужна самой панели, её удалять нельзя.")
    return unit


def finish_uninstall(db, nid: int) -> bool:
    """Агент подтвердил удаление службы с сервера (команда выполнена, установки нет, ошибок нет) - протокол убирается и из панели."""
    n = db.execute("SELECT * FROM nodes WHERE id=?", (nid,)).fetchone()
    if n and n["cmd"] in ("uninstall", "uninstall_unit") and n["done_seq"] >= n["cmd_seq"] and n["install"] == "none" and not n["last_error"]:
        core.delete_node(db, Op("agent:uninstall"), nid)
        return True
    return False


def server_report(db, sid: int, stats: dict) -> None:
    """Сервер без протоколов тоже должен показывать состояние: агент присылает только показатели сервера."""
    now = iso(utcnow())
    sysm = {k: stats[k] for k in SYS_KEYS if isinstance(stats.get(k), (int, float, str))} if isinstance(stats, dict) else {}
    db.execute("UPDATE servers SET last_seen=?, stats=CASE WHEN ?<>'{}' THEN ? ELSE stats END, "
               "stats_at=CASE WHEN ?<>'{}' THEN ? ELSE stats_at END WHERE id=?",
               (now, json.dumps(sysm), json.dumps(sysm), json.dumps(sysm), now, sid))


def server_status(db, sid: int) -> dict:
    r = db.execute("SELECT * FROM servers WHERE id=?", (sid,)).fetchone()
    if not r:
        raise PanelError("not_found", "сервер не найден", 404)
    return {"online": is_online(r), "last_seen": r["last_seen"]}


def install_command(panel_url: str, token: str) -> str:
    return f"curl -fsSL {panel_url}/agent/install.sh | sudo PANEL_URL={panel_url} NODE_TOKEN={token} sh"


def _ssh_run(host: str, port: int, user: str, password: str, key_text: str, command: str, known_fp: str = "") -> tuple[int, str, str]:
    """Один вызов по SSH. Пароль и ключ живут только в памяти этого вызова; адрес сервера берётся из базы, не из формы."""
    import io
    import socket
    import paramiko
    pkey = None
    if key_text.strip():
        for cls in (paramiko.Ed25519Key, paramiko.RSAKey, paramiko.ECDSAKey):
            try:
                pkey = cls.from_private_key(io.StringIO(key_text.strip() + "\n"), password=password or None)
                break
            except (paramiko.SSHException, ValueError):
                continue
        if pkey is None:
            raise PanelError("ssh_key", "ключ не распознан")
    seen = {}

    class Pin(paramiko.MissingHostKeyPolicy):  # первый вход запоминает отпечаток, следующие сверяют его
        def missing_host_key(self, client, hostname, key):
            seen["fp"] = key.fingerprint
            if known_fp and known_fp != key.fingerprint:
                raise paramiko.SSHException(f"отпечаток ключа сервера изменился (было {known_fp}, пришло {key.fingerprint})")
    cli = paramiko.SSHClient()
    cli.set_missing_host_key_policy(Pin())
    try:
        cli.connect(host, port=port, username=user, password=None if pkey else password, pkey=pkey, timeout=15,
                    banner_timeout=15, auth_timeout=15, look_for_keys=False, allow_agent=False)
        _, out, _ = cli.exec_command(command, timeout=240)
        text = out.read().decode("utf-8", "replace")
        return out.channel.recv_exit_status(), text[-600:], seen.get("fp", "")
    except paramiko.AuthenticationException:
        raise PanelError("ssh_auth", "сервер не принял пароль или ключ")
    except (socket.timeout, TimeoutError, OSError) as exc:
        raise PanelError("ssh_unreachable", f"не удалось подключиться к {host}:{port} ({exc.__class__.__name__})")
    except paramiko.SSHException as exc:
        raise PanelError("ssh_failed", f"ошибка SSH: {exc}")
    finally:
        cli.close()


def connect_prepare(db, sid: int, panel_url: str, port: int, user: str, password: str, key_text: str) -> dict:
    """Кнопка «Подключить агент», шаг 1: проверка полей и новый токен сервера (прежний пока работает)."""
    sv = db.execute("SELECT * FROM servers WHERE id=?", (sid,)).fetchone()
    if not sv:
        raise PanelError("not_found", "сервер не найден", 404)
    user = (user or "root").strip()
    if not re.fullmatch(r"[a-z_][a-z0-9_-]{0,31}", user) or not (1 <= port <= 65535) or not (password or key_text.strip()):
        raise PanelError("bad_ssh", "укажите пользователя, порт и пароль или ключ")
    token = secrets.token_urlsafe(32)
    sudo = "" if user == "root" else "sudo "
    # скрипт сначала скачивается целиком: сбой скачивания не должен выглядеть как успех (пустой ввод для sh)
    cmd = (f"curl -fsSL --max-time 60 {shlex.quote(panel_url + '/agent/install.sh')} -o /tmp/qp-install.sh && "
           f"{sudo}env PANEL_URL={shlex.quote(panel_url)} NODE_TOKEN={token} sh /tmp/qp-install.sh; rc=$?; rm -f /tmp/qp-install.sh; exit $rc")
    db.execute("INSERT INTO api_clients(name,token_hash,scope,node_id,server_id,created_at) VALUES(?,?,?,?,?,?)",
               (f"agent-server-{sid}-{secrets.token_hex(3)}", core.sha(token), "server", None, sid, iso(utcnow())))
    new_id = db.execute("SELECT last_insert_rowid()").fetchone()[0]
    row = db.execute("SELECT value FROM settings WHERE key=?", (f"ssh_fp:{sv['host']}",)).fetchone()
    return {"sid": sid, "host": sv["host"], "port": port, "user": user, "cmd": cmd, "new_id": new_id, "fp": row["value"] if row else ""}


def connect_finish(db, op: Op, ctx: dict, result: tuple[int, str, str] | None) -> dict:
    """Шаг 3: result - ответ SSH-сеанса (None - сеанс не удался). Неудача отзывает новый токен, прежний агент остаётся рабочим."""
    sid = ctx["sid"]
    code, out, fp = result if result else (1, "", "")
    if code != 0:
        db.execute("UPDATE api_clients SET revoked=1 WHERE id=?", (ctx["new_id"],))
        raise PanelError("ssh_install", out.strip().splitlines()[-1] if out.strip() else f"скрипт завершился с кодом {code}")
    if fp and not ctx["fp"]:
        db.execute("INSERT OR REPLACE INTO settings(key,value) VALUES(?,?)", (f"ssh_fp:{ctx['host']}", fp))
    db.execute("UPDATE api_clients SET revoked=1 WHERE scope='server' AND server_id=? AND id<>?", (sid, ctx["new_id"]))
    core._audit(db, op, "connect_agent", None, None, {"server_id": sid, "user": ctx["user"]})  # пароль и ключ не записываются
    return {"server_id": sid}


def touch(db, nid: int) -> None:
    """Агент вышел на связь: помечаем протокол и его сервер."""
    now = iso(utcnow())
    db.execute("UPDATE nodes SET last_seen=? WHERE id=?", (now, nid))
    db.execute("UPDATE servers SET last_seen=? WHERE id=(SELECT server_id FROM nodes WHERE id=?)", (now, nid))


SYS_KEYS = ("cpu", "cores", "mem_total", "mem_used", "disk_total", "disk_used", "load1", "uptime", "rx_bps", "tx_bps",
            "net_rx", "net_tx", "os")


def apply_stats(db, nid: int, b: dict) -> None:
    """Отчёт агента: показатели сервера - на сервер, служба и подключения - на протокол, счётчики трафика - на оба."""
    n = db.execute("SELECT * FROM nodes WHERE id=?", (nid,)).fetchone()
    if not n:
        return
    now = iso(utcnow())
    stats = b.get("stats")
    if isinstance(stats, dict):
        clean = {str(k)[:30]: v for k, v in list(stats.items())[:40]
                 if isinstance(v, (int, float, str)) or k in ("ips", "unit", "top")}
        db.execute("UPDATE nodes SET stats=?, stats_at=? WHERE id=?", (json.dumps(clean, ensure_ascii=False)[:20000], now, nid))
        sysm = {k: clean[k] for k in SYS_KEYS if k in clean}
        sv = db.execute("SELECT * FROM servers WHERE id=?", (n["server_id"],)).fetchone() if n["server_id"] else None
        if sysm and sv:
            db.execute("UPDATE servers SET stats=?, stats_at=? WHERE id=?", (json.dumps(sysm), now, sv["id"]))
        unit = stats.get("unit") or {}
        if "ip_in" in unit or "ip_out" in unit:
            old = json.loads(n["counters"] or "{}")
            din = _delta(old.get("in"), int(unit.get("ip_in", 0)))
            dout = _delta(old.get("out"), int(unit.get("ip_out", 0)))
            db.execute("UPDATE nodes SET counters=? WHERE id=?", (json.dumps({"in": int(unit.get("ip_in", 0)), "out": int(unit.get("ip_out", 0))}), nid))
            if din or dout:
                day = utcnow().strftime("%Y-%m-%d")
                db.execute("INSERT INTO node_usage VALUES(?,?,?,?) ON CONFLICT(node_id,day) DO UPDATE SET "
                           "bytes_in=bytes_in+excluded.bytes_in, bytes_out=bytes_out+excluded.bytes_out", (nid, day, din, dout))
                db.execute("UPDATE nodes SET traffic_used_bytes=traffic_used_bytes+? WHERE id=?", (din + dout, nid))
                if sv:
                    db.execute("UPDATE servers SET traffic_used_bytes=traffic_used_bytes+? WHERE id=?",
                               (int((din + dout) * (sv["multiplier"] or 1.0)), sv["id"]))
    for uid in (b.get("online") or [])[:500]:
        db.execute("UPDATE users SET online_at=?, last_node_id=? WHERE id=?", (now, nid, str(uid)))
    for it in (b.get("usage") or []):
        amount = max(0, int(it.get("bytes", 0)))
        if amount:
            db.execute("UPDATE users SET lifetime_used_bytes=lifetime_used_bytes+?, online_at=?, last_node_id=? WHERE id=?",
                       (amount, now, nid, it.get("user_id")))


def _delta(old, new: int) -> int:
    if old is None:
        return 0           # первый отчёт: точку отсчёта запоминаем, трафик не засчитываем
    return new - old if new >= old else new  # счётчик службы обнулился после перезапуска


def usage_series(db, days=14, node_id=None, server_id=None) -> list[dict]:
    today = utcnow().date()
    wanted = [(today - timedelta(days=i)).isoformat() for i in range(days - 1, -1, -1)]
    q = "SELECT day, SUM(bytes_in) i, SUM(bytes_out) o FROM node_usage WHERE day>=?"
    args = [wanted[0]]
    if node_id:
        q, args = q + " AND node_id=?", args + [node_id]
    elif server_id:
        q, args = q + " AND node_id IN (SELECT id FROM nodes WHERE server_id=?)", args + [server_id]
    got = {r["day"]: (r["i"], r["o"]) for r in db.execute(q + " GROUP BY day", args)}
    return [{"day": d, "in": got.get(d, (0, 0))[0], "out": got.get(d, (0, 0))[1]} for d in wanted]


def shown_port(n) -> int:
    """Порт, который видит клиент: у TrustTunnel за обратным прокси это public_port (443), а не внутренний порт службы (4443)."""
    p = n.get("params") if hasattr(n, "get") else None
    if isinstance(p, str):
        try:
            p = json.loads(p or "{}")
        except ValueError:
            p = {}
    pub = (p or {}).get("public_port")
    return int(pub) if str(pub or "").isdigit() and int(pub) else int(n["port"])


def protocol_rows(db, sid: int) -> list[dict]:
    out = []
    for r in db.execute("SELECT * FROM nodes WHERE server_id=? ORDER BY id", (sid,)):
        d = core._node_view(r)
        d["groups"] = [x[0] for x in db.execute("SELECT group_code FROM group_nodes WHERE node_id=?", (d["id"],))]
        d["stats"] = json.loads(r["stats"] or "{}")
        d["label"] = protocols.PROTOCOLS[d["protocol"]][0]
        out.append(d)
    return out


def latest_agent_version() -> str:
    """Версия агента, которую панель отдаёт по /agent/agent.py."""
    from pathlib import Path
    m = re.search(r'^VERSION = "(\d+)"', (Path(__file__).resolve().parent.parent / "agent" / "agent.py").read_text(encoding="utf-8"), re.M)
    return m.group(1) if m else ""


def server_view(db, r) -> dict:
    d = dict(r)
    d["stats"] = json.loads(r["stats"] or "{}")
    d["online"] = is_online(r)
    d["provider"] = (db.execute("SELECT name FROM providers WHERE id=?", (r["provider_id"],)).fetchone() or [""])[0] if r["provider_id"] else ""
    d["protocols"] = protocol_rows(db, r["id"])
    d["conns"] = sum(p["stats"].get("conns", 0) for p in d["protocols"])
    row = db.execute("SELECT agent_ver FROM nodes WHERE server_id=? AND agent_ver!='' ORDER BY last_seen DESC LIMIT 1", (r["id"],)).fetchone()
    d["agent_ver"], d["agent_latest"] = (row[0] if row else ""), latest_agent_version()
    # прогресс обновления агента по этапам: команда ждёт агента -> агент скачал код и перезапускается (пропал со связи) -> версия сменилась
    pending = db.execute("SELECT 1 FROM nodes WHERE server_id=? AND cmd='update_agent' AND cmd_seq>done_seq", (r["id"],)).fetchone()
    d["agent_upd"] = ({"pct": 35, "text": "Агент получает новый код…"} if d["online"] else {"pct": 80, "text": "Агент перезапускается…"}) if pending else None
    d["agent_old"] = bool(d["agent_ver"]) and d["agent_ver"].isdigit() and d["agent_latest"].isdigit() and int(d["agent_ver"]) < int(d["agent_latest"])
    return d


def server_cards(db) -> list[dict]:
    return [server_view(db, r) for r in db.execute("SELECT * FROM servers ORDER BY sort, id")]


def server_id_of(db, nid: int):
    r = db.execute("SELECT server_id FROM nodes WHERE id=?", (nid,)).fetchone()
    return r["server_id"] if r else None


def server_of_node(db, nid: int) -> dict | None:
    r = db.execute("SELECT s.* FROM servers s JOIN nodes n ON n.server_id=s.id WHERE n.id=?", (nid,)).fetchone()
    return {**dict(r), "online": is_online(r)} if r else None


# ---------------------------------------------------------------- панель обзора
def dashboard(db) -> dict:
    users = [user_row(db, dict(r)) for r in db.execute("SELECT * FROM users")]
    counts = {s: sum(1 for u in users if u["full_status"] == s) for s in STATUSES}
    series = usage_series(db, 14)
    day = utcnow().strftime("%Y-%m-%d")
    month = utcnow().strftime("%Y-%m")

    def tot(rows):
        return sum(r["in"] + r["out"] for r in rows)
    servers = server_cards(db)
    bills = db.execute("SELECT b.*, p.name pname, s.name nname FROM bills b JOIN providers p ON p.id=b.provider_id "
                       "LEFT JOIN servers s ON s.id=b.server_id ORDER BY b.next_billing_at LIMIT 5").fetchall()
    return {"users": len(users), "counts": counts, "online_users": sum(1 for u in users if u["online"]),
            "servers_total": len(servers), "servers_online": sum(1 for s in servers if s["online"] and s["enabled"]),
            "protocols_total": sum(len(s["protocols"]) for s in servers),
            "series": series, "today": tot([s for s in series if s["day"] == day]), "week": tot(series[-7:]),
            "month": sum(r[0] or 0 for r in db.execute("SELECT SUM(bytes_in+bytes_out) FROM node_usage WHERE day LIKE ?", (month + "%",))),
            "used_total": sum(u["traffic_used_bytes"] for u in users), "servers": servers,
            "bills": [dict(b) for b in bills]}


# ---------------------------------------------------------------- биллинг
def provider_save(db, op: Op, pid, name: str, login_url: str) -> dict:
    if not name.strip():
        raise PanelError("bad_name", "укажите название провайдера")

    def work():
        try:
            if pid:
                db.execute("UPDATE providers SET name=?, login_url=? WHERE id=?", (name.strip(), login_url.strip(), pid))
            else:
                db.execute("INSERT INTO providers(name,login_url) VALUES(?,?)", (name.strip(), login_url.strip()))
        except Exception as exc:  # noqa: BLE001
            raise PanelError("exists", "провайдер с таким названием уже есть", 409) from exc
        return {"ok": True}
    return run_op(db, op, "save_provider", None, work)


def provider_delete(db, op: Op, pid: int) -> dict:
    def work():
        if db.execute("SELECT 1 FROM bills WHERE provider_id=?", (pid,)).fetchone():
            raise PanelError("in_use", "у провайдера есть платежи: сначала удалите их", 409)
        db.execute("UPDATE nodes SET provider_id=NULL WHERE provider_id=?", (pid,))
        db.execute("DELETE FROM providers WHERE id=?", (pid,))
        return {"deleted": pid}
    return run_op(db, op, "delete_provider", None, work)


def bill_save(db, op: Op, provider_id: int, server_id, name: str, amount: float, months: int, next_at: str) -> dict:
    try:
        nxt = iso(parse(next_at if "T" in next_at else next_at + "T00:00:00Z"))
    except ValueError:
        raise PanelError("bad_date", "дата платежа: ГГГГ-ММ-ДД")
    if months < 1 or amount < 0:
        raise PanelError("bad_value", "период не меньше месяца, сумма не отрицательная")

    def work():
        if not db.execute("SELECT 1 FROM providers WHERE id=?", (provider_id,)).fetchone():
            raise PanelError("not_found", "провайдер не найден", 404)
        db.execute("INSERT INTO bills(server_id,name,provider_id,amount,period_months,next_billing_at) VALUES(?,?,?,?,?,?)",
                   (server_id or None, name.strip(), provider_id, amount, months, nxt))
        return {"ok": True}
    return run_op(db, op, "save_bill", None, work)


def bill_paid(db, op: Op, bid: int) -> dict:
    def work():
        b = db.execute("SELECT * FROM bills WHERE id=?", (bid,)).fetchone()
        if not b:
            raise PanelError("not_found", "платёж не найден", 404)
        db.execute("INSERT INTO bill_history(provider_id,bill_id,amount,billed_at,note) VALUES(?,?,?,?,?)",
                   (b["provider_id"], bid, b["amount"], iso(utcnow()), b["name"]))
        db.execute("UPDATE bills SET next_billing_at=? WHERE id=?", (iso(add_months(parse(b["next_billing_at"]), b["period_months"])), bid))
        db.execute("DELETE FROM sent_events WHERE key LIKE ?", (f"bill:{bid}:%",))
        return {"bill": bid}
    return run_op(db, op, "bill_paid", None, work)


def bill_delete(db, op: Op, bid: int) -> dict:
    return run_op(db, op, "delete_bill", None, lambda: (db.execute("DELETE FROM bills WHERE id=?", (bid,)), {"deleted": bid})[1])


def billing(db) -> dict:
    bills = [dict(r) for r in db.execute(
        "SELECT b.*, p.name pname, s.name nname FROM bills b JOIN providers p ON p.id=b.provider_id "
        "LEFT JOIN servers s ON s.id=b.server_id ORDER BY b.next_billing_at")]
    now = utcnow()
    for b in bills:
        b["days_left"] = (parse(b["next_billing_at"]) - now).days
    hist = [dict(r) for r in db.execute("SELECT h.*, p.name pname FROM bill_history h JOIN providers p ON p.id=h.provider_id ORDER BY h.id DESC LIMIT 100")]
    month = sum(b["amount"] / b["period_months"] for b in bills)
    return {"providers": [dict(r) for r in db.execute("SELECT * FROM providers ORDER BY name")], "bills": bills,
            "history": hist, "month_total": round(month, 2), "paid_total": round(sum(h["amount"] for h in hist), 2)}


# ---------------------------------------------------------------- API-токены и администраторы
def tokens(db) -> list[dict]:
    return [dict(r) for r in db.execute("SELECT id,name,scope,node_id,server_id,revoked,created_at FROM api_clients ORDER BY id DESC")]


def token_create(db, op: Op, name: str) -> str:
    if not re.match(r"^[A-Za-z0-9_.-]{3,40}$", name):
        raise PanelError("bad_name", "имя токена: 3–40 символов, латиница, цифры, точка, дефис, подчёркивание")
    if db.execute("SELECT 1 FROM api_clients WHERE name=?", (name,)).fetchone():
        raise PanelError("exists", "токен с таким именем уже есть", 409)
    token = secrets.token_urlsafe(32)
    db.execute("INSERT INTO api_clients(name,token_hash,scope,created_at) VALUES(?,?,?,?)", (name, core.sha(token), "bot", iso(utcnow())))
    core._audit(db, op, "create_api_token", None, None, {"name": name})
    return token


def token_revoke(db, op: Op, tid: int) -> None:
    if db.execute("UPDATE api_clients SET revoked=1 WHERE id=?", (tid,)).rowcount == 0:
        raise PanelError("not_found", "токен не найден", 404)
    core._audit(db, op, "revoke_api_token", None, None, {"id": tid})


def admins(db) -> list[dict]:
    return [dict(r) for r in db.execute("SELECT login, role FROM admins ORDER BY login")]


def admin_create(db, op: Op, login: str, password: str, role: str) -> None:
    if not core.LOGIN_RE.match(login):
        raise PanelError("bad_login", "логин: 3–32 символа, латиница, цифры, точка, дефис, подчёркивание")
    if role not in ("admin", "operator"):
        raise PanelError("bad_role", "роль: admin или operator")
    if len(password) < 10:
        raise PanelError("weak_password", "пароль короче 10 символов")
    if db.execute("SELECT 1 FROM admins WHERE login=?", (login,)).fetchone():
        raise PanelError("exists", "такой логин уже занят", 409)
    db.execute("INSERT INTO admins(login,pass_hash,role) VALUES(?,?,?)", (login, core.hash_password(password), role))
    core._audit(db, op, "create_admin", None, None, {"login": login, "role": role})


def admin_update(db, op: Op, login: str, me: str, role: str = "", password: str = "") -> None:
    row = db.execute("SELECT * FROM admins WHERE login=?", (login,)).fetchone()
    if not row:
        raise PanelError("not_found", "администратор не найден", 404)
    if role:
        if role not in ("admin", "operator"):
            raise PanelError("bad_role", "роль: admin или operator")
        if login == me and role != "admin":
            raise PanelError("self", "нельзя снять роль администратора у самого себя")
        db.execute("UPDATE admins SET role=? WHERE login=?", (role, login))
    if password:
        if len(password) < 10:
            raise PanelError("weak_password", "пароль короче 10 символов")
        db.execute("UPDATE admins SET pass_hash=?, session_epoch=session_epoch+1 WHERE login=?", (core.hash_password(password), login))
    core._audit(db, op, "update_admin", None, None, {"login": login, "role": role or None, "password": bool(password)})


def admin_delete(db, op: Op, login: str, me: str) -> None:
    if login == me:
        raise PanelError("self", "нельзя удалить самого себя")
    if db.execute("SELECT COUNT(*) FROM admins WHERE role='admin'").fetchone()[0] <= 1 and \
            db.execute("SELECT role FROM admins WHERE login=?", (login,)).fetchone()["role"] == "admin":
        raise PanelError("last", "нельзя удалить последнего администратора")
    if db.execute("DELETE FROM admins WHERE login=?", (login,)).rowcount == 0:
        raise PanelError("not_found", "администратор не найден", 404)
    core._audit(db, op, "delete_admin", None, {"login": login}, None)


# ---------------------------------------------------------------- фоновые проверки
def _once(db, key: str) -> bool:
    """True, если событие с таким ключом ещё не отправлялось (и отмечает его отправленным)."""
    return db.execute("INSERT OR IGNORE INTO sent_events VALUES(?,?)", (key, iso(utcnow()))).rowcount == 1


def tick(db) -> None:
    """Раз в полминуты: живость узлов, пороги трафика, сроки подписок и платежей, очистка."""
    now = utcnow()
    st = get_settings(db)
    while _results:
        wid, status, at = _results.pop(0)
        db.execute("UPDATE webhooks SET last_status=?, last_at=? WHERE id=?", (status, at, wid))
    for n in db.execute("SELECT * FROM servers WHERE enabled=1").fetchall():
        online = is_online(n)
        if online != bool(n["connected"]):
            db.execute("UPDATE servers SET connected=? WHERE id=?", (int(online), n["id"]))
            if n["last_seen"] or n["connected"]:
                emit(db, "node.online" if online else "node.offline", {"node": n["name"]},
                     f"Сервер {n['name']}: {'снова на связи' if online else 'не отвечает'}")
        if n["traffic_reset_day"] and now.day >= n["traffic_reset_day"] and n["last_reset_month"] != now.strftime("%Y-%m"):
            db.execute("UPDATE servers SET traffic_used_bytes=0, last_reset_month=? WHERE id=?", (now.strftime("%Y-%m"), n["id"]))
            db.execute("UPDATE nodes SET traffic_used_bytes=0 WHERE server_id=?", (n["id"],))
            db.execute("DELETE FROM sent_events WHERE key LIKE ?", (f"srvpct:{n['id']}:%",))
        if n["traffic_limit_bytes"] and n["notify_percent"]:
            pct = n["traffic_used_bytes"] * 100 // n["traffic_limit_bytes"]
            if pct >= n["notify_percent"] and _once(db, f"srvpct:{n['id']}:{now.strftime('%Y-%m')}"):
                emit(db, "node.traffic", {"node": n["name"], "percent": pct}, f"Сервер {n['name']}: израсходовано {pct}% трафика")
    warn = int(st["expiry_warn_days"] or 0)
    for r in db.execute("SELECT * FROM users WHERE blocked=0").fetchall():
        left = (parse(r["expires_at"]) - now).total_seconds() / 86400
        if left <= 0 and _once(db, f"expired:{r['id']}:{r['expires_at']}"):
            emit(db, "user.expired", {"user_id": r["id"], "label": r["label"]}, f"Подписка истекла: {r['label'] or r['id'][:8]}")
        elif 0 < left <= warn and _once(db, f"expiring:{r['id']}:{r['expires_at']}"):
            emit(db, "user.expiring", {"user_id": r["id"], "label": r["label"]}, f"Подписка скоро истечёт: {r['label'] or r['id'][:8]}")
        if r["traffic_limit_bytes"] and r["traffic_used_bytes"] >= r["traffic_limit_bytes"] and \
                _once(db, f"limited:{r['id']}:{r['last_reset_at']}"):
            emit(db, "user.limited", {"user_id": r["id"], "label": r["label"]}, f"Лимит трафика исчерпан: {r['label'] or r['id'][:8]}")
    for b in db.execute("SELECT b.*, p.name pname FROM bills b JOIN providers p ON p.id=b.provider_id").fetchall():
        if 0 <= (parse(b["next_billing_at"]) - now).days <= 3 and _once(db, f"bill:{b['id']}:{b['next_billing_at']}"):
            emit(db, "billing.soon", {"provider": b["pname"], "name": b["name"]}, f"Скоро платёж: {b['pname']} {b['name']} — {b['amount']}")
    keep = (now - timedelta(days=int(st["usage_keep_days"] or 400))).strftime("%Y-%m-%d")
    db.execute("DELETE FROM node_usage WHERE day<?", (keep,))
    db.execute("DELETE FROM sent_events WHERE ts<?", (iso(now - timedelta(days=120)),))
    db.execute("DELETE FROM sub_requests WHERE ts<?", (iso(now - timedelta(days=90)),))


# ---------------------------------------------------------------- форматирование для шаблонов
def human_bytes(n) -> str:
    n = float(n or 0)
    for unit in ("Б", "КиБ", "МиБ", "ГиБ", "ТиБ"):
        if n < 1024 or unit == "ТиБ":
            return f"{n:.0f} {unit}" if unit == "Б" else f"{n:.1f}".replace(".", ",") + f" {unit}"
        n /= 1024


# Европейские форматы: 18.10.2026 22:06, 24-часовое время, десятичная запятая. В базе и в API время остаётся UTC (ISO).
_tz = {"z": ZoneInfo("UTC")}


def _local(ts):
    return parse(ts).astimezone(_tz["z"]) if ts else None


def fmt_dt(ts, secs=False) -> str:
    d = _local(ts)
    return d.strftime("%d.%m.%Y %H:%M" + (":%S" if secs else "")) if d else "—"


def fmt_dts(ts) -> str:
    return fmt_dt(ts, True)


def fmt_dm(ts) -> str:
    d = _local(ts)
    return d.strftime("%d.%m %H:%M") if d else "—"


def fmt_d(ts) -> str:
    d = _local(ts)
    return d.strftime("%d.%m.%Y") if d else "—"


def fmt_num(x) -> str:
    """Число с десятичной запятой, не больше двух знаков; целые без дробной части."""
    if x is None or x == "":
        return "—"
    return (f"{float(x):.2f}".rstrip("0").rstrip(".") if float(x) != int(float(x)) else str(int(float(x)))).replace(".", ",")


def flag(code) -> str:
    """Код страны NL -> флаг (региональные индикаторы Unicode); не код - пустая строка."""
    c = str(code or "").strip().upper()
    return "".join(chr(0x1F1E6 + ord(ch) - 65) for ch in c) if len(c) == 2 and c.isascii() and c.isalpha() else ""


def fmt_gib(b) -> str:
    return fmt_num(round((b or 0) / GIB, 2))


def human_secs(sec) -> str:
    sec = int(sec or 0)
    d, r = divmod(sec, 86400)
    h, r = divmod(r, 3600)
    return f"{d} д {h} ч" if d else f"{h} ч {r // 60} мин" if h else f"{r // 60} мин"


def ago(ts) -> str:
    if not ts:
        return "никогда"
    s = int((utcnow() - parse(ts)).total_seconds())
    return "только что" if s < 45 else f"{s // 60} мин назад" if s < 3600 else f"{s // 3600} ч назад" if s < 172800 else f"{s // 86400} дн назад"


# ---------------------------------------------------------------- геометрия графика трафика
def _smooth(pts):
    """Плавная кривая через точки (Catmull-Rom -> кубические Безье)."""
    if len(pts) < 2:
        return ""
    d = f"M{pts[0][0]:.1f},{pts[0][1]:.1f}"
    for i in range(len(pts) - 1):
        p0, p1, p2, p3 = pts[max(i - 1, 0)], pts[i], pts[i + 1], pts[min(i + 2, len(pts) - 1)]
        c1 = (p1[0] + (p2[0] - p0[0]) / 6, p1[1] + (p2[1] - p0[1]) / 6)
        c2 = (p2[0] - (p3[0] - p1[0]) / 6, p2[1] - (p3[1] - p1[1]) / 6)
        d += f" C{c1[0]:.1f},{c1[1]:.1f} {c2[0]:.1f},{c2[1]:.1f} {p2[0]:.1f},{p2[1]:.1f}"
    return d


def chart_geometry(series: list[dict], w: int = 600, h: int = 150, pad: int = 8) -> dict:
    """Пути для графика с двумя областями (получено/отдано) в системе координат w x h."""
    mx = max([1] + [s["in"] for s in series] + [s["out"] for s in series])
    n = max(len(series) - 1, 1)
    x = lambda i: i * w / n  # noqa: E731
    y = lambda v: h - pad - (v / mx) * (h - 2 * pad)  # noqa: E731
    out = {"max": mx, "w": w, "h": h, "days": [s["day"] for s in series]}
    for key in ("in", "out"):
        pts = [(x(i), y(s[key])) for i, s in enumerate(series)]
        line = _smooth(pts)
        out[key] = line
        out[key + "_fill"] = f"{line} L{w},{h} L0,{h} Z" if line else ""
    return out


# ---------------------------------------------------------------- обновление агентов и серверных частей
def agents_update(db, op: Op, server_ids: list[int] | None = None) -> int:
    """Команда update_agent серверам на связи; без списка - всем, у кого версия агента старее версии в панели. Возвращает число серверов."""
    n = 0
    for r in db.execute("SELECT * FROM servers WHERE enabled=1 ORDER BY id"):
        if server_ids is not None and r["id"] not in server_ids:
            continue
        v = server_view(db, r)
        first = db.execute("SELECT id FROM nodes WHERE server_id=? ORDER BY id LIMIT 1", (r["id"],)).fetchone()
        if first and v["online"] and (server_ids is not None or v["agent_old"]):
            core.node_command(db, op, first["id"], "update_agent")
            n += 1
    return n


def parts_update(db, op: Op, node_ids: list[int] | None = None, protocol: str | None = None) -> tuple[int, list[str]]:
    """Обновление серверной части: повторная установка заставляет агента скачать файл из панели, если его контрольная сумма изменилась,
    и перезапустить службу. Остановленные узлы не трогаем: установка включила бы их. Возвращает (сколько обновлено, пропущенные)."""
    done, skipped = 0, []
    for r in db.execute("SELECT * FROM nodes ORDER BY id"):
        if (node_ids is not None and r["id"] not in node_ids) or (protocol and r["protocol"] != protocol):
            continue
        if not protocols.is_deployed(r["protocol"], r["params"]) or r["install"] != "installed":
            continue
        if r["desired"] != "running" or not r["enabled"]:
            skipped.append(r["name"])
            continue
        core.node_command(db, op, r["id"], "install")
        done += 1
    return done, skipped
