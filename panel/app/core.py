"""Бизнес-логика панели: БД (SQLite), пользователи, тарифные правила, подписка, аудит.

Панель не ведёт биллинг: срок, группу и лимиты ей присылает QuoFortPost, а она
исполняет их идемпотентно (ключ операции op_key) и пишет аудит.
"""
from __future__ import annotations

import base64
import calendar
import hashlib
import hmac
import json
import re
import secrets
import sqlite3
import uuid as uuidlib
from datetime import datetime, timedelta, timezone
from urllib.parse import quote

from . import mimic, protocols, subcrypt

GIB = 1024 ** 3
RESET_STRATEGIES = ("NO_RESET", "DAY", "WEEK", "MONTH", "MONTH_ROLLING")

SCHEMA = """
CREATE TABLE IF NOT EXISTS admins(
  login TEXT PRIMARY KEY, pass_hash TEXT NOT NULL, role TEXT NOT NULL DEFAULT 'admin');
CREATE TABLE IF NOT EXISTS api_clients(
  id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL, token_hash TEXT UNIQUE NOT NULL,
  scope TEXT NOT NULL, node_id INTEGER, revoked INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS groups(
  code TEXT PRIMARY KEY, title TEXT NOT NULL, traffic_limit_gb INTEGER NOT NULL DEFAULT 0,
  reset_strategy TEXT NOT NULL DEFAULT 'NO_RESET', device_limit INTEGER NOT NULL DEFAULT 3);
CREATE TABLE IF NOT EXISTS nodes(
  id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL, protocol TEXT NOT NULL, host TEXT NOT NULL,
  port INTEGER NOT NULL, params TEXT NOT NULL DEFAULT '{}', enabled INTEGER NOT NULL DEFAULT 1,
  version INTEGER NOT NULL DEFAULT 1, applied_version INTEGER NOT NULL DEFAULT 0,
  last_seen TEXT, last_error TEXT, created_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS node_versions(
  node_id INTEGER NOT NULL, version INTEGER NOT NULL, host TEXT, port INTEGER, params TEXT,
  enabled INTEGER, changed_by TEXT, ts TEXT, PRIMARY KEY(node_id, version));
CREATE TABLE IF NOT EXISTS node_logs(
  id INTEGER PRIMARY KEY, node_id INTEGER NOT NULL, ts TEXT NOT NULL, level TEXT, message TEXT);
CREATE TABLE IF NOT EXISTS group_nodes(
  group_code TEXT NOT NULL, node_id INTEGER NOT NULL, PRIMARY KEY(group_code, node_id));
CREATE TABLE IF NOT EXISTS users(
  id TEXT PRIMARY KEY, telegram_id INTEGER UNIQUE, kind TEXT NOT NULL DEFAULT 'paid',
  label TEXT, group_code TEXT NOT NULL, expires_at TEXT NOT NULL, blocked INTEGER NOT NULL DEFAULT 0,
  traffic_limit_bytes INTEGER NOT NULL DEFAULT 0, traffic_used_bytes INTEGER NOT NULL DEFAULT 0,
  reset_strategy TEXT NOT NULL DEFAULT 'NO_RESET', reset_anchor TEXT NOT NULL, last_reset_at TEXT NOT NULL,
  device_limit INTEGER NOT NULL DEFAULT 3, sub_token TEXT UNIQUE NOT NULL, cred_epoch INTEGER NOT NULL DEFAULT 1,
  tags TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '', error_notice TEXT NOT NULL DEFAULT '',
  seq INTEGER, created_at TEXT NOT NULL, updated_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS devices(
  id INTEGER PRIMARY KEY, user_id TEXT NOT NULL, hwid TEXT NOT NULL, name TEXT NOT NULL DEFAULT '',
  platform TEXT NOT NULL DEFAULT '', created_at TEXT NOT NULL, last_seen TEXT NOT NULL,
  UNIQUE(user_id, hwid));
CREATE TABLE IF NOT EXISTS ops(
  op_key TEXT PRIMARY KEY, user_id TEXT, action TEXT, result TEXT, ts TEXT);
CREATE TABLE IF NOT EXISTS audit(
  id INTEGER PRIMARY KEY, ts TEXT NOT NULL, actor TEXT NOT NULL, op_id TEXT NOT NULL,
  correlation_id TEXT, user_id TEXT, action TEXT NOT NULL, before TEXT, after TEXT, result TEXT NOT NULL);
"""


class PanelError(Exception):
    def __init__(self, code: str, message: str, status: int = 400):
        super().__init__(message)
        self.code, self.message, self.status = code, message, status


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


