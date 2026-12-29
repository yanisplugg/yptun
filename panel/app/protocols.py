"""Построители персональных ссылок для десяти протоколов YPtun.

Формат каждой схемы повторяет то, что уже разбирает клиент (data/importer/*.kt),
кроме masterdns:// - его парсер добавлен в клиент в рамках этой работы.
Каждый построитель принимает параметры узла (dict) и контекст пользователя
(Ctx) и возвращает ровно одну строку-ссылку.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import re
import uuid
import zlib
from dataclasses import dataclass
from urllib.parse import quote, urlencode, urlsplit

from . import mimic, ttlink


@dataclass
class Ctx:
    user_uuid: str
    epoch: int
    secret: bytes
    label: str  # подпись профиля в клиенте
    seq: int = -1  # порядковый номер пользователя: из него считается его адрес в WireGuard (-1 - неизвестен)

    def cred(self, proto: str, size: int = 16) -> str:
        """Персональный секрет: HMAC(секрет панели, uuid:эпоха:протокол).
        Смена epoch (отзыв доступа) меняет все такие секреты разом."""
        msg = f"{self.user_uuid}:{self.epoch}:{proto}".encode()
        return hmac.new(self.secret, msg, hashlib.sha256).hexdigest()[:size * 2]


def _b64u(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode().rstrip("=")


def _need(p: dict, *keys: str) -> None:
    missing = [k for k in keys if p.get(k) in (None, "", [])]
    if missing:
        raise ValueError("не заданы параметры узла: " + ", ".join(missing))


def _frag(ctx: Ctx, node: dict) -> str:
    return quote(f"{ctx.label} {node['name']}".strip(), safe="")


# --- 1. Trust Tunnel: tt://?<base64url TLV>. TLV кодирует сам endpoint
# (`trusttunnel_endpoint export`), панель хранит готовую ссылку узла. К opaque-ссылке нельзя
# дописывать URI fragment: нативный DeepLink.decode принимает всю строку как base64url payload.
# Название для приложения лежит внутри самой ссылки (TLV-тег 12): панель подставляет туда
# название хоста/узла, формат остаётся прежним, поэтому старые версии приложения ссылку читают.
_TT_NAME_TAG = 12


def _tt_items(data: bytes) -> list[tuple[int, bytes]]:
    """TLV ссылки: тег и длина - QUIC-varint (старшие 2 бита первого байта - число байт)."""
    items, i = [], 0

    def varint():
        nonlocal i
        n = 1 << (data[i] >> 6)
        if i + n > len(data):
            raise ValueError("обрыв varint")
        v = data[i] & 0x3F
        for k in range(1, n):
            v = (v << 8) | data[i + k]
        i += n
        return v

    while i < len(data):
        tag, size = varint(), varint()
        if i + size > len(data):
            raise ValueError("обрыв значения")
        items.append((tag, data[i:i + size]))
        i += size
    return items


def _tt_put_varint(n: int) -> bytes:
    if n < 1 << 6:
        return bytes([n])
    if n < 1 << 14:
        return (0x4000 | n).to_bytes(2, "big")
    if n < 1 << 30:
        return (0x80000000 | n).to_bytes(4, "big")
    raise ValueError("слишком длинное значение")


def tt_with_name(link: str, name: str) -> str:
    """Ссылка tt:// с названием `name` в теге 12. Нечитаемую ссылку отдаёт как есть."""
    prefix = "tt://?" if link.startswith("tt://?") else "tt://"
    payload = link[len(prefix):]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", payload):  # b64decode молча пропускает чужие символы
        return link
    try:
        items = _tt_items(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        value = " ".join(name.split())[:60].encode()
        if not value:
            return link
        items = [(t, value if t == _TT_NAME_TAG else v) for t, v in items] +                 ([] if any(t == _TT_NAME_TAG for t, _ in items) else [(_TT_NAME_TAG, value)])
        blob = b"".join(_tt_put_varint(t) + _tt_put_varint(len(v)) + v for t, v in items)
    except (ValueError, IndexError):
        return link
    return prefix + base64.urlsafe_b64encode(blob).decode().rstrip("=")


def tt_username(user_uuid: str) -> str:
    """Логин человека на сервере TrustTunnel: короткий и одинаковый для панели и агента."""
    return "u" + str(user_uuid).replace("-", "")[:12]


def trusttunnel(node: dict, p: dict, ctx: Ctx) -> str:
    if not p.get("share_link"):  # узел, который панель ставит сама: ссылка собирается из личных данных человека и сведений узла
        _need(p, "hostname")
        return ttlink.deeplink(hostname=p["hostname"], addresses=[f"{node['host']}:{p.get('public_port') or node['port']}"], username=tt_username(ctx.user_uuid),
                               password=ctx.cred("trusttunnel"), certificate=p.get("cert_pem", ""),
                               upstream_protocol=p.get("client_proto", "http2"), name=f"{ctx.label} {node['name']}".strip())
    _need(p, "share_link")
    link = str(p["share_link"]).split("#")[0]
    if not link.startswith("tt://"):
        raise ValueError("share_link должен начинаться с tt://")
    return tt_with_name(link, f"{ctx.label} {node['name']}".strip())


# --- 2. AmneziaWG: amneziawg://<base64url(wg-quick INI)>#имя
def _wg_private(ctx: Ctx, namespace="amneziawg") -> bytes:
    raw = bytearray(hashlib.sha256(f"wg:{ctx.cred(namespace, 32)}".encode()).digest())
    raw[0] &= 248
    raw[31] = (raw[31] & 127) | 64
    return bytes(raw)


def wg_public(private: bytes) -> bytes:
    from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey
    from cryptography.hazmat.primitives import serialization as s
    key = X25519PrivateKey.from_private_bytes(private)
    return key.public_key().public_bytes(s.Encoding.Raw, s.PublicFormat.Raw)


def wg_identity(ctx: Ctx, namespace="amneziawg") -> tuple[str, str]:
    """(приватный, публичный) ключи пользователя в base64; один и тот же при
    одинаковых uuid/epoch, поэтому узел получает от панели только публичные."""
    priv = _wg_private(ctx, namespace)
    return base64.b64encode(priv).decode(), base64.b64encode(wg_public(priv)).decode()


def user_wg_address(user_index: int, pool: str, first: int = 2) -> str:
    base = pool.split("/")[0].rsplit(".", 1)[0]
    return f"{base}.{first + user_index % 250}/32"


def amneziawg(node: dict, p: dict, ctx: Ctx) -> str:
    if p.get("wg_pool"):  # узел поставлен агентом: адрес пользователя считается из сети узла так же, как это делает агент
        p = {**p, "address": user_wg_address(max(ctx.seq, 0), p["wg_pool"])}
    _need(p, "server_public_key", "address")
    priv, _ = wg_identity(ctx)
    obf = {k: p.get(k, d) for k, d in
           (("Jc", 4), ("Jmin", 40), ("Jmax", 70), ("S1", 0), ("S2", 0),
            ("H1", 1), ("H2", 2), ("H3", 3), ("H4", 4))}
    title = f"{ctx.label} {node['name']}".strip().replace(chr(10), " ")  # клиент берёт имя из строки-комментария, а не из #фрагмента ссылки
    lines = [f"# {title}", "[Interface]", f"PrivateKey = {priv}", f"Address = {p['address']}",
             f"DNS = {p.get('dns', '1.1.1.1')}", f"MTU = {p.get('mtu', 1280)}"]
    lines += [f"{k} = {v}" for k, v in obf.items()]
    if p.get("mimic") in mimic.KINDS and p.get("sni"):  # маскировка рукопожатия под TLS/QUIC с доменом: сигнатурный пакет I1
        lines.append(f"I1 = {mimic.cps(p['mimic'], p['sni'])}")
    lines += ["", "[Peer]", f"PublicKey = {p['server_public_key']}",
              f"Endpoint = {node['host']}:{node['port']}",
              "AllowedIPs = 0.0.0.0/0, ::/0", "PersistentKeepalive = 25"]
    return f"amneziawg://{_b64u(chr(10).join(lines).encode())}#{_frag(ctx, node)}"


# --- 3. OpenFlux: openflux://v1/<base64url(raw DEFLATE(JSON))>
def openflux(node: dict, p: dict, ctx: Ctx) -> str:
    transports = p.get("transports")
    if not transports and p.get("transport") == "oneme":  # MAX: клиент звонит на аккаунт ноды под своим токеном (токен и uid лежат в ссылке)
        _need(p, "max_uid", "max_client_token")
        transports = [{"type": "oneme", "uid": str(p["max_uid"]), "token": p["max_client_token"]}]
    elif not transports and p.get("transport") == "cupsonline" and not str(p.get("doc_url") or "").strip():  # cups.online без своей ссылки: комнаты нода создала сама
        _need(p, "cups_rooms")
        transports = [{"type": "cupsonline", "url": p["cups_rooms"]}]
    elif not transports and p.get("transport") == "avito":  # Avito: список комнат нода печатает сама (сообщает панели), cookies клиента лежат в ссылке
        _need(p, "avito_rooms")
        transports = [{"type": "avito", "url": p["avito_rooms"], "cookies": p.get("avito_client_cookies") or p["avito_cookies"]}]
    elif not transports:  # узел поставлен из панели: транспорт и адрес документа берём из формы
        _need(p, "doc_url")
        transports = [{"type": p.get("transport", "yandex"), "url": p["doc_url"]}]
    p = {**p, "transports": transports}
    doc = {"name": f"{ctx.label} {node['name']}".strip(),
           "negotiate": bool(p.get("negotiate", False)) and bool(p.get("secret")), "codec": p.get("codec", "raw"),
           "secret": p.get("secret", ""), "context": p.get("context", "yptun"),
           "mode": p.get("mode", ""), "transports": p["transports"]}
    co = zlib.compressobj(9, zlib.DEFLATED, -15)
    packed = co.compress(json.dumps(doc, separators=(",", ":"), ensure_ascii=False).encode()) + co.flush()
    return "openflux://v1/" + _b64u(packed)


# --- 4/5. freeturn:// (режим udp - WireGuard, режим tcp - агрегированный прокси);
# «VK TURN» и «Freeturn» из ТЗ - два режима одной схемы.
def _freeturn(node: dict, p: dict, ctx: Ctx, mode: str) -> str:
    _need(p, "obf_key")
    # FreeTurn 4.x accepts only freeturn://<base64url(JSON)>; the old
    # freeturn://vk?tcp<...> form is not a valid payload for its parser.
    block = {
        "v": 1,
        "provider": p.get("provider", "vk"),
        "peer": f"{node['host']}:{node['port']}",
        "transport": "tcp",
        "mode": mode,
        "obf": p.get("obf_profile", "rtpopus"),
        "key": p["obf_key"],
        "name": f"{ctx.label} {node['name']}".strip(),
    }
    if mode == "tcp":
        block["bond"] = True
        _need(p, "exit_link")
        block["vless"] = p["exit_link"]
    else:
        _need(p, "wg_conf")
        block["wg"] = p["wg_conf"]
    vk = [x for x in re.split(r"[\s,;]+", str(p.get("vk_link") or "")) if x]
    if vk:  # звонки VK для TURN-потоков: клиент кладёт их в поле «ссылки на звонок», вручную вводить не нужно
        block["vk"] = "\n".join(vk)
    return "freeturn://" + _b64u(json.dumps(block, separators=(",", ":"), ensure_ascii=False).encode())


def vkturn(node, p, ctx):
    return _freeturn(node, p, ctx, "tcp")


def freeturn_pool(node: dict) -> str:
    """Сеть WireGuard узла Freeturn; агент строит её из порта так же (recipes.Freeturn.addr)."""
    return f"10.7.{int(node['port']) % 250 + 1}.0/24"


def freeturn(node, p, ctx):
    # личный ключ только тем, чей пир узел уже подтвердил (wg_ready); иначе общая конфигурация, которая работает всегда
    if (str(p.get("personal_wg", "1")).lower() not in ("0", "false", "off") and p.get("wg_server_pub") and ctx.seq >= 0
            and ctx.user_uuid[:8] in str(p.get("wg_ready", "")).split(",")):  # personal_wg=0 в параметрах узла отключает личные ключи
        # узел видит трафик пользователя отдельно, панель считает расход по людям
        priv, _ = wg_identity(ctx)
        p = {**p, "wg_conf": (
            "[Interface]\n"
            f"PrivateKey = {priv}\nAddress = {user_wg_address(ctx.seq, freeturn_pool(node), 3)}\n"  # .2 занят общим пиром
            f"DNS = {p.get('dns', '1.1.1.1')}\nMTU = {int(p.get('mtu', 1200))}\n\n"
            f"[Peer]\nPublicKey = {p['wg_server_pub']}\nEndpoint = 127.0.0.1:{int(p.get('local_port', 9000))}\n"
            "AllowedIPs = 0.0.0.0/0\nPersistentKeepalive = 25\n")}
    return _freeturn(node, p, ctx, "udp")


def turnable_call_id(value):
    value = str(value or "").strip()
    if "://" in value:
        link = urlsplit(value)
        match = re.fullmatch(r"/call/join/([A-Za-z0-9_-]{3,256})/?", link.path)
        value = match[1] if link.scheme == "https" and link.netloc in ("vk.com", "vk.ru") and match else ""
    if not re.fullmatch(r"[A-Za-z0-9_-]{3,256}", value):
        raise ValueError("укажите ссылку на звонок VK или его ID")
    return value


def turnable(node, p, ctx):
    _need(p, "turnable_link", "wg_server_pub")
    address = turnable_address(node, ctx.seq)
    if str(ctx.seq) not in str(p.get("turnable_ready", "")).split(","):
        raise ValueError("личный пир Turnable ещё не синхронизирован")
    private, _ = wg_identity(ctx, "turnable")
    name = f"{ctx.label} {node['name']}".strip()
    port = 9000
    outbound = {
        "type": "wireguard", "server": "127.0.0.1", "server_port": port,
        "local_address": [address], "private_key": private,
        "peer_public_key": p["wg_server_pub"], "mtu": 1200,
    }
    location = {
        "name": name, "engine": "vkturn",
        "vkturn": {"core": "turnable", "turnable_config": p["turnable_link"],
                   "outbound": "wireguard", "listen_port": port},
        "proxy": {"tag": name, "type": "wireguard",
                  "rawOutbound": json.dumps(outbound, separators=(",", ":"))},
    }
    return "yptun://inbound?v=1&d=" + _b64u(json.dumps(location, ensure_ascii=False, separators=(",", ":")).encode())


def turnable_address(node, seq):
    if not 0 <= seq < 252:
        raise ValueError("индекс пользователя вне адресного пула Turnable")
    base = freeturn_pool(node).rsplit(".", 1)[0]
    return f"{base}.{seq + 3}/32"


# --- 6. MasterDNS (новая схема): masterdns://v1?domains=..&key=..&enc=..&resolvers=..
def masterdns(node: dict, p: dict, ctx: Ctx) -> str:
    _need(p, "domains", "key")
    resolvers = p.get("resolvers") or f"{node['host']}:{p.get('public_port') or node['port']}"
    q = {"domains": ",".join(p["domains"]) if isinstance(p["domains"], list) else p["domains"],
         "key": p["key"], "enc": p.get("enc", 1),
         "resolvers": ",".join(resolvers) if isinstance(resolvers, list) else resolvers}
    for opt, short in (("balancing", "bal"), ("duplication", "dup")):
        if p.get(opt):
            q[short] = p[opt]
    if str(p.get("smart_pool", "")).lower() in ("1", "true", "yes", "on"):
        lb = str(p.get("smart_pool_lb") or "auto")
        q.update(smart_pool=1, sp_lb=lb if lb in ("auto", "roundrobin", "weighted", "lowest_latency") else "auto",
                 sp_want=max(1, min(50, int(p.get("smart_pool_want") or 3))),
                 sp_poll=max(0, min(16, int(p.get("smart_pool_download_poll_window") or 0))))
        country = str(p.get("smart_pool_country") or "").upper()
        if re.fullmatch(r"[A-Z]{2}", country):
            q["sp_country"] = country
    if p.get("proxy_link"):
        q["proxy"] = _b64u(p["proxy_link"].encode())
    return "masterdns://v1?" + urlencode(q, safe=",") + "#" + _frag(ctx, node)


# --- 7. qWDTT: qwdtt://config?name=&peer=&hashes=&workers=&port=&pass=
def qwdtt(node: dict, p: dict, ctx: Ctx) -> str:
    _need(p, "password")
    hashes = p.get("hashes") or ""  # без звонков VK ссылка тоже выдаётся: приложение попросит вставить свою при первом подключении
    peer = node["host"]
    if int(node["port"]) != 56000:
        peer = f"[{peer}]:{node['port']}" if ":" in peer else f"{peer}:{node['port']}"
    q = {"name": f"{ctx.label} {node['name']}".strip(), "peer": peer,
         "hashes": ",".join(hashes) if isinstance(hashes, list) else hashes,
         "workers": p.get("workers", 9), "port": p.get("local_port", 9000), "pass": p["password"]}
    if not q["hashes"]:
        del q["hashes"]
    return "qwdtt://config?" + urlencode(q, quote_via=quote)


# --- 8. CSQTT: csqtt://connect?v=2&host=&peer=<порт DTLS>&password=&hashes=a+b
def csqtt(node: dict, p: dict, ctx: Ctx) -> str:
    _need(p, "password")
    hashes = p.get("hashes") or []
    hashes = "+".join(hashes) if isinstance(hashes, list) else hashes
    q = f"v=2&host={quote(node['host'], safe='')}&peer={node['port']}&password={quote(p['password'], safe='')}"
    return f"csqtt://connect?{q}" + (f"&hashes={hashes}" if hashes else "")


# --- 9. OLCRTC: olcrtc://<провайдер>?<транспорт>@<комната>#<ключ 64 hex>%<клиент>$<название>
def olcrtc(node: dict, p: dict, ctx: Ctx) -> str:
    _need(p, "provider", "transport", "room", "key")
    if len(p["key"]) != 64:
        raise ValueError("key должен быть 64 hex-символа")
    client = ctx.cred("olcrtc", 4)
    room = jazz_room(p["room"]) if p["provider"] == "salutejazz" else p["room"]  # клиент ждёт «код:пароль», а в узле могла остаться ссылка
    # Мультикомната: остальные комнаты идут в той же ссылке через «!», название - в конце (`$`) на всю ссылку.
    extra = "".join(f"!{r['provider']}?{r['transport']}@{r['room']}#{r['key']}"
                    for r in olcrtc_extra_rooms(p.get("extra_rooms"), p["key"]))
    return (f"olcrtc://{p['provider']}?{p['transport']}@{room}"
            f"#{p['key']}%{client}{extra}${ctx.label} {node['name']}".strip())


# --- 10. SNOLC: snolc://host:port?key=<hex>#имя
def snolc(node: dict, p: dict, ctx: Ctx) -> str:
    _need(p, "public_key")
    return f"snolc://{node['host']}:{p.get('public_port') or node['port']}?key={p['public_key']}#{_frag(ctx, node)}"


def _pb_varint(value: int) -> bytes:
    out = bytearray()
    while value > 0x7F:
        out.append((value & 0x7F) | 0x80)
        value >>= 7
    out.append(value)
    return bytes(out)


def _pb_bytes(field: int, value: bytes | str) -> bytes:
    if isinstance(value, str):
        value = value.encode()
    return _pb_varint((field << 3) | 2) + _pb_varint(len(value)) + value


def _pb_int(field: int, value: int) -> bytes:
    return _pb_varint(field << 3) + _pb_varint(value)


# Mieru clients need a full ClientConfig, not the convenient mierus:// fragment:
# a new YPtun installation rejects the latter because it has no active profile.
def mieru(node: dict, p: dict, ctx: Ctx) -> str:
    user = "u" + str(ctx.user_uuid).replace("-", "")[:12]
    password = ctx.cred("mieru")
    port = int(p.get("public_port") or node["port"])
    # expand_nodes already substitutes the host remark here; Mieru needs the
    # same value in both profileName and activeProfile to display it to YPtun.
    profile_name = str(node.get("name") or "YPTun").strip() or "YPTun"
    transport = {"UDP": 1, "TCP": 2}.get(p.get("transport", "UDP").upper(), 1)
    multiplexing = {
        "MULTIPLEXING_OFF": 1, "MULTIPLEXING_LOW": 2,
        "MULTIPLEXING_MIDDLE": 3, "MULTIPLEXING_HIGH": 4,
    }.get(p.get("multiplexing", "MULTIPLEXING_LOW"), 2)
    handshake = {"HANDSHAKE_STANDARD": 1, "HANDSHAKE_NO_WAIT": 2}.get(
        p.get("handshake_mode", "HANDSHAKE_STANDARD"), 1
    )
    binding = _pb_int(1, port) + _pb_int(2, transport)
    endpoint = _pb_bytes(2, node["host"]) + _pb_bytes(3, binding)
    account = _pb_bytes(1, user) + _pb_bytes(2, password)
    profile = (
        _pb_bytes(1, profile_name) + _pb_bytes(2, account) + _pb_bytes(3, endpoint)
        + _pb_int(4, int(p.get("mtu", 1280)))
        + _pb_bytes(5, _pb_int(1, multiplexing)) + _pb_int(6, handshake)
    )
    config = (
        _pb_bytes(1, profile) + _pb_bytes(2, profile_name)
        + _pb_int(3, 8964) + _pb_int(4, 1080) + _pb_int(6, 4) + _pb_int(7, 0)
    )
    return "mieru://" + base64.b64encode(config).decode()


# протоколы, которых нет в списке для добавления; уже созданные узлы продолжают работать и отдавать ссылки
HIDDEN = {"csqtt"}

def naive(node, p, ctx):
    host = node["host"]
    if not re.fullmatch(r"[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+", host):
        raise ValueError("NaiveProxy: нужен домен TLS")
    return (f"naive+https://{quote(ctx.user_uuid, safe='')}:{ctx.cred('naive')}@"
            f"{host}:{int(node['port'])}#{_frag(ctx, node)}")


# --- 13. VLESS (Xray / sing-box): TCP / xHTTP / WS / gRPC / HTTPUpgrade + REALITY / TLS / none
def _vless_uuid(ctx: Ctx) -> str:
    """Детерминированный UUID из внутреннего ID пользователя (совпадает с agent/recipes.py)."""
    return str(uuid.uuid5(uuid.NAMESPACE_URL, f"yptun:{ctx.user_uuid}"))


def vless(node: dict, p: dict, ctx: Ctx) -> str:
    user_id = str(p.get("uuid") or "").strip() or _vless_uuid(ctx)
    port = int(p.get("public_port") or node["port"])
    net = str(p.get("type") or "tcp").strip().lower()
    security = str(p.get("security") or "reality").strip().lower()
    encryption = str(p.get("encryption") or "none").strip() or "none"
    q: list[tuple[str, str]] = [("type", net), ("encryption", encryption), ("security", security)]
    # Согласовано с дефолтами серверного рецепта Xray (agent/recipes.py): TCP+REALITY => vision, sni www.microsoft.com
    flow = str(p.get("flow") or "").strip()
    if not flow and security == "reality" and net == "tcp":
        flow = "xtls-rprx-vision"
    if flow:
        q.append(("flow", flow))
    sni = str(p.get("sni") or "").strip()
    if not sni and security == "reality":
        sni = "www.microsoft.com"
    if sni:
        q.append(("sni", sni))
    if p.get("fp"):
        q.append(("fp", str(p["fp"]).strip()))
    if p.get("alpn"):
        q.append(("alpn", str(p["alpn"]).strip()))
    if security == "reality":
        _need(p, "pbk")
        q.append(("pbk", str(p["pbk"]).strip()))
        if p.get("sid"):
            q.append(("sid", str(p["sid"]).strip()))
        if p.get("spx"):
            q.append(("spx", str(p["spx"]).strip()))
    elif security == "tls" and p.get("insecure"):
        q.append(("allowInsecure", "1"))
    if net in ("ws", "httpupgrade", "xhttp", "splithttp"):
        if p.get("path"):
            q.append(("path", str(p["path"]).strip()))
        if p.get("host"):
            q.append(("host", str(p["host"]).strip()))
        if net in ("xhttp", "splithttp") and p.get("xhttp_mode"):
            q.append(("mode", str(p["xhttp_mode"]).strip()))
    elif net == "grpc" and p.get("service_name"):
        q.append(("serviceName", str(p["service_name"]).strip()))
    if p.get("extra"):
        q.append(("extra", str(p["extra"]).strip()))
    host = f"[{node['host']}]" if ":" in str(node["host"]) and not str(node["host"]).startswith("[") else node["host"]
    return f"vless://{quote(user_id, safe='')}@{host}:{port}?{urlencode(q)}#{_frag(ctx, node)}"


# --- 14. Hysteria 2 (внешний сервер): hysteria2://password@host:port?sni=...&obfs=...#имя
def hysteria2(node: dict, p: dict, ctx: Ctx) -> str:
    password = str(p.get("password") or "").strip() or ctx.cred("hysteria2")
    port = int(p.get("public_port") or node["port"])
    q: list[tuple[str, str]] = []
    if p.get("sni"):
        q.append(("sni", str(p["sni"]).strip()))
    if p.get("alpn"):
        q.append(("alpn", str(p["alpn"]).strip()))
    obfs = str(p.get("obfs") or "none").strip().lower()
    if obfs and obfs != "none":
        q.append(("obfs", obfs))
        if p.get("obfs_password"):
            q.append(("obfs-password", str(p["obfs_password"]).strip()))
        if obfs == "gecko":
            if int(p.get("min_packet_size") or 0) > 0:
                q.append(("minPacketSize", str(int(p["min_packet_size"]))))
            if int(p.get("max_packet_size") or 0) > 0:
                q.append(("maxPacketSize", str(int(p["max_packet_size"]))))
    if p.get("mport"):
        q.append(("mport", str(p["mport"]).strip()))
    if int(p.get("up_mbps") or 0) > 0:
        q.append(("up", str(int(p["up_mbps"]))))
    if int(p.get("down_mbps") or 0) > 0:
        q.append(("down", str(int(p["down_mbps"]))))
    if p.get("pin_sha256"):
        q.append(("pinSHA256", str(p["pin_sha256"]).strip()))
    if p.get("insecure"):
        q.append(("insecure", "1"))
    host = f"[{node['host']}]" if ":" in str(node["host"]) and not str(node["host"]).startswith("[") else node["host"]
    query = f"?{urlencode(q)}" if q else ""
    return f"hysteria2://{quote(password, safe='')}@{host}:{port}{query}#{_frag(ctx, node)}"


# --- 15. Trojan (внешний сервер): trojan://password@host:port?...#имя
def trojan(node: dict, p: dict, ctx: Ctx) -> str:
    password = str(p.get("password") or "").strip() or ctx.cred("trojan")
    port = int(p.get("public_port") or node["port"])
    net = str(p.get("type") or "tcp").strip().lower()
    security = str(p.get("security") or "tls").strip().lower()
    q: list[tuple[str, str]] = [("type", net), ("security", security)]
    if p.get("sni"):
        q.append(("sni", str(p["sni"]).strip()))
    if p.get("fp"):
        q.append(("fp", str(p["fp"]).strip()))
    if p.get("alpn"):
        q.append(("alpn", str(p["alpn"]).strip()))
    if security == "reality":
        _need(p, "pbk")
        q.append(("pbk", str(p["pbk"]).strip()))
        if p.get("sid"):
            q.append(("sid", str(p["sid"]).strip()))
        if p.get("spx"):
            q.append(("spx", str(p["spx"]).strip()))
    elif security == "tls" and p.get("insecure"):
        q.append(("allowInsecure", "1"))
    if net in ("ws", "httpupgrade"):
        if p.get("path"):
            q.append(("path", str(p["path"]).strip()))
        if p.get("host"):
            q.append(("host", str(p["host"]).strip()))
    elif net == "grpc" and p.get("service_name"):
        q.append(("serviceName", str(p["service_name"]).strip()))
    host = f"[{node['host']}]" if ":" in str(node["host"]) and not str(node["host"]).startswith("[") else node["host"]
    return f"trojan://{quote(password, safe='')}@{host}:{port}?{urlencode(q)}#{_frag(ctx, node)}"


# --- 16. VMess (внешний сервер): vmess://<base64 JSON>
def vmess(node: dict, p: dict, ctx: Ctx) -> str:
    user_id = str(p.get("uuid") or "").strip() or ctx.user_uuid
    port = int(p.get("public_port") or node["port"])
    net = str(p.get("type") or "tcp").strip().lower()
    path = str(p.get("service_name") or p.get("path") or "").strip() if net == "grpc" else str(p.get("path") or "").strip()
    doc = {
        "v": "2",
        "ps": f"{ctx.label} {node['name']}".strip(),
        "add": str(node["host"]).strip(),
        "port": str(port),
        "id": user_id,
        "aid": str(int(p.get("aid") or 0)),
        "scy": str(p.get("scy") or "auto").strip(),
        "net": net,
        "type": "none",
        "host": str(p.get("host") or "").strip(),
        "path": path,
        "tls": "tls" if str(p.get("security") or "none").strip().lower() == "tls" else "",
        "sni": str(p.get("sni") or "").strip(),
        "alpn": str(p.get("alpn") or "").strip(),
        "fp": str(p.get("fp") or "").strip(),
    }
    if p.get("insecure"):
        doc["allowInsecure"] = "1"
    return "vmess://" + base64.b64encode(json.dumps(doc, ensure_ascii=False, separators=(",", ":")).encode()).decode()


# --- 17. Shadowsocks (внешний сервер): SIP002 ss://base64url(method:password)@host:port#имя
def shadowsocks(node: dict, p: dict, ctx: Ctx) -> str:
    method = str(p.get("method") or "aes-256-gcm").strip()
    password = str(p.get("password") or "").strip() or ctx.cred("shadowsocks")
    port = int(p.get("public_port") or node["port"])
    userinfo = _b64u(f"{method}:{password}".encode())
    host = f"[{node['host']}]" if ":" in str(node["host"]) and not str(node["host"]).startswith("[") else node["host"]
    query = f"?{urlencode([('plugin', str(p['plugin']).strip())])}" if p.get("plugin") else ""
    return f"ss://{userinfo}@{host}:{port}{query}#{_frag(ctx, node)}"


# --- 18. TUIC v5 (внешний сервер): tuic://uuid:password@host:port?...#имя
def tuic(node: dict, p: dict, ctx: Ctx) -> str:
    user_id = str(p.get("uuid") or "").strip() or ctx.user_uuid
    password = str(p.get("password") or "").strip() or ctx.cred("tuic")
    port = int(p.get("public_port") or node["port"])
    q: list[tuple[str, str]] = [
        ("congestion_control", str(p.get("congestion_control") or "bbr").strip().lower()),
        ("udp_relay_mode", str(p.get("udp_relay_mode") or "native").strip().lower()),
    ]
    if p.get("alpn"):
        q.append(("alpn", str(p["alpn"]).strip()))
    if p.get("sni"):
        q.append(("sni", str(p["sni"]).strip()))
    if p.get("insecure"):
        q.append(("allow_insecure", "1"))
    host = f"[{node['host']}]" if ":" in str(node["host"]) and not str(node["host"]).startswith("[") else node["host"]
    return f"tuic://{quote(user_id, safe='')}:{quote(password, safe='')}@{host}:{port}?{urlencode(q)}#{_frag(ctx, node)}"


# --- 19. Произвольная внешняя ссылка (любой сторонний протокол)
def custom(node: dict, p: dict, ctx: Ctx) -> str:
    _need(p, "share_link")
    link = str(p["share_link"]).strip()
    if "://" not in link:
        raise ValueError("ссылка должна содержать схему (например vless://, hysteria2://, tuic://, anytls://)")
    if "#" not in link and not link.startswith(("vmess://", "tt://", "openflux://", "mieru://")):
        return f"{link}#{_frag(ctx, node)}"
    return link


PROTOCOLS = {
    "naive": ("NaiveProxy", naive, []),
    "turnable": ("Turnable", turnable, ["turnable_link", "wg_server_pub", "turnable_ready"]),
    "trusttunnel": ("Trust Tunnel", trusttunnel, []),
    "amneziawg": ("AmneziaWG", amneziawg, ["server_public_key", "address"]),
    "openflux": ("OpenFlux", openflux, ["doc_url"]),
    "vkturn": ("VK TURN", vkturn, ["obf_key", "exit_link"]),
    "freeturn": ("Freeturn", freeturn, ["obf_key", "wg_conf"]),
    "masterdns": ("MasterDNS", masterdns, ["domains", "key"]),
    "qwdtt": ("QWDTT", qwdtt, ["password"]),
    "csqtt": ("CSQTT", csqtt, ["password"]),
    "olcrtc": ("OLCRTC", olcrtc, ["provider", "transport", "room", "key"]),
    "snolc": ("SNOLC", snolc, ["public_key"]),
    "mieru": ("Mieru", mieru, []),
    "vless": ("VLESS", vless, []),
    "hysteria2": ("Hysteria 2", hysteria2, []),
    "trojan": ("Trojan", trojan, []),
    "vmess": ("VMess", vmess, []),
    "shadowsocks": ("Shadowsocks", shadowsocks, []),
    "tuic": ("TUIC v5", tuic, []),
    "custom": ("Своя ссылка", custom, ["share_link"]),
}


def build(node: dict, ctx: Ctx) -> str:
    entry = PROTOCOLS.get(node["protocol"])
    if not entry:
        raise ValueError(f"неизвестный протокол {node['protocol']}")
    params = node["params"] if isinstance(node["params"], dict) else json.loads(node["params"] or "{}")
    return entry[1](node, params, ctx)


# ---------------------------------------------------------------- формы настройки узлов
# Поле: (ключ, подпись, тип, значение по умолчанию, подсказка, обязательное)
# Типы: text, int, bool, secret, area, select:знач=подпись|знач=подпись
def _f(key, label, kind="text", default="", help="", required=False):
    return {"key": key, "label": label, "kind": kind, "default": default, "help": help, "required": required}


MEM = _f("mem_mb", "Лимит памяти службы, МБ", "int", 256, "Служба не сможет занять больше. Важно для небольших серверов.")

# deploy=True: агент умеет сам поставить серверную часть (рецепт есть в agent/recipes.py);
# deploy=False: панель выдаёт ссылки, а серверная часть ставится вручную.
FORMS = {
    "naive": {"deploy": True, "artifact": "naive-server", "net": "tcp", "port": 8460,
              "about": "NaiveProxy через HTTPS с личными ключами. Выход через локальный SOCKS5 каскада.",
              "fields": [_f("socks_port", "Порт локального SOCKS5", "int", "", required=True), MEM]},
    "turnable": {"deploy": True, "artifact": "turnable-server", "net": "udp", "port": 56000,
                 "about": "Turnable через VK с выходом WireGuard. Подписка выдаёт профиль YPtun для Android.",
                 "fields": [_f("call_id", "Звонок VK", "secret", "", "Ссылка https://vk.ru/call/join/… или ID звонка", True), MEM]},
    "mieru": {"deploy": True, "artifact": "mita", "net": "udp", "port": 8445,
               "about": "Mieru / mita с личными учётными данными. Для каскада входной mita отправляет весь трафик через локальный клиент mieru на выходной узел.",
               "fields": [
                   _f("public_port", "Порт для клиентов", "int", 8445, "UDP-порт Mieru; на каскадных узлах должен совпадать с доступным внешним UDP-портом"),
                   _f("transport", "Транспорт", "select:UDP=UDP|TCP=TCP", "UDP"),
                   _f("mtu", "MTU", "int", 1280),
                   _f("multiplexing", "Мультиплексирование", "select:MULTIPLEXING_OFF=выкл|MULTIPLEXING_LOW=низкое|MULTIPLEXING_MIDDLE=среднее|MULTIPLEXING_HIGH=высокое", "MULTIPLEXING_LOW"),
                   _f("handshake_mode", "Рукопожатие", "select:HANDSHAKE_STANDARD=обычное|HANDSHAKE_NO_WAIT=0-RTT", "HANDSHAKE_STANDARD"), MEM]},
    "snolc": {"deploy": True, "artifact": "snolc-server", "net": "tcp", "port": 8444,
              "about": "Выходной узел SNOLC (Noise поверх TCP). Ключи создаются на узле при установке.",
              "facts": ["public_key"], "fields": [
                  _f("public_port", "Порт для клиентов", "int", "", "Если клиенты ходят не на порт узла (например, 443 через nginx stream, который по первым байтам отличает TLS сайта от рукопожатия SNOLC). Пусто - порт узла."),
                  _f("exit_node", "Каскад: ID узла выхода", "int", "", "Пусто - трафик выходит с этого сервера. Иначе ID другого узла SNOLC (на другом сервере): клиенты подключаются сюда, а в интернет трафик выходит через тот узел. Пока выход не готов, вход ничего не пропускает (напрямую не выходит)."), MEM]},
    "masterdns": {"deploy": True, "artifact": "masterdns-server", "net": "udp", "port": 53,
                  "about": "Туннель через DNS. Для боевой работы домену нужна NS-запись на этот узел. Ключ шифрования создаётся на узле.",
                  "facts": ["key"], "fields": [
                      _f("domains", "Домены туннеля", "text", "", "Через запятую, например v.example.com", True),
                      _f("enc", "Шифрование данных", "select:0=нет|1=XOR|2=ChaCha20|3=AES-128-GCM|4=AES-192-GCM|5=AES-256-GCM", 1),
                      _f("dns_upstream", "Внешние DNS узла", "text", "1.1.1.1:53,8.8.8.8:53", "Куда узел отправляет обычные запросы"),
                      _f("resolvers", "Резолверы для клиента", "text", "", "Через запятую; пусто — адрес самого узла"),
                      _f("public_port", "Порт для клиентов (53)", "int", "", "DNS-делегирование всегда идёт на порт 53, а он на сервере обычно занят системным резолвером. Узел слушает свой порт (например 5300), а агент перенаправляет на него UDP этого порта. Укажите 53 для обхода белых списков. Пусто - порт узла."),
                      _f("balancing", "Стратегия выбора резолвера (0–8)", "int", 0),
                      _f("smart_pool", "Smart Pool YPtun", "bool", False, "Проверяет DNS реальными запросами туннеля и выбирает рабочие по качеству связи"),
                      _f("smart_pool_lb", "Smart Pool: выбор DNS", "select:auto=Адаптивно|lowest_latency=Минимальная задержка|weighted=Взвешенно|roundrobin=По очереди", "auto"),
                      _f("smart_pool_want", "Smart Pool: активных DNS (1–50)", "int", 3, "Остальные адреса служат кандидатами, а не обязательными маршрутами каждого пакета"),
                      _f("smart_pool_download_poll_window", "Smart Pool: окно загрузки (0–16)", "int", 0, "Предел адаптивного числа запросов загрузки. 0 — дополнительные опросы отключены; большее число может вызвать ограничения DNS"),
                      _f("smart_pool_country", "Smart Pool: страна автопоиска", "text", "", "Например RU. Используется, если в резолверах указан auto"),
                      _f("duplication", "Дублирование пакетов (0–10)", "int", 0), MEM]},
    "trusttunnel": {"deploy": True, "artifact": "trusttunnel-endpoint", "net": "tcp", "port": 443,
                    "about": "Агент ставит сервер TrustTunnel (TCP и UDP на одном порту), выдаёт каждому пользователю личный логин и пароль и собирает ссылку tt://. "
                             "Сертификат: свой (пути ниже) или самоподписанный, он создаётся на узле и кладётся в ссылку. "
                             "Для каскада укажите ID узла TrustTunnel на другом сервере: трафик пользователей уйдёт через него. "
                             "Узел с готовой ссылкой tt:// (поле ниже) остаётся ручным: панель его не трогает.",
                    "facts": ["hostname", "cert_pem"],
                    "fields": [_f("hostname", "Домен узла (TLS, SNI)", "text", "", "Имя в сертификате и в ссылке, например vpn.example.com. IP-адрес не подходит"),
                               _f("cert_path", "Файл сертификата (PEM)", "text", "", "Пусто — создаётся самоподписанный"),
                               _f("key_path", "Файл ключа (PEM)", "text", "", "Пусто — создаётся самоподписанный"),
                               _f("client_proto", "Протокол клиента", "select:http2=HTTP/2 (TCP)|http3=HTTP/3 (QUIC, UDP)", "http2",
                                  "http3 нужен, если TCP на этом порту занят или режется"),
                               _f("tcp_only", "Только TCP (без QUIC)", "bool", False, "Сервер слушает только TCP (HTTP/2): UDP-порт остаётся свободным, например под AmneziaWG на том же 443. Клиентский протокол при этом должен быть HTTP/2"),
                               _f("public_port", "Порт для клиентов", "int", "", "Если клиенты ходят не на порт узла: агент перенаправит на него UDP этого порта (так TrustTunnel встаёт на UDP 443, когда TCP 443 занят сайтом). Пусто — порт узла."),
                               _f("exit_node", "Каскад: ID узла выхода", "int", "", "Пусто — трафик выходит с этого сервера. Иначе ID другого узла TrustTunnel (на другом сервере)."),
                               _f("cascade_proto", "Каскад: протокол до выхода", "select:http2=HTTP/2 (TCP)|http3=HTTP/3 (QUIC, UDP)", "http2"),
                               _f("share_link", "Готовая ссылка tt:// (вручную)", "area", "", "Заполняется только у узла, поставленного вручную: панель его не настраивает"), MEM]},
    "amneziawg": {"deploy": True, "artifact": "amneziawg-server", "net": "udp", "port": 51820,
                  "about": "Агент ставит amneziawg-go, поднимает интерфейс с NAT и выдаёт каждому пользователю личный ключ и адрес (трафик считается по людям). Ключ сервера и параметры маскировки (Jc, S1, H1… ) создаются на узле сами; поля можно оставить пустыми, после установки они покажут созданные значения. Открытый ключ и адрес нужны только при ручной настройке.",
                  "facts": ["server_public_key", "wg_pool", "Jc", "Jmin", "Jmax", "S1", "S2", "H1", "H2", "H3", "H4"],
                  "fields": [_f("server_public_key", "Открытый ключ сервера", "text", "", "Только для ручной установки"),
                             _f("address", "Адрес клиента в туннеле", "text", "", "Только для ручной установки, пример 10.8.0.2/32"),
                             _f("dns", "DNS", "text", "1.1.1.1"), _f("mtu", "MTU", "int", 1280), MEM,
                             _f("exit_node", "Каскад: ID узла выхода", "int", "", "Пусто - трафик выходит с этого сервера. Иначе ID другого узла AmneziaWG (на другом сервере): клиенты подключаются сюда, а в интернет трафик выходит через тот узел."),
                             _f("exit_endpoint", "Каскад: свой адрес выхода (host:порт)", "text", "", "Пусто - адрес и порт узла выхода. Нужен, когда UDP до выхода не проходит: каскадный туннель идёт на локальный адрес обёртки UDP в TCP, например 127.0.0.1:51443"),
                             _f("exit_mtu", "Каскад: MTU туннеля до выхода", "int", "", "Пусто = 1280. Если каскад идёт внутри другого туннеля (WARP с MTU 1280), поставьте 1200: пакеты не будут дробиться"),
                             _f("mimic", "Маскировка рукопожатия (SNI)", "select:none=Нет|tls=TLS ClientHello|quic=QUIC Initial", "none",
                                "Перед рукопожатием клиент шлёт пакет-приманку с этим доменом (I1). Сервер ничего не меняет: пакет попадает в ссылки подписки и в туннель каскада."),
                             _f("sni", "Домен для маскировки (SNI)", "text", "", "Например, www.microsoft.com или ya.ru. Нужен для маскировки I1 и шаблона «Под домен (SNI)»."),
                             _f("awg_preset", "Автонастройка AWG", "select:custom=Вручную / авто на узле|minimal=Минимальная|light=Слабая|standard=Стандартная|strong=Усиленная|site=Под домен (SNI)", "custom",
                                "При сохранении автоматически заполняет Jc/Jmin/Jmax/S1/S2/H1…H4 с проверкой инвариантов. «Под домен (SNI)» выводит параметры из домена и включает маскировку I1."),
                             # маскировка: пусто = создаётся на узле при установке, после неё поля заполняются присланными значениями
                             *[_f(k, k, "int", "", "Пусто - создаётся автоматически") for k in ("Jc", "Jmin", "Jmax", "S1", "S2", "H1", "H2", "H3", "H4")]]},
    "openflux": {"deploy": True, "artifact": "openflux-server", "net": None, "port": 443,
                 "about": "Выходная нода OpenFlux: сама порт не слушает, а подключается к площадке-носителю. Адрес и порт узла в этом протоколе не используются. Без шифрования; для защиты цепочите прокси на стороне клиента.",
                 "fields": [_f("transport", "Транспорт", "select:yandex=Яндекс Документы|vyandex=Яндекс Документы (новый редактор)|mailru=Mail.ru Документы|cupsonline=cups.online|telemost=Телемост|oneme=MAX (звонок)|avito=Avito Code", "yandex"),
                            _f("doc_url", "Адрес документа площадки", "area", "", "Тот же адрес получает клиент в ссылке. Для MAX и Avito не нужен; для cups.online можно оставить пустым: нода сама создаст комнаты, а список появится в факте cups_rooms"),
                            _f("max_token", "MAX: токен аккаунта ноды", "secret", "", "Только для MAX. Токен веб-версии MAX аккаунта, под которым работает нода; хранится на узле"),
                            _f("max_uid", "MAX: ID аккаунта ноды", "text", "", "Только для MAX. Числовой ID того же аккаунта: клиент звонит именно на него"),
                            _f("max_client_token", "MAX: токен аккаунта клиентов", "secret", "", "Только для MAX. Токен ДРУГОГО аккаунта MAX: клиенты входят под ним. Попадает в ссылку, поэтому MAX выдаётся только при включённом шифровании подписки"),
                            _f("avito_cookies", "Avito: cookies аккаунта ноды", "secret", "", "Только для Avito. Строка Cookie аккаунта code.avito.ru (или содержимое cookies.txt); хранится на узле. Комнаты нода создаёт сама при каждом запуске, список появится в факте avito_rooms"),
                            _f("avito_client_cookies", "Avito: cookies аккаунта клиентов", "secret", "", "Только для Avito. Пусто — клиентам отдаются cookies ноды. Попадает в ссылку, поэтому Avito выдаётся только при включённом шифровании подписки"),
                            _f("rooms", "Число комнат (cups.online, Avito)", "int", "", "cups.online: сколько комнат создаёт нода, пусто = 10; каждая даёт около 1-1,5 Мбит/с, больше комнат = быстрее, но заметнее для площадки. Avito: число пар комнат, пусто = 8 (как в ядре). Применяется при установке и смене настроек"),
                            MEM]},
    "vkturn": {"deploy": True, "artifact": "freeturn-server", "net": "udp", "port": 56001,
               "about": "Режим tcp (агрегация) протокола free-turn-proxy. Агент ставит freeturn-server и направляет потоки на локальный выход (Xray или sing-box); сам выход нужно настроить отдельно, его ссылка указывается ниже. Ключ обфускации создаётся на узле.",
               "facts": ["obf_key"], "fields": [
                   _f("exit_link", "Ссылка на выход (vless и т. п.)", "area", "", "Пользователь этого выхода должен существовать на сервере выхода", True),
                   _f("backend", "Адрес выхода на узле", "text", "127.0.0.1:443", "host:порт, куда freeturn-server отдаёт потоки"),
                   _f("obf_profile", "Профиль обфускации", "text", "rtpopus"), _f("provider", "Провайдер", "text", "vk"),
                   _f("vk_link", "Ссылки на звонки VK", "area", "", "По одной в строке, например https://vk.com/call/join/… Клиент подставит их сам. Несколько звонков дают больше потоков."), MEM]},
    "freeturn": {"deploy": True, "artifact": "freeturn-server", "net": "udp", "port": 56000,
                 "about": "Режим udp (WireGuard) протокола free-turn-proxy. Агент ставит wireguard-tools, поднимает интерфейс с NAT и службу freeturn-server. Ключи создаются на узле и отдаются панели.",
                 "facts": ["obf_key", "wg_conf"], "fields": [
                     _f("vk_link", "Ссылки на звонки VK", "area", "", "По одной в строке, например https://vk.com/call/join/… Клиент подставит их сам. Несколько звонков дают больше потоков."), _f("obf_profile", "Профиль обфускации", "text", "rtpopus"), _f("provider", "Провайдер", "text", "vk"),
                     _f("local_port", "Локальный порт клиента", "int", 9000), _f("dns", "DNS в туннеле", "text", "1.1.1.1"),
                     _f("mtu", "MTU клиента", "int", 1200), MEM]},
    "qwdtt": {"deploy": True, "artifact": "wdtt-server", "net": "udp", "port": 56000,
              "about": "Агент ставит wdtt-server (он сам настраивает WireGuard, NAT и BBR, поэтому работает от root). Порт оставьте 56000: клиентская ссылка содержит только адрес узла. Пароль можно не задавать: он создаётся на узле.",
              "facts": ["password"], "fields": [
                  _f("hashes", "Хэши звонков VK", "text", "", "Через запятую. Необязательно: без них приложение при первом подключении попросит вставить свою ссылку на звонок"), _f("password", "Пароль сервера", "secret", "", "Пусто - создаётся на узле"),
                  _f("workers", "Потоков на хэш", "int", 9), _f("local_port", "Локальный порт", "int", 9000), _f("dns", "DNS клиентов", "text", "8.8.8.8"), MEM]},
    "csqtt": {"deploy": False, "about": "Лицензия CSQTT запрещает коммерческое использование: для платных пользователей нужно разрешение автора.",
              "fields": [_f("password", "Пароль сервера", "secret", "", "", True), _f("hashes", "Хэши звонков VK", "text", "", "Через запятую или +")]},
    "olcrtc": {"deploy": True, "artifact": "olcrtc", "net": None, "port": 443,
               "about": "Серверная сторона olcRTC (режим srv): порт не слушает, а подключается к комнате провайдера звонков. Адрес и порт узла в этом протоколе не используются. Ключ создаётся на узле, если не задан.",
               "facts": ["key"], "fields": [
                   _f("provider", "Провайдер", "select:jitsi=Jitsi|telemost=Яндекс Телемост|salutejazz=SaluteJazz|mtslink=MTS Link|vkcalls=VK Calls|wbstream=WB Stream", "jitsi", "", True),
                   _f("transport", "Транспорт", "select:datachannel=datachannel|vp8channel=vp8channel|seichannel=seichannel|videochannel=videochannel", "datachannel", "", True),
                   _f("room", "Комната", "text", "", "Адрес комнаты (Jitsi: https://хост/комната) или её ID. SaluteJazz: ссылка на встречу целиком (с ?psw=…) или «код:пароль». MTS Link работает только с транспортом vp8channel", True),
                   _f("key", "Ключ (64 hex)", "secret", "", "Пусто - создаётся на узле"),
                   _f("extra_rooms", "Мультикомната: дополнительные комнаты", "rooms", "", "До 4 дополнительных комнат, провайдеры могут быть разными. Узел запускает по процессу olcRTC на комнату, клиент раздаёт соединения по комнатам по кругу, и скорость складывается. Ключ в строке можно не указывать: возьмётся ключ узла. Памяти нужно больше: лимит растёт по числу комнат"),
                   _f("auth_token", "Токен аккаунта провайдера", "secret", "", "Необязательно"), _f("dns", "DNS узла", "text", "8.8.8.8:53"), MEM]},
    "vless": {"deploy": True, "artifact": "xray-server", "net": "tcp", "port": 443,
              "about": "VLESS-сервер на Xray-core: TCP, xHTTP (splithttp), WebSocket, gRPC, HTTPUpgrade с REALITY или TLS. Ключи REALITY и клиенты создаются агентом автоматически.",
              "facts": ["pbk", "sid", "sni"],
              "fields": [
                  _f("public_port", "Порт для клиентов", "int", "", "Пусто — порт узла"),
                  _f("uuid", "Общий UUID (необязательно)", "secret", "", "Пусто — выдаётся персональный UUID пользователя панели"),
                  _f("type", "Транспорт", "select:tcp=TCP|xhttp=xHTTP|ws=WebSocket|grpc=gRPC|httpupgrade=HTTPUpgrade", "tcp"),
                  _f("security", "Шифрование", "select:reality=REALITY|tls=TLS|none=Без TLS", "reality"),
                  _f("flow", "Flow", "select:=нет|xtls-rprx-vision=xtls-rprx-vision", ""),
                  _f("sni", "SNI / ServerName", "text", "", "Например www.microsoft.com"),
                  _f("fp", "uTLS Fingerprint", "select:chrome=chrome|firefox=firefox|safari=safari|ios=ios|android=android|edge=edge|random=random|=", "chrome"),
                  _f("pbk", "REALITY Public Key (pbk)", "text", "", "Обязательно для REALITY"),
                  _f("sid", "REALITY Short ID (sid)", "text", ""),
                  _f("spx", "REALITY SpiderX (spx)", "text", "/"),
                  _f("encryption", "Encryption", "text", "none", "По умолчанию none; можно указать VLESS encryption-строку"),
                  _f("alpn", "ALPN", "text", "", "Например h2,http/1.1"),
                  _f("path", "Path (WS / xHTTP / HTTPUpgrade)", "text", ""),
                  _f("host", "Host (WS / xHTTP / HTTPUpgrade)", "text", ""),
                  _f("xhttp_mode", "Режим xHTTP", "select:auto=auto|packet-up=packet-up|stream-up=stream-up|stream-one=stream-one", "auto"),
                  _f("service_name", "gRPC ServiceName", "text", ""),
                  _f("extra", "xHTTP extra (JSON)", "area", "", "Необязательный JSON параметров xHTTP/domain-fronting"),
                  _f("insecure", "Пропускать проверку TLS-сертификата", "bool", False)]},
    "hysteria2": {"deploy": False, "net": "udp", "port": 443,
                  "about": "Внешний узел Hysteria 2 (QUIC/UDP). Поддерживаются obfs salamander/gecko, port hopping и лимиты скорости. Серверная часть ставится отдельно.",
                  "fields": [
                      _f("public_port", "Порт для клиентов", "int", "", "Пусто — порт узла"),
                      _f("password", "Общий пароль (необязательно)", "secret", "", "Пусто — выдаётся персональный пароль пользователя"),
                      _f("sni", "SNI", "text", ""),
                      _f("alpn", "ALPN", "text", "h3"),
                      _f("obfs", "Обфускация", "select:none=Нет|salamander=salamander|gecko=gecko", "none"),
                      _f("obfs_password", "Пароль обфускации", "secret", ""),
                      _f("min_packet_size", "Gecko minPacketSize", "int", 0),
                      _f("max_packet_size", "Gecko maxPacketSize", "int", 0),
                      _f("mport", "Port hopping (mport)", "text", "", "Например 20000-30000"),
                      _f("up_mbps", "Лимит Upload, Мбит/с", "int", 0),
                      _f("down_mbps", "Лимит Download, Мбит/с", "int", 0),
                      _f("pin_sha256", "pinSHA256 сертификата", "text", ""),
                      _f("insecure", "Пропускать проверку TLS-сертификата", "bool", False)]},
    "trojan": {"deploy": False, "net": "tcp", "port": 443,
               "about": "Внешний узел Trojan (TCP / WS / gRPC, TLS или REALITY). Серверная часть ставится отдельно.",
               "fields": [
                   _f("public_port", "Порт для клиентов", "int", "", "Пусто — порт узла"),
                   _f("password", "Общий пароль (необязательно)", "secret", "", "Пусто — выдаётся персональный пароль пользователя"),
                   _f("type", "Транспорт", "select:tcp=TCP|ws=WebSocket|grpc=gRPC|httpupgrade=HTTPUpgrade", "tcp"),
                   _f("security", "Шифрование", "select:tls=TLS|reality=REALITY|none=Без TLS", "tls"),
                   _f("sni", "SNI", "text", ""),
                   _f("fp", "uTLS Fingerprint", "select:chrome=chrome|firefox=firefox|safari=safari|ios=ios|android=android|random=random|=", "chrome"),
                   _f("pbk", "REALITY Public Key (pbk)", "text", ""),
                   _f("sid", "REALITY Short ID (sid)", "text", ""),
                   _f("spx", "REALITY SpiderX (spx)", "text", "/"),
                   _f("alpn", "ALPN", "text", ""),
                   _f("path", "Path (WS / HTTPUpgrade)", "text", ""),
                   _f("host", "Host (WS / HTTPUpgrade)", "text", ""),
                   _f("service_name", "gRPC ServiceName", "text", ""),
                   _f("insecure", "Пропускать проверку TLS-сертификата", "bool", False)]},
    "vmess": {"deploy": False, "net": "tcp", "port": 443,
              "about": "Внешний узел VMess (TCP / WS / gRPC / HTTPUpgrade). Серверная часть ставится отдельно.",
              "fields": [
                  _f("public_port", "Порт для клиентов", "int", "", "Пусто — порт узла"),
                  _f("uuid", "Общий UUID (необязательно)", "secret", "", "Пусто — выдаётся персональный UUID пользователя панели"),
                  _f("type", "Транспорт", "select:tcp=TCP|ws=WebSocket|grpc=gRPC|httpupgrade=HTTPUpgrade", "ws"),
                  _f("security", "Шифрование", "select:tls=TLS|none=Без TLS", "tls"),
                  _f("scy", "Шифр VMess", "select:auto=auto|aes-128-gcm=aes-128-gcm|chacha20-poly1305=chacha20-poly1305|none=none", "auto"),
                  _f("aid", "AlterID", "int", 0),
                  _f("sni", "SNI", "text", ""),
                  _f("host", "Host", "text", ""),
                  _f("path", "Path / gRPC ServiceName", "text", ""),
                  _f("alpn", "ALPN", "text", ""),
                  _f("fp", "uTLS Fingerprint", "select:chrome=chrome|firefox=firefox|safari=safari|random=random|=", "chrome"),
                  _f("insecure", "Пропускать проверку TLS-сертификата", "bool", False)]},
    "shadowsocks": {"deploy": False, "net": "tcp", "port": 8388,
                    "about": "Внешний узел Shadowsocks (SIP002). Серверная часть ставится отдельно.",
                    "fields": [
                        _f("public_port", "Порт для клиентов", "int", "", "Пусто — порт узла"),
                        _f("method", "Метод шифрования", "select:aes-256-gcm=aes-256-gcm|chacha20-ietf-poly1305=chacha20-ietf-poly1305|2022-blake3-aes-128-gcm=2022-blake3-aes-128-gcm|2022-blake3-aes-256-gcm=2022-blake3-aes-256-gcm|aes-128-gcm=aes-128-gcm", "aes-256-gcm"),
                        _f("password", "Общий пароль (необязательно)", "secret", "", "Пусто — выдаётся персональный пароль пользователя"),
                        _f("plugin", "Plugin (SIP002)", "text", "")]},
    "tuic": {"deploy": False, "net": "udp", "port": 443,
             "about": "Внешний узел TUIC v5 (QUIC/UDP, sing-box). Серверная часть ставится отдельно.",
             "fields": [
                 _f("public_port", "Порт для клиентов", "int", "", "Пусто — порт узла"),
                 _f("uuid", "Общий UUID (необязательно)", "secret", "", "Пусто — выдаётся персональный UUID пользователя панели"),
                 _f("password", "Общий пароль (необязательно)", "secret", "", "Пусто — выдаётся персональный пароль пользователя"),
                 _f("congestion_control", "Congestion Control", "select:bbr=bbr|cubic=cubic|new_reno=new_reno", "bbr"),
                 _f("udp_relay_mode", "UDP Relay Mode", "select:native=native|quic=quic", "native"),
                 _f("sni", "SNI", "text", ""),
                 _f("alpn", "ALPN", "text", "h3"),
                 _f("insecure", "Пропускать проверку TLS-сертификата", "bool", False)]},
    "custom": {"deploy": False, "net": None, "port": 443,
               "about": "Произвольная внешняя ссылка любого стороннего протокола (vless://, hysteria2://, tuic://, anytls://, socks5:// и т. д.). Если в ссылке нет #названия, панель подставит имя узла.",
               "fields": [
                   _f("share_link", "Ссылка подключения", "area", "", "Полный URI с протоколом, например tuic://… или anytls://…", True)]},
}


def is_deployed(protocol: str, params) -> bool:
    """Серверную часть ставит и ведёт панель. Узел TrustTunnel с готовой ссылкой tt:// (поставлен вручную) остаётся ручным."""
    if isinstance(params, str):
        params = json.loads(params or "{}")
    if protocol == "trusttunnel" and (params or {}).get("share_link"):
        return False
    return bool(FORMS.get(protocol, {}).get("deploy"))


def form_defaults(protocol: str) -> dict:
    return {f["key"]: f["default"] for f in FORMS[protocol]["fields"] if f["default"] != ""}


_JAZZ_KEY = b"sberdevices-prefix"


def jazz_room(ref: str) -> str:
    """Комната SaluteJazz в виде «код:пароль», как её ждёт ядро olcRTC. Принимает и эту форму, и ссылку
    https://salutejazz.ru/calls/КОД?psw=...: psw - пароль, закодированный сайтом (длина цифрой, затем пароль,
    повторённый и сложенный по XOR с ключом sberdevices-prefix; base64url)."""
    ref = str(ref or "").strip()
    if "://" not in ref:
        if ":" in ref and "/" not in ref:
            return ref
        raise ValueError("SaluteJazz: укажите ссылку на встречу (с ?psw=…) или «код:пароль»")
    from urllib.parse import parse_qs, urlparse
    u = urlparse(ref)
    parts = [x for x in u.path.split("/") if x and x != "calls"]
    psw = (parse_qs(u.query).get("psw") or [""])[0]
    if not parts or not psw:
        raise ValueError("SaluteJazz: в ссылке нет кода встречи или пароля (?psw=…)")
    try:
        raw = base64.urlsafe_b64decode(psw + "=" * (-len(psw) % 4))
        n = int(chr(raw[0]))
        pw = bytes(b ^ _JAZZ_KEY[i % len(_JAZZ_KEY)] for i, b in enumerate(raw[1:])).decode("ascii")[:n]
    except (ValueError, IndexError, UnicodeDecodeError):
        raise ValueError("SaluteJazz: не удалось разобрать пароль из ссылки, укажите «код:пароль»")
    if len(pw) != n or not pw.isalnum():
        raise ValueError("SaluteJazz: не удалось разобрать пароль из ссылки, укажите «код:пароль»")
    return f"{parts[-1].split('@')[0]}:{pw}"



OLCRTC_PROVIDERS = ("jitsi", "telemost", "wbstream", "salutejazz", "mtslink", "vkcalls")
OLCRTC_TRANSPORTS = ("datachannel", "vp8channel", "seichannel", "videochannel")
OLCRTC_MAX_EXTRA_ROOMS = 4  # столько же принимает клиент: основная + 4 = 5 комнат


def olcrtc_extra_rooms(text, default_key: str = "") -> list:
    """Дополнительные комнаты olcRTC из строк «провайдер|транспорт|комната[|ключ]». Без ключа берётся ключ узла.
    ValueError с понятным текстом, если строка не разобралась. Пустая строка и строки с # пропускаются."""
    rooms = []
    for line in str(text or "").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = [x.strip() for x in line.split("|")]
        if len(parts) not in (3, 4):
            raise ValueError(f"доп. комната «{line}»: нужен формат провайдер|транспорт|комната|ключ")
        provider, transport, room = parts[:3]
        key = (parts[3] if len(parts) == 4 else "").lower() or str(default_key or "").lower()
        if provider not in OLCRTC_PROVIDERS:
            raise ValueError(f"доп. комната «{line}»: провайдер {', '.join(OLCRTC_PROVIDERS)}")
        if transport not in OLCRTC_TRANSPORTS:
            raise ValueError(f"доп. комната «{line}»: транспорт {', '.join(OLCRTC_TRANSPORTS)}")
        if provider == "salutejazz":
            room = jazz_room(room)
        if not room or re.search("[!$%" + chr(13) + chr(10) + "]", room):  # эти знаки разделяют части ссылки olcrtc://
            raise ValueError(f"доп. комната «{line}»: в комнате не должно быть знаков ! $ %")
        if key and not re.fullmatch(r"[0-9a-f]{64}", key):
            raise ValueError(f"доп. комната «{line}»: ключ должен быть 64 hex-символа")
        rooms.append({"provider": provider, "transport": transport, "room": room, "key": key})
    if len(rooms) > OLCRTC_MAX_EXTRA_ROOMS:
        raise ValueError(f"дополнительных комнат не больше {OLCRTC_MAX_EXTRA_ROOMS}")
    return rooms


def validate_form(protocol: str, raw: dict) -> dict:
    """Приводит значения формы к типам схемы. ValueError с понятным текстом при ошибке."""
    out = {}
    for f in FORMS[protocol]["fields"]:
        v = raw.get(f["key"], "")
        v = v.strip() if isinstance(v, str) else v
        kind = f["kind"]
        if kind == "bool":
            out[f["key"]] = str(v).lower() in ("1", "true", "on", "yes")
            continue
        if v in ("", None):
            if f["required"]:
                raise ValueError(f"поле «{f['label']}» обязательно")
            continue
        if kind == "int":
            try:
                out[f["key"]] = int(v)
            except ValueError:
                raise ValueError(f"поле «{f['label']}» должно быть числом")
        elif kind == "json":
            try:
                out[f["key"]] = json.loads(v)
            except ValueError:
                raise ValueError(f"поле «{f['label']}» — некорректный JSON")
        elif kind.startswith("select:"):
            allowed = [x.split("=")[0] for x in kind[7:].split("|")]
            if str(v) not in allowed:
                raise ValueError(f"поле «{f['label']}»: недопустимое значение")
            out[f["key"]] = int(v) if str(v).isdigit() else v
        else:
            out[f["key"]] = v
    if protocol == "olcrtc" and out.get("provider") == "salutejazz":
        out["room"] = jazz_room(out.get("room", ""))
    if protocol == "olcrtc" and out.get("extra_rooms"):
        # ключ строки совпал с ключом узла (или не задан) - не пишем его, чтобы смена ключа узла не оставляла старый
        main_key = str(out.get("key", "")).lower()
        rooms = olcrtc_extra_rooms(out["extra_rooms"], main_key)
        out["extra_rooms"] = chr(10).join(
            "|".join([r["provider"], r["transport"], r["room"]] + ([r["key"]] if r["key"] and r["key"] != main_key else []))
            for r in rooms)
    if protocol == "amneziawg":
        preset = str(out.get("awg_preset") or "custom").strip().lower()
        if preset in mimic.AWG_PRESETS:
            if preset == "site":
                out["sni"] = mimic.check_sni(out.get("sni", ""))
                if out.get("mimic") not in mimic.KINDS:
                    out["mimic"] = "quic"
            out.update(mimic.generate_awg_params(preset, out.get("sni", "")))
            out["awg_preset"] = "custom"
        if out.get("mimic") in mimic.KINDS:
            out["sni"] = mimic.check_sni(out.get("sni", ""))
    if protocol == "naive" and not 1 <= int(out.get("socks_port") or 0) <= 65535:
        raise ValueError("NaiveProxy: порт локального SOCKS5 должен быть от 1 до 65535")
    if protocol == "turnable":
        out["call_id"] = turnable_call_id(out.get("call_id"))
    if protocol == "openflux":
        if out.get("transport") == "oneme":
            for k, label in (("max_token", "токен аккаунта ноды"), ("max_uid", "ID аккаунта ноды"), ("max_client_token", "токен аккаунта клиентов")):
                if not out.get(k):
                    raise ValueError(f"для MAX нужно поле «{label}»")
            if not str(out["max_uid"]).isdigit():
                raise ValueError("ID аккаунта MAX состоит только из цифр")
        elif out.get("transport") == "avito":
            if not out.get("avito_cookies"):
                raise ValueError("для Avito нужно поле «cookies аккаунта ноды»")
        elif out.get("transport") != "cupsonline" and not out.get("doc_url"):  # cups.online без ссылки: комнаты создаст нода
            raise ValueError("поле «Адрес документа площадки» обязательно")
    if protocol == "openflux" and out.get("rooms") is not None and not 1 <= out["rooms"] <= 32:
        raise ValueError("число комнат от 1 до 32")
    if protocol == "snolc" and out.get("mem_mb", 256) < 64:
        raise ValueError("лимит памяти не меньше 64 МБ")
    if protocol in ("vless", "trojan") and out.get("security") == "reality" and not out.get("pbk"):
        raise ValueError("для REALITY обязательно поле «REALITY Public Key (pbk)»")
    if protocol == "vless" and out.get("extra"):
        try:
            json.loads(out["extra"])
        except ValueError:
            raise ValueError("поле «xHTTP extra (JSON)» — некорректный JSON")
    if protocol == "hysteria2":
        lo = int(out.get("min_packet_size") or 0)
        hi = int(out.get("max_packet_size") or 0)
        if lo > 0 and hi > 0 and lo > hi:
            raise ValueError("Hysteria 2: minPacketSize не может быть больше maxPacketSize")
    if protocol == "amneziawg":
        mtu = out.get("mtu")
        if mtu is not None and not 576 <= int(mtu) <= 1500:
            raise ValueError("AmneziaWG: MTU должен быть от 576 до 1500")
        jmin = out.get("Jmin")
        jmax = out.get("Jmax")
        if jmin is not None and jmax is not None and int(jmin) > int(jmax):
            raise ValueError("AmneziaWG: Jmin не может быть больше Jmax")
        hs = [out.get(k) for k in ("H1", "H2", "H3", "H4")]
        if all(x is not None for x in hs) and len(set(hs)) < 4:
            raise ValueError("AmneziaWG: значения H1, H2, H3, H4 должны быть разными")
    if protocol == "custom" and "://" not in str(out.get("share_link") or ""):
        raise ValueError("ссылка должна содержать схему (например vless://, hysteria2://, tuic://, anytls://)")
    return out


# ---------------------------------------------------------------- импорт из share-ссылки и предпросмотр
def _b64_decode_any(s: str) -> bytes:
    s = s.strip()
    pad = "=" * (-len(s) % 4)
    try:
        return base64.urlsafe_b64decode(s + pad)
    except Exception:
        return base64.b64decode(s + pad)


def parse_share_link(raw_link: str, fallback_name: str = "") -> dict:
    """Разбирает ссылку клиента в структуру для создания узла панели:
    {name, protocol, host, port, params}. Поддерживает vless, hysteria2/hy2, trojan,
    vmess, ss, tuic, amneziawg, snolc, tt, openflux и fallback -> custom."""
    from urllib.parse import parse_qs, unquote

    link = str(raw_link or "").strip()
    if not link or "://" not in link:
        raise ValueError("укажите корректную ссылку подключения (с протоколом://)")
    u = urlsplit(link)
    scheme = u.scheme.lower()
    frag = unquote(u.fragment).strip() if u.fragment else ""
    q = {k: v[-1] for k, v in parse_qs(u.query, keep_blank_values=True).items()}

    def _name(default: str) -> str:
        return (frag or fallback_name or default).strip()[:60]

    def _host_port(default_port: int) -> tuple[str, int]:
        h = (u.hostname or "").strip()
        if not h:
            raise ValueError(f"в ссылке {scheme}:// отсутствует адрес сервера")
        return h, int(u.port or default_port)

    if scheme == "vless":
        host, port = _host_port(443)
        params = {
            "uuid": unquote(u.username or ""),
            "type": (q.get("type") or "tcp").lower(),
            "security": (q.get("security") or "none").lower(),
            "encryption": q.get("encryption") or "none",
            "flow": q.get("flow") or "",
            "sni": q.get("sni") or "",
            "fp": q.get("fp") or "chrome",
            "alpn": q.get("alpn") or "",
            "pbk": q.get("pbk") or "",
            "sid": q.get("sid") or "",
            "spx": q.get("spx") or "",
            "path": q.get("path") or "",
            "host": q.get("host") or "",
            "xhttp_mode": q.get("mode") or "auto",
            "service_name": q.get("serviceName") or "",
            "extra": q.get("extra") or "",
            "insecure": q.get("allowInsecure") in ("1", "true", "yes"),
        }
        return {"name": _name(f"VLESS {host}"), "protocol": "vless", "host": host, "port": port, "params": params}

    if scheme in ("hysteria2", "hy2"):
        host, port = _host_port(443)
        params = {
            "password": unquote(u.username or ""),
            "sni": q.get("sni") or "",
            "alpn": q.get("alpn") or "h3",
            "obfs": (q.get("obfs") or "none").lower(),
            "obfs_password": q.get("obfs-password") or "",
            "min_packet_size": int(q["minPacketSize"]) if q.get("minPacketSize", "").isdigit() else 0,
            "max_packet_size": int(q["maxPacketSize"]) if q.get("maxPacketSize", "").isdigit() else 0,
            "mport": q.get("mport") or "",
            "up_mbps": int(q["up"]) if q.get("up", "").isdigit() else 0,
            "down_mbps": int(q["down"]) if q.get("down", "").isdigit() else 0,
            "pin_sha256": q.get("pinSHA256") or "",
            "insecure": q.get("insecure") in ("1", "true", "yes"),
        }
        return {"name": _name(f"Hysteria2 {host}"), "protocol": "hysteria2", "host": host, "port": port, "params": params}

    if scheme == "trojan":
        host, port = _host_port(443)
        params = {
            "password": unquote(u.username or ""),
            "type": (q.get("type") or "tcp").lower(),
            "security": (q.get("security") or "tls").lower(),
            "sni": q.get("sni") or "",
            "fp": q.get("fp") or "chrome",
            "pbk": q.get("pbk") or "",
            "sid": q.get("sid") or "",
            "spx": q.get("spx") or "",
            "alpn": q.get("alpn") or "",
            "path": q.get("path") or "",
            "host": q.get("host") or "",
            "service_name": q.get("serviceName") or "",
            "insecure": q.get("allowInsecure") in ("1", "true", "yes"),
        }
        return {"name": _name(f"Trojan {host}"), "protocol": "trojan", "host": host, "port": port, "params": params}

    if scheme == "vmess":
        body = link[len("vmess://"):].split("#", 1)[0].strip()
        try:
            doc = json.loads(_b64_decode_any(body).decode("utf-8"))
        except Exception as e:
            raise ValueError(f"некорректный base64/JSON в vmess://: {e}") from e
        host = str(doc.get("add") or "").strip()
        if not host:
            raise ValueError("в ссылке vmess:// отсутствует add (адрес сервера)")
        port = int(doc.get("port") or 443)
        name = (str(doc.get("ps") or "").strip() or fallback_name or f"VMess {host}")[:60]
        params = {
            "uuid": str(doc.get("id") or "").strip(),
            "type": str(doc.get("net") or "tcp").strip().lower(),
            "security": "tls" if str(doc.get("tls") or "").strip().lower() == "tls" else "none",
            "scy": str(doc.get("scy") or "auto").strip(),
            "aid": int(doc.get("aid") or 0) if str(doc.get("aid") or "0").isdigit() else 0,
            "sni": str(doc.get("sni") or "").strip(),
            "host": str(doc.get("host") or "").strip(),
            "path": str(doc.get("path") or "").strip(),
            "alpn": str(doc.get("alpn") or "").strip(),
            "fp": str(doc.get("fp") or "chrome").strip(),
            "insecure": str(doc.get("allowInsecure") or "").lower() in ("1", "true", "yes"),
        }
        return {"name": name, "protocol": "vmess", "host": host, "port": port, "params": params}

    if scheme == "ss":
        host, port = _host_port(8388)
        user_part = unquote(u.username or "")
        pw_part = unquote(u.password or "")
        if pw_part:
            method, password = user_part, pw_part
        else:
            decoded = _b64_decode_any(user_part).decode("utf-8")
            if ":" not in decoded:
                raise ValueError("в ссылке ss:// отсутствует method:password")
            method, password = decoded.split(":", 1)
        params = {"method": method.strip(), "password": password, "plugin": q.get("plugin") or ""}
        return {"name": _name(f"SS {host}"), "protocol": "shadowsocks", "host": host, "port": port, "params": params}

    if scheme == "tuic":
        host, port = _host_port(443)
        params = {
            "uuid": unquote(u.username or ""),
            "password": unquote(u.password or ""),
            "congestion_control": (q.get("congestion_control") or "bbr").lower(),
            "udp_relay_mode": (q.get("udp_relay_mode") or "native").lower(),
            "alpn": q.get("alpn") or "h3",
            "sni": q.get("sni") or "",
            "insecure": q.get("allow_insecure") in ("1", "true", "yes"),
        }
        return {"name": _name(f"TUIC {host}"), "protocol": "tuic", "host": host, "port": port, "params": params}

    if scheme == "snolc":
        host, port = _host_port(8444)
        return {"name": _name(f"SNOLC {host}"), "protocol": "snolc", "host": host, "port": port, "params": {"public_key": q.get("key") or ""}}

    if scheme == "tt":
        return {"name": _name("TrustTunnel"), "protocol": "trusttunnel", "host": "manual", "port": 443, "params": {"share_link": link.split("#", 1)[0]}}

    # Любая другая схема (amneziawg://, openflux://, anytls:// и т. д.) -> custom
    host = (u.hostname or "external").strip()
    port = int(u.port or 443) if u.port else 443
    return {"name": _name(f"{scheme.upper()} {host}"), "protocol": "custom", "host": host, "port": port, "params": {"share_link": link}}


def preview_link(node: dict, secret: bytes) -> tuple[str | None, str | None]:
    """Строит тестовую ссылку для узла в панели. Возвращает (link, error)."""
    try:
        ctx = Ctx(
            user_uuid="00000000-0000-4000-8000-000000000001",
            epoch=1,
            secret=secret or b"preview-secret",
            label="Preview",
            seq=0,
        )
        return build(node, ctx), None
    except Exception as exc:
        return None, str(exc)
