"""Шифрованная подписка: каждая ссылка превращается в yptun-enc://v1/<base64url(nonce12 + ChaCha20(b"YPE1" + ссылка))>.

Ключ общий с приложением YPtun (SubscriptionCrypto.kt) и лежит в его коде, поэтому это защита от
просмотра ссылок глазами и от пересылки скриншотов, а не от того, кто разбирает приложение.
Одинаковая ссылка шифруется одинаково (nonce = HMAC от текста), чтобы подписка не менялась без причины."""
import base64
import hashlib
import hmac

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms

PREFIX = "yptun-enc://v1/"
MAGIC = b"YPE1"
KEY = bytes.fromhex("3ada5b1420a9a6ba2f7524a69eb8bc5fd05d58fd4a66b61229182463fb327a19")


def _chacha(nonce: bytes, data: bytes) -> bytes:
    # cryptography ждёт 16 байт: счётчик (LE, с нуля) и 12 байт nonce
    c = Cipher(algorithms.ChaCha20(KEY, bytes(4) + nonce), mode=None).encryptor()
    return c.update(data) + c.finalize()


def encrypt(link: str) -> str:
    plain = MAGIC + link.encode()
    nonce = hmac.new(KEY, plain, hashlib.sha256).digest()[:12]
    return PREFIX + base64.urlsafe_b64encode(nonce + _chacha(nonce, plain)).decode().rstrip("=")


def decrypt(text: str) -> str | None:
    if not text.startswith(PREFIX):
        return None
    raw = text[len(PREFIX):]
    try:
        blob = base64.urlsafe_b64decode(raw + "=" * (-len(raw) % 4))
    except ValueError:
        return None
    if len(blob) < 12 + len(MAGIC):
        return None
    plain = _chacha(blob[:12], blob[12:])
    return plain[len(MAGIC):].decode() if plain.startswith(MAGIC) else None