def iso(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def parse(ts: str) -> datetime:
    return datetime.fromisoformat(ts.replace("Z", "+00:00"))


def add_months(dt: datetime, n: int) -> datetime:
    month = dt.month - 1 + n
    year, month = dt.year + month // 12, month % 12 + 1
    day = min(dt.day, calendar.monthrange(year, month)[1])
    return dt.replace(year=year, month=month, day=day)


def clean_name(text) -> str:
    """Имя пользователя: без «собачки» в начале, лишние пробелы убраны."""
    return " ".join(str(text or "").split()).lstrip("@").strip()[:64]


def clean_tags(text) -> str:
    """Теги через запятую: без пустых и повторов, в порядке ввода."""
    seen = []
    for t in str(text or "").replace(";", ",").split(","):
        t = " ".join(t.split())
        if t and t.lower() not in [x.lower() for x in seen]:
            seen.append(t)
    return ", ".join(seen)


def sha(text: str) -> str:
    return hashlib.sha256(text.encode()).hexdigest()


def hash_password(password: str, salt: bytes | None = None) -> str:
    salt = salt or secrets.token_bytes(16)
    digest = hashlib.scrypt(password.encode(), salt=salt, n=2 ** 14, r=8, p=1)
    return salt.hex() + "$" + digest.hex()


def check_password(password: str, stored: str) -> bool:
    salt, digest = stored.split("$")
    probe = hashlib.scrypt(password.encode(), salt=bytes.fromhex(salt), n=2 ** 14, r=8, p=1)
    return hmac.compare_digest(probe.hex(), digest)


def _add_columns(db, table: str, cols: dict) -> None:
    have = {r[1] for r in db.execute(f"PRAGMA table_info({table})")}
    for name, ddl in cols.items():
        if name not in have:
            db.execute(f"ALTER TABLE {table} ADD COLUMN {name} {ddl}")


def connect(path: str) -> sqlite3.Connection:
    db = sqlite3.connect(path, timeout=15, isolation_level=None, check_same_thread=False)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA journal_mode=WAL")
    db.execute("PRAGMA synchronous=NORMAL")  # в WAL безопасно и без fsync на каждую запись агентов
    db.execute("PRAGMA temp_store=MEMORY")
    db.execute("PRAGMA cache_size=-20000")
    db.execute("PRAGMA foreign_keys=ON")
    db.executescript(SCHEMA)
    _add_columns(db, "admins", {"session_epoch": "INTEGER NOT NULL DEFAULT 1"})
    _add_columns(db, "nodes", {
        "desired": "TEXT NOT NULL DEFAULT 'stopped'",   # running | stopped
        "install": "TEXT NOT NULL DEFAULT 'none'",      # none | installed | failed
        "service": "TEXT NOT NULL DEFAULT 'unknown'",   # running | stopped | failed | unknown
        "facts": "TEXT NOT NULL DEFAULT '{}'",          # то, что узел сообщил сам (ключи и т. п.)
        "cmd": "TEXT NOT NULL DEFAULT ''",              # последняя команда агенту
        "cmd_seq": "INTEGER NOT NULL DEFAULT 0",
        "done_seq": "INTEGER NOT NULL DEFAULT 0",
        "agent_ver": "TEXT NOT NULL DEFAULT ''"})
    from . import extra
    extra.migrate(db)
    for code, title, gb, strat, dev in (("vpn", "Основная", 0, "NO_RESET", 3),
                                        ("vpn_wl", "Белые списки", 50, "MONTH_ROLLING", 3)):
        db.execute("INSERT OR IGNORE INTO groups VALUES(?,?,?,?,?)", (code, title, gb, strat, dev))
    db.execute("UPDATE groups SET title='Основная' WHERE code='vpn' AND title='Основной тариф'")  # слово «тариф» в панели не используется
    db.execute("UPDATE groups SET title='Белые списки' WHERE code='vpn_wl' AND title LIKE 'Белые списки, %'")
    for r in db.execute("SELECT id,label FROM users WHERE label LIKE '@%'").fetchall():  # имя пишется без «собачки»
        db.execute("UPDATE users SET label=? WHERE id=?", (clean_name(r["label"]), r["id"]))
    try:
        extra.cascade_regroup(db)  # техпользователи каскадов раскладываются по группам протоколов
    except Exception:  # noqa: BLE001 - запуск панели не должен зависеть от этой уборки
        pass
    return db


# ---------------------------------------------------------------- аудит и идемпотентность
class Op:
    """Контекст одной логической операции: кто, зачем, идемпотентный ключ."""

    def __init__(self, actor: str, op_key: str | None = None, correlation_id: str | None = None):
        self.actor = actor
        self.op_key = op_key
        self.correlation_id = correlation_id or uuidlib.uuid4().hex[:12]
        self.op_id = uuidlib.uuid4().hex


def _audit(db, op: Op, action: str, user_id, before, after, result="ok"):
    db.execute("INSERT INTO audit(ts,actor,op_id,correlation_id,user_id,action,before,after,result)"
               " VALUES(?,?,?,?,?,?,?,?,?)",
               (iso(utcnow()), op.actor, op.op_id, op.correlation_id, user_id, action,
                json.dumps(before, ensure_ascii=False) if before is not None else None,
                json.dumps(after, ensure_ascii=False) if after is not None else None, result))
    try:
        from . import extra
        extra.on_audit(db, op, action, user_id, after, result)
    except Exception:  # noqa: BLE001 - уведомления не должны ломать саму операцию
        pass


def _snapshot(u: dict | None) -> dict | None:
    if not u:
        return None
    keep = ("group_code", "expires_at", "blocked", "traffic_limit_bytes", "traffic_used_bytes",
            "reset_strategy", "device_limit", "cred_epoch")
    return {k: u[k] for k in keep}


def run_op(db, op: Op, action: str, user_id: str | None, fn):
    """Выполняет fn(db) атомарно; повтор с тем же op_key возвращает прежний результат."""
    if op.op_key:
        row = db.execute("SELECT result FROM ops WHERE op_key=?", (op.op_key,)).fetchone()
        if row:
            res = json.loads(row["result"])
            res["replayed"] = True
            return res
    before = _snapshot(_raw_user(db, user_id)) if user_id else None
    db.execute("BEGIN IMMEDIATE")
    try:
        data = fn()
        uid = data.get("user", {}).get("id") if isinstance(data, dict) and "user" in data else user_id
        after = _snapshot(_raw_user(db, uid)) if uid else None
        result = {"op_id": op.op_id, "correlation_id": op.correlation_id, "ok": True, **data}
        if op.op_key:
            db.execute("INSERT INTO ops VALUES(?,?,?,?,?)",
                       (op.op_key, uid, action, json.dumps(result, ensure_ascii=False), iso(utcnow())))
        _audit(db, op, action, uid, before, after)
        db.execute("COMMIT")
        return result
    except Exception as exc:
        db.execute("ROLLBACK")
        _audit(db, op, action, user_id, before, None, result=f"error: {exc}")
        raise


# ---------------------------------------------------------------- пользователи
def _raw_user(db, user_id) -> dict | None:
    if not user_id:
        return None
    row = db.execute("SELECT * FROM users WHERE id=?", (user_id,)).fetchone()
    return dict(row) if row else None


def _apply_resets(db, u: dict) -> dict:
    """Ленивый сброс трафика: MONTH_ROLLING - по дате создания подписки, DAY/WEEK/MONTH - по календарю UTC."""
    if u["reset_strategy"] not in ("MONTH_ROLLING", "DAY", "WEEK", "MONTH"):
        return u
    anchor, last, now = parse(u["reset_anchor"]), parse(u["last_reset_at"]), utcnow()
    day0 = now.replace(hour=0, minute=0, second=0, microsecond=0)
    if u["reset_strategy"] == "DAY":
        boundary = day0
    elif u["reset_strategy"] == "WEEK":
        boundary = day0 - timedelta(days=day0.weekday())
    elif u["reset_strategy"] == "MONTH":
        boundary = day0.replace(day=1)
    else:
        k = 0
        while add_months(anchor, k + 1) <= now:
            k += 1
        boundary = add_months(anchor, k)
    if boundary > last:
        db.execute("UPDATE users SET traffic_used_bytes=0,last_reset_at=? WHERE id=?", (iso(boundary), u["id"]))
        u = {**u, "traffic_used_bytes": 0, "last_reset_at": iso(boundary)}
    return u


def view(db, u: dict, with_token: bool = False) -> dict:
    u = _apply_resets(db, u)
    now = utcnow()
    expired = parse(u["expires_at"]) <= now
    limited = u["traffic_limit_bytes"] > 0 and u["traffic_used_bytes"] >= u["traffic_limit_bytes"]
    status = "disabled" if u["blocked"] else "expired" if expired else "active"
    next_reset = None
    day0 = now.replace(hour=0, minute=0, second=0, microsecond=0)
    if u["reset_strategy"] == "MONTH_ROLLING":
        anchor, k = parse(u["reset_anchor"]), 1
        while add_months(anchor, k) <= now:
            k += 1
        next_reset = iso(add_months(anchor, k))
    elif u["reset_strategy"] == "DAY":
        next_reset = iso(day0 + timedelta(days=1))
    elif u["reset_strategy"] == "WEEK":
        next_reset = iso(day0 + timedelta(days=7 - day0.weekday()))
    elif u["reset_strategy"] == "MONTH":
        next_reset = iso(add_months(day0.replace(day=1), 1))
    devices = [dict(r) for r in db.execute(
        "SELECT hwid,name,platform,created_at,last_seen FROM devices WHERE user_id=? ORDER BY id", (u["id"],))]
    group_codes = [u["group_code"], *[r[0] for r in db.execute(
        "SELECT group_code FROM user_squads WHERE user_id=? ORDER BY group_code", (u["id"],))]]
    out = {k: u[k] for k in ("id", "telegram_id", "kind", "label", "group_code", "expires_at",
                             "traffic_limit_bytes", "traffic_used_bytes", "reset_strategy",
                             "device_limit", "tags", "notes", "error_notice", "created_at")}
    out.update(group_codes=group_codes, status=status, limited=limited, access=(status == "active" and not limited),
               next_reset_at=next_reset, devices=devices, devices_used=len(devices))
    if with_token:
        out["sub_token"] = u["sub_token"]
    return out


def get_user(db, user_id=None, telegram_id=None, with_token=False) -> dict:
    row = (db.execute("SELECT * FROM users WHERE id=?", (user_id,)) if user_id
           else db.execute("SELECT * FROM users WHERE telegram_id=?", (telegram_id,))).fetchone()
    if not row:
        raise PanelError("not_found", "пользователь не найден", 404)
    return view(db, dict(row), with_token)


def _must(db, user_id) -> dict:
    u = _raw_user(db, user_id)
    if not u:
        raise PanelError("not_found", "пользователь не найден", 404)
    return _apply_resets(db, u)


def _group(db, code) -> sqlite3.Row:
    g = db.execute("SELECT * FROM groups WHERE code=?", (code,)).fetchone()
    if not g:
        raise PanelError("bad_group", f"группа {code} не существует")
    return g


def list_users(db, q: str = "", limit: int = 100) -> list[dict]:
    like = f"%{q}%"
    rows = db.execute("SELECT * FROM users WHERE id LIKE ? OR CAST(telegram_id AS TEXT) LIKE ? OR label LIKE ?"
                      " OR tags LIKE ? ORDER BY created_at DESC LIMIT ?", (like, like, like, like, limit)).fetchall()
    return [view(db, dict(r)) for r in rows]


def create_user(db, op: Op, *, telegram_id=None, kind="paid", group="vpn", days=0, label="",
                traffic_limit_bytes=None, device_limit=None, tags="", notes="", reset_strategy=None,
                expires_at=None, groups=None) -> dict:
    """Новый пользователь. Платный и сервисный ничем не отличаются: разметка только тегами вручную.
    groups - список групп (первая основная, остальные дополнительные); без него берётся group."""
    if reset_strategy is not None and reset_strategy not in RESET_STRATEGIES:
        raise PanelError("bad_strategy", "неизвестная стратегия сброса трафика")
    codes = list(dict.fromkeys(groups)) if groups else [group]

    def work():
        if telegram_id is not None and db.execute("SELECT 1 FROM users WHERE telegram_id=?", (telegram_id,)).fetchone():
            raise PanelError("exists", "пользователь с таким Telegram ID уже есть", 409)
        gs = [_group(db, c) for c in codes]
        g = gs[0]
        now = utcnow()
        uid = str(uuidlib.uuid4())
        seq = (db.execute("SELECT COALESCE(MAX(seq),0)+1 FROM users").fetchone()[0])
        limit = g["traffic_limit_gb"] * GIB if traffic_limit_bytes is None else traffic_limit_bytes
        until = iso(parse(expires_at)) if expires_at else iso(now + timedelta(days=days))
        db.execute("INSERT INTO users(id,telegram_id,kind,label,group_code,expires_at,traffic_limit_bytes,"
                   "reset_strategy,reset_anchor,last_reset_at,device_limit,sub_token,seq,tags,notes,created_at,updated_at)"
                   " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                   (uid, telegram_id, kind, clean_name(label), g["code"], until, max(0, limit),
                    reset_strategy or g["reset_strategy"], iso(now), iso(now),
                    g["device_limit"] if device_limit is None else max(0, device_limit),
                    secrets.token_urlsafe(24), seq, clean_tags(tags), notes, iso(now), iso(now)))
        for extra_group in gs[1:]:
            db.execute("INSERT OR IGNORE INTO user_squads VALUES(?,?)", (uid, extra_group["code"]))
        return {"user": get_user(db, uid, with_token=True)}

    return run_op(db, op, "create_user", None, work)


