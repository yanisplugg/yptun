"""Ссылка tt://?<base64url> для клиента TrustTunnel (формат DEEP_LINK.md, версия 1: её выдаёт endpoint 1.1.x и понимает клиент 1.1.x).

Кодировщик повторяет официальный scripts/config_to_deeplink.py и порядок полей, в котором их пишет сам endpoint при экспорте,
поэтому ссылка совпадает с выданной `trusttunnel_endpoint -c <user> -a <addr> --format deeplink`.
"""
from __future__ import annotations

import base64
import re

TAG_HOSTNAME, TAG_ADDRESS, TAG_CUSTOM_SNI, TAG_USERNAME, TAG_PASSWORD = 0x01, 0x02, 0x03, 0x05, 0x06
TAG_CERTIFICATE, TAG_UPSTREAM_PROTOCOL, TAG_NAME = 0x08, 0x09, 0x0C
VERSION = 1  # клиенты TrustTunnel 1.1.x читают версию 1; версия 2 добавляет только ссылку подписки
PROTOCOLS = {"http2": 1, "http3": 2}


def varint(value: int) -> bytes:
    """Целое переменной длины как в TLS/QUIC (RFC 9000, 16)."""
    if value < 0x40:
        return bytes([value])
    if value < 0x4000:
        return (value | 0x4000).to_bytes(2, "big")
    if value < 0x40000000:
        return (value | 0x80000000).to_bytes(4, "big")
    return (value | 0xC000000000000000).to_bytes(8, "big")


def tlv(tag: int, value: bytes) -> bytes:
    return varint(tag) + varint(len(value)) + value


def pem_to_der(pem: str) -> bytes:
    """Все сертификаты из PEM подряд (DER)."""
    blocks = re.findall(r"-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----", pem, re.S)
    if not blocks:
        raise ValueError("в сертификате нет блока BEGIN CERTIFICATE")
    return b"".join(base64.b64decode("".join(b.split())) for b in blocks)


def deeplink(*, hostname: str, addresses: list[str], username: str, password: str, certificate: str = "",
             upstream_protocol: str = "http2", name: str = "") -> str:
    if upstream_protocol not in PROTOCOLS:
        raise ValueError(f"неизвестный протокол клиента: {upstream_protocol}")
    buf = tlv(0x00, varint(VERSION)) + tlv(TAG_HOSTNAME, hostname.encode()) + tlv(TAG_USERNAME, username.encode()) + tlv(TAG_PASSWORD, password.encode())
    for addr in addresses:
        buf += tlv(TAG_ADDRESS, addr.encode())
    if certificate:
        buf += tlv(TAG_CERTIFICATE, pem_to_der(certificate))
    if upstream_protocol != "http2":
        buf += tlv(TAG_UPSTREAM_PROTOCOL, bytes([PROTOCOLS[upstream_protocol]]))
    if name:
        buf += tlv(TAG_NAME, name.encode())
    return "tt://?" + base64.urlsafe_b64encode(buf).rstrip(b"=").decode("ascii")
