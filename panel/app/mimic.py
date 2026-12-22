"""Маскировка рукопожатия AmneziaWG под TLS/QUIC с заданным доменом (SNI): сигнатурный пакет I1 перед рукопожатием.

AmneziaWG шлёт I1 перед первым пакетом рукопожатия, а получатель его отбрасывает как мусор, поэтому серверу I1 не нужен:
он идёт только в клиентский конфиг (ссылка подписки, клиент каскада). Формат - цепочка тегов amneziawg-go: <b 0xHEX> (байты), <r N> (N случайных).
QUIC Initial собирается по RFC 9001 с настоящим шифрованием из DCID, чтобы DPI мог прочитать SNI так же, как у браузера.
"""
from __future__ import annotations

import hashlib
import hmac
import re
import secrets
import struct

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

KINDS = ("tls", "quic")
_DOMAIN = re.compile(r"^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
_QUIC_V1_SALT = bytes.fromhex("38762cf7f55934b34d179ae6a4c80cadccbb7f0a")
ZERO = bytes([0])


def check_sni(sni: str) -> str:
    sni = str(sni or "").strip().lower()
    if not _DOMAIN.match(sni):
        raise ValueError("SNI: нужен домен вида example.com (латиница, без http:// и порта)")
    return sni


def _tls_hello(sni: str, random: bytes, sid: bytes, key_share: bytes) -> bytes:
    """Тело рукопожатия ClientHello (без записи TLS) в том виде, как его шлют браузеры: TLS 1.3, ALPN h2/http1.1, X25519."""
    name = sni.encode()
    exts = b"".join([
        ZERO * 2 + struct.pack(">HHBH", len(name) + 5, len(name) + 3, 0, len(name)) + name,  # server_name
        bytes.fromhex("000b00020100"),                                                       # ec_point_formats
        bytes.fromhex("000a00080006001d00170018"),                                           # supported_groups
        bytes.fromhex("00230000"),                                                           # session_ticket
        bytes.fromhex("0010000e000c02683208687474702f312e31"),                               # ALPN h2, http/1.1
        bytes.fromhex("000d0012001004030804040105030805050106010201"),                       # signature_algorithms
        bytes.fromhex("002b0005040304" "0303"),                                              # supported_versions
        bytes.fromhex("002d00020101"),                                                       # psk_key_exchange_modes
        bytes.fromhex("003300260024001d0020") + key_share,                                   # key_share x25519
    ])
    suites = bytes.fromhex("130113021303c02bc02fc02cc030cca9cca8c013c014009c009d002f0035")
    body = (bytes([3, 3]) + random + bytes([len(sid)]) + sid + struct.pack(">H", len(suites)) + suites + bytes([1, 0])
            + struct.pack(">H", len(exts)) + exts)
    return bytes([1]) + len(body).to_bytes(3, "big") + body


def _seed(sni: str, kind: str):
    """Детерминированные «случайные» байты: один домен всегда даёт один и тот же пакет."""
    state = {"i": 0}

    def rnd(n: int) -> bytes:
        out = b""
        while len(out) < n:
            out += hashlib.sha256(f"{kind}:{sni}:{state['i']}".encode()).digest()
            state["i"] += 1
        return out[:n]
    return rnd


def _expand_label(secret: bytes, label: str, length: int) -> bytes:
    info = struct.pack(">HB", length, 6 + len(label)) + b"tls13 " + label.encode() + ZERO
    return hmac.new(secret, info + bytes([1]), hashlib.sha256).digest()[:length]  # длина <= 32: один блок HKDF-Expand


def quic_keys(dcid: bytes) -> tuple[bytes, bytes, bytes]:
    """(key, iv, hp) клиентского Initial по RFC 9001 §5.2."""
    initial = hmac.new(_QUIC_V1_SALT, dcid, hashlib.sha256).digest()
    client = _expand_label(initial, "client in", 32)
    return _expand_label(client, "quic key", 16), _expand_label(client, "quic iv", 12), _expand_label(client, "quic hp", 16)


def _varint2(n: int) -> bytes:
    return struct.pack(">H", 0x4000 | n)


def quic_initial(sni: str, size: int = 1200) -> bytes:
    """Клиентский QUIC Initial (v1) с ClientHello и SNI, дополненный до size байт, как у браузеров."""
    rnd = _seed(sni, "quic")
    dcid, pn = rnd(8), ZERO * 4
    key, iv, hp = quic_keys(dcid)
    hello = _tls_hello(sni, rnd(32), rnd(32), rnd(32))
    crypto = bytes([6, 0]) + _varint2(len(hello)) + hello
    head_len = 1 + 4 + 1 + len(dcid) + 1 + 1 + 2 + 4  # первый байт, версия, DCID, SCID(0), токен(0), длина, номер пакета
    payload = crypto + ZERO * (size - head_len - 16 - len(crypto))
    header = (bytes([0xC3]) + bytes([0, 0, 0, 1]) + bytes([len(dcid)]) + dcid + ZERO * 2
              + _varint2(4 + len(payload) + 16) + pn)
    nonce = bytes(a ^ b for a, b in zip(iv, ZERO * 8 + pn))
    sealed = AESGCM(key).encrypt(nonce, payload, header)
    mask = Cipher(algorithms.AES(hp), modes.ECB()).encryptor().update(sealed[:16])
    first = bytes([header[0] ^ (mask[0] & 0x0F)])
    return first + header[1:-4] + bytes(a ^ b for a, b in zip(pn, mask[1:5])) + sealed


def cps(kind: str, sni: str) -> str:
    """Значение I1 для конфига AmneziaWG: kind - «tls» или «quic», sni - домен."""
    if kind not in KINDS:
        raise ValueError("тип маскировки: tls или quic")
    sni = check_sni(sni)
    if kind == "quic":
        return f"<b 0x{quic_initial(sni).hex()}>"
    rnd = _seed(sni, "tls")
    fields = (rnd(32), rnd(32), rnd(32))  # random, session id, key share
    hello = _tls_hello(sni, *fields)
    rec = bytes([0x16, 3, 1]) + struct.pack(">H", len(hello)) + hello
    # эти три поля пишем тегом <r 32>: на каждое рукопожатие свои, как у настоящего клиента
    parts, pos = [], 0
    for f in fields:
        at = rec.find(f, pos)
        parts += [f"<b 0x{rec[pos:at].hex()}>", "<r 32>"]
        pos = at + 32
    parts.append(f"<b 0x{rec[pos:].hex()}>")
    return "".join(p for p in parts if p != "<b 0x>")


AWG_PRESETS = ("minimal", "light", "standard", "strong", "site")


def _distinct_h(rng) -> tuple[int, int, int, int]:
    """Четыре различных 32-битных заголовка AmneziaWG (не пересекаются с 1..4 стандартного WG)."""
    vals: list[int] = []
    while len(vals) < 4:
        candidate = rng(5, 0x7FFFFFFF)
        if candidate not in vals:
            vals.append(candidate)
    return vals[0], vals[1], vals[2], vals[3]


def generate_awg_params(preset: str, sni: str = "") -> dict[str, int]:
    """Генерирует валидный набор параметров обфускации AmneziaWG по шаблону или по домену SNI.

    Гарантирует инварианты протокола: Jmin < Jmax, S1 + 56 != S2, H1..H4 попарно различны и > 4.
    """
    preset = str(preset or "").strip().lower()
    if preset not in AWG_PRESETS:
        raise ValueError("неизвестный шаблон AWG: " + ", ".join(AWG_PRESETS))
    if preset == "site":
        sni = check_sni(sni)
        stream = _seed(sni, "awg")
        def rng(lo: int, hi: int) -> int:
            span = hi - lo + 1
            return lo + (int.from_bytes(stream(4), "big") % span)
        jc = rng(4, 7)
        jmin = rng(30, 60)
        jmax = rng(max(jmin + 40, 90), 220)
        s1 = rng(20, 110)
        s2 = rng(20, 110)
    else:
        def rng(lo: int, hi: int) -> int:
            return lo + secrets.randbelow(hi - lo + 1)
        ranges = {
            "minimal": ((2, 3), (15, 30), (40, 60), (15, 35)),
            "light": ((3, 4), (25, 45), (60, 100), (20, 55)),
            "standard": ((4, 6), (35, 60), (90, 150), (30, 95)),
            "strong": ((6, 10), (50, 90), (140, 260), (45, 130)),
        }
        (jc_lo, jc_hi), (jn_lo, jn_hi), (jx_lo, jx_hi), (s_lo, s_hi) = ranges[preset]
        jc = rng(jc_lo, jc_hi)
        jmin = rng(jn_lo, jn_hi)
        jmax = rng(max(jmin + 10, jx_lo), jx_hi)
        s1 = rng(s_lo, s_hi)
        s2 = rng(s_lo, s_hi)
    while s1 + 56 == s2:
        s2 += 1
    h1, h2, h3, h4 = _distinct_h(rng)
    return {
        "Jc": jc, "Jmin": jmin, "Jmax": jmax,
        "S1": s1, "S2": s2,
        "H1": h1, "H2": h2, "H3": h3, "H4": h4,
    }