def sync_user(db, op: Op, user_id: str, *, label: str, groups: list[str], expires_at: str,
              tags: str | None = None) -> dict:
    """Apply the billing system's absolute user state without changing its credentials."""
    if not isinstance(groups, list) or not groups:
        raise PanelError("bad_group", "at least one group is required")
    codes = list(dict.fromkeys(groups))

    def work():
        _must(db, user_id)
        primary = _group(db, codes[0])
        for code in codes[1:]:
            _group(db, code)
        fields = {
            "label": clean_name(label),
            "group_code": primary["code"],
            "expires_at": iso(parse(expires_at)),
        }
        if tags is not None:
            fields["tags"] = clean_tags(tags)
        _touch(db, user_id, **fields)
        db.execute("DELETE FROM user_squads WHERE user_id=?", (user_id,))
        for code in codes[1:]:
            db.execute("INSERT INTO user_squads VALUES(?,?)", (user_id, code))
        return {"user": get_user(db, user_id)}

    return run_op(db, op, "sync_user", user_id, work)


def _touch(db, uid, **fields):
    fields["updated_at"] = iso(utcnow())
    cols = ", ".join(f"{k}=?" for k in fields)
    db.execute(f"UPDATE users SET {cols} WHERE id=?", (*fields.values(), uid))


def extend(db, op: Op, user_id: str, days: int) -> dict:
    """Действующая подписка: дни прибавляются к дате окончания; истёкшая: отсчёт от сейчас."""
    def work():
        u = _must(db, user_id)
        base = max(utcnow(), parse(u["expires_at"]))
        _touch(db, user_id, expires_at=iso(base + timedelta(days=days)))
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "extend", user_id, work)


def apply_tariff(db, op: Op, user_id: str, group: str, days: int, *, trial: bool = False) -> dict:
    """Составная операция QuoFortPost «выдать/продлить/сменить тариф».

    - та же группа: дни прибавляются по правилу extend;
    - другая группа: неиспользованные дни сгорают, срок считается от сейчас,
      трафик обнуляется и применяются правила новой группы;
    - vpn_wl: 50 ГиБ без накопления, месячный сброс по дате создания подписки;
      просроченная vpn_wl при продлении стартует с чистого лимита;
    - vpn: лимит снят."""
    def work():
        u = _must(db, user_id)
        g = _group(db, group)
        now = utcnow()
        switching = u["group_code"] != group
        was_expired = parse(u["expires_at"]) <= now
        base = now if switching else max(now, parse(u["expires_at"]))
        fields = dict(group_code=group, expires_at=iso(base + timedelta(days=days)),
                      reset_strategy=g["reset_strategy"], traffic_limit_bytes=g["traffic_limit_gb"] * GIB,
                      device_limit=g["device_limit"], blocked=u["blocked"])
        if switching or (g["reset_strategy"] == "MONTH_ROLLING" and was_expired):
            fields.update(traffic_used_bytes=0, reset_anchor=iso(now), last_reset_at=iso(now))
        _touch(db, user_id, **fields)
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "trial" if trial else "apply_tariff", user_id, work)


def set_blocked(db, op: Op, user_id: str, blocked: bool) -> dict:
    def work():
        _must(db, user_id)
        _touch(db, user_id, blocked=int(blocked))
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "block" if blocked else "unblock", user_id, work)


def set_expiry(db, op: Op, user_id: str, expires_at: str) -> dict:
    def work():
        _must(db, user_id)
        _touch(db, user_id, expires_at=iso(parse(expires_at)))
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "set_expiry", user_id, work)


def set_traffic_limit(db, op: Op, user_id: str, limit_bytes: int) -> dict:
    def work():
        _must(db, user_id)
        _touch(db, user_id, traffic_limit_bytes=max(0, limit_bytes))
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "set_traffic_limit", user_id, work)


def reset_traffic(db, op: Op, user_id: str) -> dict:
    def work():
        _must(db, user_id)
        _touch(db, user_id, traffic_used_bytes=0, last_reset_at=iso(utcnow()))
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "reset_traffic", user_id, work)


def revoke(db, op: Op, user_id: str, rotate_token: bool = True) -> dict:
    """Компрометация: новый токен подписки (старый ссылка сразу мертва) и новая эпоха секретов."""
    def work():
        u = _must(db, user_id)
        fields = dict(cred_epoch=u["cred_epoch"] + 1)
        if rotate_token:
            fields["sub_token"] = secrets.token_urlsafe(24)
        _touch(db, user_id, **fields)
        return {"user": get_user(db, user_id, with_token=True)}
    return run_op(db, op, "revoke", user_id, work)


def set_notice(db, op: Op, user_id: str, text: str, tags=None, notes=None) -> dict:
    def work():
        _must(db, user_id)
        f = {"error_notice": text}
        if tags is not None:
            f["tags"] = tags
        if notes is not None:
            f["notes"] = notes
        _touch(db, user_id, **f)
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "set_notice", user_id, work)


# ---------------------------------------------------------------- устройства
def set_device_limit(db, op: Op, user_id: str, limit: int) -> dict:
    def work():
        _must(db, user_id)
        _touch(db, user_id, device_limit=max(0, limit))
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "set_device_limit", user_id, work)


def add_device(db, op: Op, user_id: str, hwid: str, name="", platform="") -> dict:
    def work():
        u = _must(db, user_id)
        have = db.execute("SELECT 1 FROM devices WHERE user_id=? AND hwid=?", (user_id, hwid)).fetchone()
        if not have:
            used = db.execute("SELECT COUNT(*) FROM devices WHERE user_id=?", (user_id,)).fetchone()[0]
            if u["device_limit"] > 0 and used >= u["device_limit"]:
                raise PanelError("device_limit", "достигнут лимит устройств", 409)
            db.execute("INSERT INTO devices(user_id,hwid,name,platform,created_at,last_seen) VALUES(?,?,?,?,?,?)",
                       (user_id, hwid, name, platform, iso(utcnow()), iso(utcnow())))
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "add_device", user_id, work)


def delete_device(db, op: Op, user_id: str, hwid: str | None) -> dict:
    """hwid=None - полный сброс списка. Эпоха секретов растёт: выданные профили
    удалённого устройства перестают проходить на узлах после обновления списка."""
    def work():
        u = _must(db, user_id)
        if hwid is None:
            db.execute("DELETE FROM devices WHERE user_id=?", (user_id,))
        else:
            if db.execute("DELETE FROM devices WHERE user_id=? AND hwid=?", (user_id, hwid)).rowcount == 0:
                raise PanelError("not_found", "устройство не найдено", 404)
        _touch(db, user_id, cred_epoch=u["cred_epoch"] + 1)
        return {"user": get_user(db, user_id)}
    return run_op(db, op, "delete_device" if hwid else "reset_devices", user_id, work)


# ---------------------------------------------------------------- узлы и группы
def _node_view(r) -> dict:
    d = dict(r)
    d["params"] = json.loads(d["params"] or "{}")
    d["facts"] = json.loads(d.get("facts") or "{}")
    d["groups"] = []
    return d


def list_nodes(db) -> list[dict]:
    out = []
    for r in db.execute("SELECT * FROM nodes ORDER BY id"):
        d = _node_view(r)
        d["groups"] = [x[0] for x in db.execute("SELECT group_code FROM group_nodes WHERE node_id=?", (d["id"],))]
        out.append(d)
    return out


CASCADE_PROTOCOLS = ("amneziawg", "trusttunnel", "mieru")  # протоколы, которые панель умеет каскадировать через технического пользователя


def _check_exit(db, node_id, exit_id, protocol="amneziawg") -> None:
    """Каскад: выход - другой узел того же протокола без своего выхода (цепочки и петли не нужны)."""
    try:
        exit_id = int(str(exit_id).strip())
    except ValueError:
        raise PanelError("bad_exit", "ID узла выхода должен быть числом")
    row = db.execute("SELECT protocol, params FROM nodes WHERE id=?", (exit_id,)).fetchone()
    if exit_id == node_id or not row or row["protocol"] != protocol:
        raise PanelError("bad_exit", "выходом может быть только другой существующий узел того же протокола")
    if str(json.loads(row["params"] or "{}").get("exit_node", "")).strip():
        raise PanelError("bad_exit", "у узла выхода не должно быть своего выхода (цепочки из трёх и более не поддерживаются)")
    if node_id and any(str(json.loads(m["params"] or "{}").get("exit_node", "")).strip() == str(node_id)
                       for m in db.execute("SELECT params FROM nodes WHERE protocol=?", (protocol,))):
        raise PanelError("bad_exit", "этот узел сам служит выходом для другого, ему нельзя задать свой выход")


def save_node(db, op: Op, *, node_id=None, name, protocol, host, port, params, enabled=True, server_id=None) -> dict:
    if protocol not in protocols.PROTOCOLS:
        raise PanelError("bad_protocol", f"протокол {protocol} не поддерживается")
    if not (1 <= int(port) <= 65535):
        raise PanelError("bad_port", "порт вне диапазона")
    if (protocol in CASCADE_PROTOCOLS or protocol == "snolc") and str(params.get("exit_node", "")).strip():
        _check_exit(db, node_id, params["exit_node"], protocol)
    payload = json.dumps(params, ensure_ascii=False, sort_keys=True)

    def work():
        now = iso(utcnow())
        if node_id is None:
            cur = db.execute("INSERT INTO nodes(name,protocol,host,port,params,enabled,created_at) VALUES(?,?,?,?,?,?,?)",
                             (name, protocol, host, int(port), payload, int(enabled), now))
            nid, ver = cur.lastrowid, 1
            from . import extra
            db.execute("UPDATE nodes SET server_id=? WHERE id=?", (server_id or extra.ensure_server(db, host), nid))
        else:
            nid = node_id
            row = db.execute("SELECT version FROM nodes WHERE id=?", (nid,)).fetchone()
            if not row:
                raise PanelError("not_found", "узел не найден", 404)
            ver = row["version"] + 1
            db.execute("UPDATE nodes SET name=?,protocol=?,host=?,port=?,params=?,enabled=?,version=? WHERE id=?",
                       (name, protocol, host, int(port), payload, int(enabled), ver, nid))
        db.execute("INSERT INTO node_versions VALUES(?,?,?,?,?,?,?,?)",
                   (nid, ver, host, int(port), payload, int(enabled), op.actor, now))
        return {"node_id": nid, "version": ver}
    res = run_op(db, op, "save_node", None, work)
    if protocol in CASCADE_PROTOCOLS:
        from . import extra
        extra.cascade_sync(db, op, res["node_id"])
    return res


def rollback_node(db, op: Op, node_id: int, version: int) -> dict:
    row = db.execute("SELECT * FROM node_versions WHERE node_id=? AND version=?", (node_id, version)).fetchone()
    if not row:
        raise PanelError("not_found", "версия не найдена", 404)
    node = db.execute("SELECT name,protocol FROM nodes WHERE id=?", (node_id,)).fetchone()
    return save_node(db, op, node_id=node_id, name=node["name"], protocol=node["protocol"], host=row["host"],
                     port=row["port"], params=json.loads(row["params"]), enabled=bool(row["enabled"]))


def toggle_node(db, op: Op, node_id: int, enabled: bool) -> dict:
    n = db.execute("SELECT * FROM nodes WHERE id=?", (node_id,)).fetchone()
    if not n:
        raise PanelError("not_found", "узел не найден", 404)
    return save_node(db, op, node_id=node_id, name=n["name"], protocol=n["protocol"], host=n["host"],
                     port=n["port"], params=json.loads(n["params"]), enabled=enabled)


def delete_node(db, op: Op, node_id: int) -> dict:
    row = db.execute("SELECT protocol, params FROM nodes WHERE id=?", (node_id,)).fetchone()
    if row and row["protocol"] in CASCADE_PROTOCOLS:  # у удаляемого входа каскада уходит и технический пользователь
        from . import extra
        extra.cascade_sync(db, op, node_id, drop=True)

    def work():
        for table in ("group_nodes", "hosts", "node_versions", "node_logs", "node_usage"):  # всё, что относится к протоколу
            db.execute(f"DELETE FROM {table} WHERE node_id=?", (node_id,))
        db.execute("UPDATE api_clients SET revoked=1 WHERE scope='node' AND node_id=?", (node_id,))
        if db.execute("DELETE FROM nodes WHERE id=?", (node_id,)).rowcount == 0:
            raise PanelError("not_found", "узел не найден", 404)
        return {"deleted": node_id}
    return run_op(db, op, "delete_node", None, work)


def set_group_nodes(db, op: Op, group: str, node_ids: list[int]) -> dict:
    def work():
        _group(db, group)
        db.execute("DELETE FROM group_nodes WHERE group_code=?", (group,))
        for nid in node_ids:
            db.execute("INSERT OR IGNORE INTO group_nodes VALUES(?,?)", (group, nid))
        return {"group": group, "nodes": node_ids}
    return run_op(db, op, "set_group_nodes", None, work)


def create_group(db, op: Op, code: str, title: str, traffic_limit_gb=0, reset_strategy="NO_RESET", device_limit=3):
    def work():
        db.execute("INSERT INTO groups VALUES(?,?,?,?,?)", (code, title, traffic_limit_gb, reset_strategy, device_limit))
        return {"group": code}
    return run_op(db, op, "create_group", None, work)


def log_node(db, node_id: int, level: str, message: str):
    db.execute("INSERT INTO node_logs(node_id,ts,level,message) VALUES(?,?,?,?)",
               (node_id, iso(utcnow()), level, message[:500]))


# ---------------------------------------------------------------- подписка
def user_by_token(db, token: str) -> dict | None:
    row = db.execute("SELECT * FROM users WHERE sub_token=?", (token,)).fetchone()
    return _apply_resets(db, dict(row)) if row else None


def user_nodes(db, u: dict) -> list[dict]:
    from . import extra
    rows = db.execute("SELECT n.* FROM nodes n JOIN group_nodes g ON g.node_id=n.id "
                      "WHERE g.group_code=? AND n.enabled=1 "
                      "AND (n.server_id IS NULL OR n.server_id IN (SELECT id FROM servers WHERE enabled=1)) ORDER BY COALESCE((SELECT sort FROM servers WHERE id=n.server_id), 1000000), COALESCE(n.server_id, 0), n.id",
                      (u["group_code"],)).fetchall()
    seen = {r["id"] for r in rows}
    rows = list(rows) + [r for r in extra.squad_nodes(db, u) if r["id"] not in seen]
    out = []
    for r in rows:
        n = _node_view(r)
        raw = n["params"]
        n["params"] = {**raw, **n["facts"]}  # ссылки строятся из настроек плюс сообщённое узлом
        if n["protocol"] == "trusttunnel" and not raw.get("share_link"):
            n["params"].pop("share_link", None)  # остаток прежней ручной настройки в фактах не должен подменять ссылку панели
        out.append(n)
    return extra.expand_nodes(db, out)


def register_hwid(db, u: dict, hwid: str, name: str, platform: str) -> bool:
    """Привязка устройства при выдаче подписки. False - лимит исчерпан."""
    row = db.execute("SELECT 1 FROM devices WHERE user_id=? AND hwid=?", (u["id"], hwid)).fetchone()
    now = iso(utcnow())
    if row:
        db.execute("UPDATE devices SET last_seen=? WHERE user_id=? AND hwid=?", (now, u["id"], hwid))
        return True
    used = db.execute("SELECT COUNT(*) FROM devices WHERE user_id=?", (u["id"],)).fetchone()[0]
    if u["device_limit"] > 0 and used >= u["device_limit"]:
        return False
    db.execute("INSERT INTO devices(user_id,hwid,name,platform,created_at,last_seen) VALUES(?,?,?,?,?,?)",
               (u["id"], hwid, name, platform, now, now))
    return True


def _refusal(note: str, headers: dict, status: int = 200, **flags: str) -> tuple[str, dict, int]:
    """Тело отказа. Приложение отбрасывает ответ не 2xx целиком (заголовки не читает) и не находит подключений
    в одной строке-комментарии, поэтому отказ идёт с кодом 200: комментарий, ссылка-заглушка с причиной в
    названии (так делает и Remnawave) и та же причина в announce. Настоящих подключений в нём нет."""
    headers = {**headers, "announce": "base64:" + base64.b64encode(note.encode()).decode(), **flags}
    stub = f"vless://00000000-0000-0000-0000-000000000000@127.0.0.1:1?type=tcp&security=none#{quote(note)}"
    return f"# {note}\n{stub}\n", headers, status


def render_subscription(db, secret: bytes, u: dict, hwid: str | None = None, name="", platform="", extra_lines: list[str] | None = None, remote_body: str | None = None, user_agent="") -> tuple[str, dict, int]:
    """Тело подписки: по одной ссылке на строку. Строки с # клиент пропускает."""
    v = view(db, u)
    total = v["traffic_limit_bytes"]
    headers = {"subscription-userinfo": f"upload=0; download={v['traffic_used_bytes']}; total={total}; "
                                        f"expire={int(parse(v['expires_at']).timestamp())}",
               "profile-update-interval": "6", "profile-title": "YPtun"}
    from . import extra
    cfg = extra.get_settings(db)
    headers = extra.sub_headers(db, u, headers)
    if not v["access"]:
        reason = {"disabled": cfg["remark_disabled"], "expired": cfg["remark_expired"]}.get(
            v["status"], cfg["remark_limited"])
        return _refusal(u["error_notice"] or reason, headers)
    if cfg["hwid_enabled"] == "1" and v["device_limit"] > 0:
        # YPtun retries a rejected identity request in compatibility mode without x-hwid.
        # Requiring the identifier for finite limits prevents that fallback from bypassing
        # the device gate. A zero limit is explicitly unlimited and may omit the header.
        if not hwid:
            return _refusal(f"{cfg['remark_devices']}: приложению нужно передать идентификатор устройства", headers, 428)
        if not register_hwid(db, u, hwid, name, platform):
            return _refusal(cfg["remark_devices"], headers, **{"x-hwid-limit": "true", "x-hwid-max-devices-reached": "true"})
    elif hwid and cfg["hwid_enabled"] == "1":
        register_hwid(db, u, hwid, name, platform)
    if remote_body is not None:
        return remote_body, {**headers, "content-type": "application/json; charset=utf-8"}, 200
    ctx = protocols.Ctx(u["id"], u["cred_epoch"], secret, "", u["seq"] or 0)  # в списке приложения — только название протокола из панели
    lines, errors = [], []
    enc = cfg.get("sub_encrypt") == "1"
    for node in user_nodes(db, u):
        try:
            tr = node["params"].get("transport")
            if node["protocol"] == "openflux" and tr in ("oneme", "avito") and not enc:
                raise ValueError(f"{'MAX' if tr == 'oneme' else 'Avito'} выдаётся только в зашифрованной подписке: включите её в настройках подписки")
            link = protocols.build(node, ctx)
            lines.append(subcrypt.encrypt(link) if enc else link)
            lines.append(f"#order:{quote(node['name'], safe='')}")  # приложение собирает ссылки по семействам; по этим строкам вернёт порядок панели
            description = str(node.get("description") or "").strip()
            # Не дублируем локацию в карточке: например, "Хельсинки" +
            # "Финляндия · Хельсинки" выглядит как повтор города в YPtun.
            if "·" in description:
                location_part = description.split("·", 1)[1].strip().casefold()
                if location_part and location_part in str(node["name"]).casefold():
                    description = ""
            if description:  # у ссылки нет поля для описания: приложение берёт его из этой строки по названию
                lines.append(f"#desc:{quote(node['name'], safe='')}={quote(description, safe='')}")
        except ValueError as exc:
            errors.append(f"# {node['name']}: {exc}")
    if extra_lines:
        own = set(lines + errors)
        remna = [line for line in extra_lines if line not in own]
        lines = remna + lines
    if not lines and not errors:  # если нет ни локальных, ни Remnawave-ссылок
        return "# нет доступных подключений: администратору нужно назначить протоколы группе пользователя\n", headers, 200
    return "\n".join(lines + errors) + "\n", headers, 200


def report_usage(db, items: list[dict]) -> int:
    """items: [{user_id, bytes}] от агента узла."""
    n = 0
    for it in items:
        n += db.execute("UPDATE users SET traffic_used_bytes=traffic_used_bytes+? WHERE id=?",
                        (int(it["bytes"]), it["user_id"])).rowcount
    return n


def _cascade_state(db, secret: bytes, n, nd: dict) -> dict | None:
    """Каскад AmneziaWG у входного узла: данные выхода и ключ технического пользователя (на выходе он обычный пир)."""
    exit_id = str(nd["params"].get("exit_node", "")).strip()
    x = db.execute("SELECT * FROM nodes WHERE id=? AND protocol=? AND enabled=1", (exit_id, n["protocol"])).fetchone() if exit_id.isdigit() else None
    row = db.execute("SELECT * FROM users WHERE notes=?", (f"cascade:{n['id']}",)).fetchone()  # технический пользователь этого входа
    if not row:
        shared_id = str(nd["params"].get("cascade_user_id", "")).strip()
        if shared_id:
            row = db.execute("SELECT * FROM users WHERE id=? AND group_code=?", (shared_id, "casc_tt" if n["protocol"] == "trusttunnel" else "casc_mieru" if n["protocol"] == "mieru" else "casc")).fetchone()
    if not x or not row:
        return None
    u = _apply_resets(db, dict(row))
    f = json.loads(x["facts"] or "{}")
    if n["protocol"] == "trusttunnel":  # клиент TrustTunnel на входе ходит на выход под логином технического пользователя
        xp = {**json.loads(x["params"] or "{}"), **f}
        if not view(db, u)["access"] or not f.get("hostname"):
            return None  # выход ещё не установлен: до этого вход работает напрямую, чтобы клиент без сертификата выхода не оставил всех без связи
        transport_address = str(nd["params"].get("transport_address", "")).strip()
        transport_source = str(nd["params"].get("transport_source", "")).strip()
        transport_bridge_port = int(nd["params"].get("transport_bridge_port") or 0)
        transport_interface = str(nd["params"].get("transport_interface", "")).strip()
        # `public_port` is only for a direct client.  A local transport bridge
        # must reach the endpoint's real listener port, otherwise a cascade can
        # accidentally try a closed public port (for example :443 instead of
        # the endpoint service on :4443).
        return {"kind": "trusttunnel", "host": x["host"], "port": int(xp.get("public_port") or x["port"]), "transport_target_port": int(x["port"]), "transport_address": transport_address,
                "transport_source": transport_source, "transport_bridge_port": transport_bridge_port, "transport_interface": transport_interface,
                "hostname": xp["hostname"], "cert": xp.get("cert_pem", ""),
                "username": protocols.tt_username(u["id"]), "password": protocols.Ctx(u["id"], u["cred_epoch"], secret, "").cred("trusttunnel"),
                "proto": nd["params"].get("cascade_proto") or "http2"}
    if n["protocol"] == "mieru":
        xp = {**json.loads(x["params"] or "{}"), **f}
        if not view(db, u)["access"]:
            return None
        return {"kind": "mieru", "host": x["host"], "port": int(xp.get("public_port") or x["port"]),
                "transport": xp.get("transport", "UDP"), "mtu": int(xp.get("mtu", 1280)),
                "username": "u" + str(u["id"]).replace("-", "")[:12],
                "password": protocols.Ctx(u["id"], u["cred_epoch"], secret, "").cred("mieru")}
    keys = ("Jc", "Jmin", "Jmax", "S1", "S2", "H1", "H2", "H3", "H4")
    if not view(db, u)["access"] or not f.get("server_public_key") or not f.get("wg_pool") or any(k not in f for k in keys):
        return None  # выход ещё не установлен или технический пользователь заблокирован: каскад включится, когда всё готово
    priv, _ = protocols.wg_identity(protocols.Ctx(u["id"], u["cred_epoch"], secret, ""))
    xp, i1 = json.loads(x["params"] or "{}"), ""
    if xp.get("mimic") in mimic.KINDS and xp.get("sni"):  # выход просит маскировку: каскадный туннель шлёт тот же сигнатурный пакет
        try:
            i1 = mimic.cps(xp["mimic"], xp["sni"])
        except ValueError:
            pass
    return {"i1": i1, "host": x["host"], "port": x["port"], "endpoint": str(nd["params"].get("exit_endpoint", "")).strip(), "mtu": int(nd["params"].get("exit_mtu") or 0), "server_public_key": f["server_public_key"], "private_key": priv,
            "address": protocols.user_wg_address(u["seq"] or 0, f["wg_pool"]), **{k: f[k] for k in keys}}


def _snolc_cascade(db, nd: dict) -> dict | None:
    """Каскад SNOLC: общий ключ без личных логинов, выходу нужны только адрес и открытый ключ."""
    exit_id = str(nd["params"].get("exit_node", "")).strip()
    x = db.execute("SELECT * FROM nodes WHERE id=? AND protocol='snolc' AND enabled=1", (exit_id,)).fetchone() if exit_id.isdigit() else None
    if not x:
        return None
    f, xp = json.loads(x["facts"] or "{}"), json.loads(x["params"] or "{}")
    if not f.get("public_key"):
        return None  # выход ещё не установлен: вход ничего не пропускает, пока клиент каскада не поднят
    return {"kind": "snolc", "host": x["host"], "port": int(xp.get("public_port") or x["port"]), "public_key": f["public_key"]}


def node_state(db, secret: bytes, node_id: int) -> dict:
    """Что агент узла должен применить: версия конфигурации и допустимые пользователи."""
    n = db.execute("SELECT * FROM nodes WHERE id=?", (node_id,)).fetchone()
    if not n:
        raise PanelError("not_found", "узел не найден", 404)
    groups = [r[0] for r in db.execute("SELECT group_code FROM group_nodes WHERE node_id=?", (node_id,))]
    allowed, seen = [], set()
    for g in groups:
        for r in db.execute("SELECT * FROM users WHERE group_code=? OR id IN (SELECT user_id FROM user_squads WHERE group_code=?)", (g, g)):
            u = _apply_resets(db, dict(r))
            if u["id"] not in seen and view(db, u)["access"]:
                seen.add(u["id"])
                ctx = protocols.Ctx(u["id"], u["cred_epoch"], secret, "")
                item = {"user_id": u["id"], "cred": ctx.cred(n["protocol"])}
                if n["protocol"] in ("trusttunnel", "mieru"):
                    item["username"] = protocols.tt_username(u["id"])
                if n["protocol"] in ("amneziawg", "freeturn"):
                    pool = (json.loads(n["facts"] or "{}").get("wg_pool") or "10.8.0.0/24") if n["protocol"] == "amneziawg" else protocols.freeturn_pool(n)
                    item["public_key"] = protocols.wg_identity(ctx)[1]
                    item["address"] = protocols.user_wg_address(u["seq"] or 0, pool, 3 if n["protocol"] == "freeturn" else 2)
                if n["protocol"] == "turnable":
                    seq = u["seq"] or 0
                    try:
                        item["address"] = protocols.turnable_address(n, seq)
                    except ValueError:
                        continue
                    item["public_key"] = protocols.wg_identity(ctx, "turnable")[1]
                    item["seq"] = seq
                allowed.append(item)
    nd = _node_view(n)
    cascade = _cascade_state(db, secret, n, nd) if n["protocol"] in CASCADE_PROTOCOLS else _snolc_cascade(db, nd) if n["protocol"] == "snolc" else None
    spec = protocols.FORMS.get(nd["protocol"], {})
    cmd = {"seq": nd["cmd_seq"], "action": nd["cmd"], "arg": nd.get("cmd_arg", "")} if nd["cmd_seq"] > nd["done_seq"] and nd["cmd"] else None
    arts = {}
    if spec.get("artifact"):
        prefixes = (spec["artifact"], "mieru") if nd["protocol"] == "mieru" else (spec["artifact"],)
        arts = {a["name"]: a["sha256"] for a in list_artifacts()
                if any(a["name"].startswith(prefix) for prefix in prefixes)}
    node = {k: nd[k] for k in ("id", "name", "protocol", "host", "port", "params", "enabled", "version")}
    if cascade:
        node["cascade"] = cascade
    return {"node": node,
            "allowed": allowed, "desired": nd["desired"], "cmd": cmd, "artifacts": arts,
            "deploy": protocols.is_deployed(nd["protocol"], nd["params"])}


def audit_tail(db, limit=100, user_id=None) -> list[dict]:
    if user_id:
        rows = db.execute("SELECT * FROM audit WHERE user_id=? ORDER BY id DESC LIMIT ?", (user_id, limit))
    else:
        rows = db.execute("SELECT * FROM audit ORDER BY id DESC LIMIT ?", (limit,))
    return [dict(r) for r in rows]


# ---------------------------------------------------------------- учётная запись администратора
LOGIN_RE = re.compile(r"^[A-Za-z0-9_.-]{3,32}$")


def _admin_checked(db, login: str, current: str) -> sqlite3.Row:
    row = db.execute("SELECT * FROM admins WHERE login=?", (login,)).fetchone()
    if not row or not check_password(current, row["pass_hash"]):
        raise PanelError("bad_password", "текущий пароль неверный", 403)
    return row


def change_password(db, op: Op, login: str, current: str, new: str, repeat: str) -> int:
    """Меняет пароль и увеличивает номер сессий: все старые входы перестают работать."""
    row = _admin_checked(db, login, current)
    if new != repeat:
        raise PanelError("mismatch", "новые пароли не совпадают")
    if len(new) < 10:
        raise PanelError("weak_password", "пароль короче 10 символов")
    if new.lower() == login.lower() or new == current:
        raise PanelError("weak_password", "новый пароль не должен совпадать с логином или старым паролем")
    epoch = row["session_epoch"] + 1
    db.execute("UPDATE admins SET pass_hash=?, session_epoch=? WHERE login=?", (hash_password(new), epoch, login))
    _audit(db, op, "change_password", None, {"login": login}, {"login": login})
    return epoch


def change_login(db, op: Op, login: str, current: str, new_login: str) -> None:
    _admin_checked(db, login, current)
    if not LOGIN_RE.match(new_login):
        raise PanelError("bad_login", "логин: 3–32 символа, латиница, цифры, точка, дефис, подчёркивание")
    if new_login != login and db.execute("SELECT 1 FROM admins WHERE login=?", (new_login,)).fetchone():
        raise PanelError("exists", "такой логин уже занят", 409)
    db.execute("UPDATE admins SET login=? WHERE login=?", (new_login, login))
    _audit(db, op, "change_login", None, {"login": login}, {"login": new_login})


# ---------------------------------------------------------------- серверные части (файлы) и службы узлов
ARTIFACT_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{2,80}$")
_sha_cache: dict = {}


def artifact_dir() -> str:
    import os
    d = os.environ.get("PANEL_ARTIFACTS", "/data/artifacts")
    os.makedirs(d, exist_ok=True)
    return d


def list_artifacts() -> list[dict]:
    import os
    d, out = artifact_dir(), []
    for name in sorted(os.listdir(d)):
        full = os.path.join(d, name)
        if not os.path.isfile(full) or not ARTIFACT_NAME.match(name):
            continue
        st = os.stat(full)
        key = (full, st.st_size, st.st_mtime_ns)
        if key not in _sha_cache:
            h = hashlib.sha256()
            with open(full, "rb") as f:
                for chunk in iter(lambda: f.read(1 << 20), b""):
                    h.update(chunk)
            _sha_cache[key] = h.hexdigest()
        out.append({"name": name, "size": st.st_size, "sha256": _sha_cache[key], "path": full})
    return out


def save_artifact(name: str, data: bytes) -> None:
    import os
    if not ARTIFACT_NAME.match(name):
        raise PanelError("bad_name", "имя файла: латиница, цифры, точка, дефис, подчёркивание")
    if len(data) < 1024:
        raise PanelError("bad_file", "файл слишком маленький для серверной части")
    path = os.path.join(artifact_dir(), name)
    with open(path + ".part", "wb") as f:
        f.write(data)
    os.replace(path + ".part", path)


def delete_artifact(name: str) -> bool:
    """Удаляет файл серверной части по безопасному имени. Возвращает True, если файл был удалён."""
    import os
    if not ARTIFACT_NAME.match(name or ""):
        raise PanelError("bad_name", "некорректное имя файла артефакта")
    path = os.path.join(artifact_dir(), name)
    if not os.path.isfile(path):
        return False
    os.remove(path)
    for key in [k for k in _sha_cache if k[0] == path]:
        _sha_cache.pop(key, None)
    return True


def node_command(db, op: Op, node_id: int, action: str, arg: str = "") -> dict:
    """Команда агенту узла: install, start, stop, restart. Агент выполнит её и ответит номером команды."""
    if action not in ("install", "start", "stop", "restart", "uninstall", "uninstall_unit", "drop", "update_agent"):
        raise PanelError("bad_action", "неизвестная команда")
    n = db.execute("SELECT * FROM nodes WHERE id=?", (node_id,)).fetchone()
    if not n:
        raise PanelError("not_found", "узел не найден", 404)
    generic = action in ("drop", "update_agent", "uninstall_unit")  # выполняются агентом на любом узле
    if not generic and not protocols.is_deployed(n["protocol"], n["params"]):
        raise PanelError("manual", "для этого протокола серверная часть ставится вручную")

    def work():
        desired = "stopped" if action in ("stop", "uninstall") else n["desired"] if generic else "running"
        db.execute("UPDATE nodes SET cmd=?, cmd_arg=?, cmd_seq=cmd_seq+1, desired=?, last_error=NULL WHERE id=?",
                   (action, arg, desired, node_id))
        return {"node_id": node_id, "action": action}
    return run_op(db, op, f"node_{action}", None, work)


def create_agent_token(db, op: Op, node_id: int) -> str:
    """Новый токен агента узла; прежние токены этого узла перестают работать. Показывается один раз."""
    if not db.execute("SELECT 1 FROM nodes WHERE id=?", (node_id,)).fetchone():
        raise PanelError("not_found", "узел не найден", 404)
    token = secrets.token_urlsafe(32)
    db.execute("UPDATE api_clients SET revoked=1 WHERE scope='node' AND node_id=?", (node_id,))
    db.execute("INSERT INTO api_clients(name,token_hash,scope,node_id,created_at) VALUES(?,?,?,?,?)",
               (f"agent-node-{node_id}-{secrets.token_hex(3)}", sha(token), "node", node_id, iso(utcnow())))
    _audit(db, op, "create_agent_token", None, None, {"node_id": node_id})
    return token


def apply_node_report(db, node_id: int, b: dict) -> None:
    """Ответ агента: что применено, состояние службы, найденные на узле данные (ключи)."""
    sets, vals = [], []
    if "applied_version" in b:
        sets += ["applied_version=?", "last_error=?"]
        vals += [int(b["applied_version"]), b.get("error")]
    if b.get("service") in ("running", "stopped", "failed", "unknown"):
        sets.append("service=?"); vals.append(b["service"])
    if b.get("install") in ("none", "installed", "failed"):
        sets.append("install=?"); vals.append(b["install"])
    if isinstance(b.get("facts"), dict):
        row = db.execute("SELECT facts FROM nodes WHERE id=?", (node_id,)).fetchone()
        merged = {**json.loads(row["facts"] or "{}"), **{str(k)[:40]: str(v)[:2000] for k, v in b["facts"].items()}}
        sets.append("facts=?"); vals.append(json.dumps(merged, ensure_ascii=False))
    if "done_seq" in b:
        sets.append("done_seq=MAX(done_seq,?)"); vals.append(int(b["done_seq"]))
    if b.get("agent_ver"):
        sets.append("agent_ver=?"); vals.append(str(b["agent_ver"])[:20])
    if sets:
        db.execute(f"UPDATE nodes SET {', '.join(sets)} WHERE id=?", (*vals, node_id))
