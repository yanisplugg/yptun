"""Рецепты установки серверных частей на узел.

Рецепт - это ФИКСИРОВАННЫЙ набор шагов, который живёт в самом агенте. Панель присылает только
настройки узла и название команды (install, start, stop, restart); произвольных команд панель
агенту не передаёт. Рецепты повторяют проверенные скрипты установки из приложения YPtun.
"""
import base64
import gzip
import hashlib
import json
import os
import random
import re
import secrets
import socket
import time
import urllib.request
import uuid
import zlib
from collections import namedtuple

Paths = namedtuple("Paths", "base bin etc state secrets")  # реальные пути на узле


class Base:
    """Что умеет рецепт по умолчанию."""
    net = None            # "tcp" / "udp" / None: слушает ли узел порт
    privileged = False    # True: служба от root с сетевыми правами (сама создаёт tun и NAT)
    restart_sec = 5
    wait_after_start = 0  # секунд ждать и проверять журнал после запуска

    def extra_nets(self, node):
        """Дополнительные сетевые протоколы того же порта (у TrustTunnel - UDP для QUIC)."""
        return list(getattr(self, "extra_net", ()))

    def pre_install(self, a, node, p):
        pass

    def prepare(self, a, node, p):
        pass

    def validate(self, a, node, p):
        pass

    def facts(self, a, node, p):
        return {}

    def unit_lines(self, node, p):
        """Дополнительные строки unit: (раздел Unit, раздел Service)."""
        return [], []

    def post_start(self, a, node, p):
        pass

    def pre_uninstall(self, a, node, p):
        """Что убрать до удаления службы, кроме её файлов (у большинства протоколов - ничего)."""


    def _transport_bridge(self, a, node, c):
        unit = f"qpttc{int(node['id'])}-transport"
        unit_file = f"/etc/systemd/system/{unit}.service"
        port = int(c.get("transport_bridge_port") or 0)
        source = str(c.get("transport_source") or "").strip()
        interface = str(c.get("transport_interface") or "").strip()
        if not port or not (source or interface):
            if a.exists(unit_file):
                a.sh(["systemctl", "disable", "--now", unit], check=False)
                os.remove(a._l(unit_file))
                a.sh(["systemctl", "daemon-reload"], check=False)
            return ""
        if not re.fullmatch(r"[1-9][0-9]{2,4}", str(port)) or (source and not re.fullmatch(r"[0-9a-fA-F:.]+", source)):
            raise ValueError("invalid TrustTunnel transport bridge")
        if interface and not re.fullmatch(r"[a-zA-Z0-9_.:-]+", interface):
            raise ValueError("invalid TrustTunnel transport interface")
        if a.sh(["sh", "-c", "command -v socat"], check=False)[0] != 0:
            a.sh(["apt-get", "update"], check=False)
            a.sh(["apt-get", "install", "-y", "socat"], check=False)
        if a.sh(["sh", "-c", "command -v socat"], check=False)[0] != 0:
            raise ValueError("socat is required for TrustTunnel transport bridge")
        target_ip = socket.getaddrinfo(c["host"], int(c["port"]), socket.AF_INET, socket.SOCK_STREAM)[0][4][0]
        target = f"{target_ip}:{int(c['port'])}"
        interface_bind = f",so-bindtodevice={interface}" if interface else ""
        source_bind = f",bind={source}" if source else ""
        text = f"""[Unit]
Description=TrustTunnel transport bridge (node {int(node['id'])})
After=network-online.target
Wants=network-online.target

[Service]
ExecStart=/usr/bin/socat TCP-LISTEN:{port},bind=127.0.0.1,reuseaddr,fork TCP:{target}{source_bind}{interface_bind}
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
"""
        changed = self._put(a, unit_file, text, 0o644)
        if changed:
            a.sh(["systemctl", "daemon-reload"], check=False)
        active = a.sh(["systemctl", "is-active", unit], check=False)[1].strip() == "active"
        if changed or not active:
            a.sh(["systemctl", "enable", unit], check=False)
            a.sh(["systemctl", "restart" if active else "start", unit], check=False)
        return f"127.0.0.1:{port}"


def toml_str(value: str) -> str:
    return str(value).replace("\\", "\\\\").replace('"', '\\"')


def clean_list(text, default):
    """Из строки через запятую оставляет только адреса вида ip[:порт] или домен: так в конфиг не попадёт лишнего."""
    import re
    items = [x.strip() for x in re.split(r"[,\s;]+", str(text or "")) if x.strip()]
    items = [x for x in items if re.fullmatch(r"[0-9A-Za-z.:\-\[\]]+", x)]
    return items or default


def udp_redirect(a, node, on=True):
    """Порт для клиентов (public_port), отличный от порта узла: UDP этого порта перенаправляется на порт узла правилом NAT.
    Только для пакетов, адресованных самому серверу (addrtype LOCAL): иначе под правило попадает и транзитный трафик людей
    через туннели узла (DNS на 1.1.1.1:53, QUIC на :443) и у них пропадает интернет.
    Правило ставится первым в цепочке и проверяется на каждом проходе, поэтому переживает перезагрузку сервера."""
    pub, port = int(node["params"].get("public_port") or 0), int(node["port"])
    if not pub or pub == port:
        return
    tail = ["--dport", str(pub), "-j", "REDIRECT", "--to-ports", str(port)]
    rule = ["-p", "udp", "-m", "addrtype", "--dst-type", "LOCAL"] + tail
    chk = lambda r: a.sh(["iptables", "-t", "nat", "-C", "PREROUTING"] + r, check=False)[0] == 0
    while chk(["-p", "udp"] + tail):  # прежнее правило без addrtype перехватывало и чужой транзит
        a.sh(["iptables", "-t", "nat", "-D", "PREROUTING", "-p", "udp"] + tail, check=False)
    have = chk(rule)
    if on and not have:
        a.sh(["iptables", "-t", "nat", "-I", "PREROUTING", "1"] + rule, check=False)
    elif not on and have:
        a.sh(["iptables", "-t", "nat", "-D", "PREROUTING"] + rule, check=False)


# ---------------------------------------------------------------- SNOLC
_SNOLC_ENGINE = """wire_version = 1

[paths]
packages = "builtin"
state = "{state}"

[engine]
max_sessions = 8
max_flows = 1024
max_pending_sessions = 8
max_pending_opens = 64
max_managed_bytes = 536870912
max_commands = 64
max_events = 256
max_io_chunk = 16384
max_ingress_packets_per_tick = 32
connect_timeout_ms = 15000
handshake_timeout_ms = 15000
shutdown_timeout_ms = 5000

[stack]
ipv4 = true
ipv6 = true
mtu = 1280
tcp_socket_rx_bytes = 65536
tcp_socket_tx_bytes = 65536
udp_socket_rx_bytes = 131072
udp_socket_tx_bytes = 131072
udp_metadata_slots = 8
packet_queue_bytes = 262144
max_udp_payload_bytes = 65507
reassembly_slots = 4
reassembly_timeout_ms = 15000

[yamux]
max_streams_per_session = 129
receive_window_bytes = 33816576
split_send_size = 16384
read_after_close = true

[logging]
mode = "file"
source = "toml"
levels = ["warning", "error"]
file = "{state}/snolc.log"
limit = "8mb"
queue_bytes = 65536
max_record_bytes = 2048
flush_interval_ms = 1000
on_io_error = "event"

[control]
mode = "off"

[[tunnels]]
name = "main"
role = "server"
adapters = ["modules/direct.toml"]
protection = "modules/noise.toml"
carrier = "modules/tcp.toml"
policy = "modules/policy.toml"
"""


def _snolc_module(instance, pkg, options, role="server"):
    return ('wire_version = 1\ninstance = "%s"\npackage = "owenewans/%s@0.0.4"\nrole = "%s"\n\n[options]\n%s\n'
            % (instance, pkg, role, options.strip()))


# клиент каскада: тот же движок в роли client, SOCKS5 только на loopback; к нему ходит адаптер direct входа (upstream)
_SNOLC_CLIENT_ENGINE = (_SNOLC_ENGINE.replace('role = "server"', 'role = "client"')
                        .replace("modules/direct.toml", "modules/socks5.toml"))

_SNOLC_CLIENT_UNIT = """[Unit]
Description=SNOLC cascade client (node {node})
After=network-online.target
Wants=network-online.target

[Service]
User={user}
ExecStart={exe} run {cfg}
Restart=always
RestartSec=3
LimitNOFILE=65536
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
PrivateTmp=true
PrivateDevices=true
ReadWritePaths={state}
MemoryMax=200M

[Install]
WantedBy=multi-user.target
"""


class Snolc(Base):
    key, artifact, net, exe = "snolc", "snolc-server", "tcp", "snolc"

    def socks_port(self, node):
        return 22000 + int(node["id"]) % 20000

    def client_unit(self, node):
        return f"qpsnc{int(node['id'])}"

    def files(self, node, p):
        port = int(node["port"])
        slots = max(1, min(64, int(node["params"].get("server_slots") or 16)))
        engine = _SNOLC_ENGINE.format(state=p.state)
        budget = max(64, min(1536, int(node["params"].get("mem_mb") or 256) * 3 // 4)) * 1024 * 1024
        window = int(re.search(r"(?m)^receive_window_bytes = (\d+)$", engine).group(1))
        slots = min(slots, max(1, budget // window))
        engine = engine.replace("max_sessions = 8", f"max_sessions = {slots}")
        engine = engine.replace("max_pending_sessions = 8", f"max_pending_sessions = {slots}")
        engine = engine.replace("max_flows = 1024", f"max_flows = {max(1024, slots * 128)}")
        engine = engine.replace("max_managed_bytes = 536870912", f"max_managed_bytes = {budget}")
        engine = engine.replace("handshake_timeout_ms = 15000", "handshake_timeout_ms = 5000")
        head, tunnel = engine.rsplit("[[tunnels]]", 1)
        engine = head + "".join("[[tunnels]]" + tunnel.replace('name = "main"', f'name = "main-{i + 1}"') for i in range(slots))
        # вход каскада: весь исходящий трафик идёт через локальный клиент к выходу; пока клиента нет, потоки не открываются (напрямую не выходит)
        up = '\nupstream = "127.0.0.1:%d"' % self.socks_port(node) if str(node["params"].get("exit_node", "")).strip() else ""
        return {
            "snolc.toml": engine,
            "modules/direct.toml": _snolc_module("direct-main", "adapter-direct",
                'dns_mode = "system"\nmax_pending_opens = 64\nmax_resolved_addresses = 16\n'
                'resolve_timeout_ms = 15000\nconnect_timeout_ms = 15000' + up),
            "modules/noise.toml": _snolc_module("noise-main", "protection-noise",
                'mode = "server"\nprivate_key_file = "%s/priv.hex"' % p.etc),
            "modules/tcp.toml": _snolc_module("tcp-main", "carrier-tcp",
                'mode = "listen"\nendpoint_ip = "0.0.0.0:%d"\nmax_connections = %d\nnodelay = true' % (port, slots * 2)),
            "modules/policy.toml": _snolc_module("policy-main", "policy-dummy", "pump_buffer_bytes = 16384"),
        }

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} run {p.etc}/snolc.toml"

    def prepare(self, a, node, p):
        """Ключи создаются один раз и сохраняются: выданные ссылки продолжают работать после переустановки."""
        if not a.exists(f"{p.etc}/priv.hex"):
            a.sh([f"{p.bin}/{self.exe}", "keygen", f"{p.etc}/priv.hex", f"{p.etc}/pub.hex"])
        a.sh(["chmod", "600", f"{p.etc}/priv.hex"])

    def validate(self, a, node, p):
        a.sh([f"{p.bin}/{self.exe}", "validate", f"{p.etc}/snolc.toml"])

    def facts(self, a, node, p):
        out = {"public_key": a.read(f"{p.etc}/pub.hex").strip()}
        if node.get("cascade"):
            out.update(self._cascade_facts(a, node))
        return out

    # ----- каскад
    def sync_users(self, a, node, p, allowed, last):
        """У SNOLC один общий ключ, личных логинов и счётчиков нет; здесь только держим клиент каскада в актуальном виде."""
        try:
            self._cascade(a, node, p)
        except Exception as exc:  # noqa: BLE001 - каскад не должен ронять агент
            a.log("warn", f"каскад не применён: {exc}")
        return []

    def _put(self, a, path, text, mode=0o644):
        if a.exists(path) and a.read(path) == text:
            return False
        a.write(path, text, mode)
        return True

    def _transport_bridge(self, a, node, c):
        unit = f"qpttc{int(node['id'])}-transport"
        unit_file = f"/etc/systemd/system/{unit}.service"
        port = int(c.get("transport_bridge_port") or 0)
        source = str(c.get("transport_source") or "").strip()
        interface = str(c.get("transport_interface") or "").strip()
        if not port or not (source or interface):
            if a.exists(unit_file):
                a.sh(["systemctl", "disable", "--now", unit], check=False)
                os.remove(a._l(unit_file))
                a.sh(["systemctl", "daemon-reload"], check=False)
            return ""
        if not re.fullmatch(r"[1-9][0-9]{2,4}", str(port)) or (source and not re.fullmatch(r"[0-9a-fA-F:.]+", source)):
            raise ValueError("invalid TrustTunnel transport bridge")
        if interface and not re.fullmatch(r"[a-zA-Z0-9_.:-]+", interface):
            raise ValueError("invalid TrustTunnel transport interface")
        if a.sh(["sh", "-c", "command -v socat"], check=False)[0] != 0:
            a.sh(["apt-get", "update"], check=False)
            a.sh(["apt-get", "install", "-y", "socat"], check=False)
        if a.sh(["sh", "-c", "command -v socat"], check=False)[0] != 0:
            raise ValueError("socat is required for TrustTunnel transport bridge")
        target_ip = socket.getaddrinfo(c["host"], int(c["port"]), socket.AF_INET, socket.SOCK_STREAM)[0][4][0]
        target = f"{target_ip}:{int(c['port'])}"
        route = f"ExecStartPre=/sbin/ip route replace {target_ip}/32 dev {interface}\n" if interface else ""
        source_bind = f",bind={source}" if source else ""
        text = f"""[Unit]
Description=TrustTunnel transport bridge (node {int(node['id'])})
After=network-online.target
Wants=network-online.target

[Service]
{route}ExecStart=/usr/bin/socat TCP-LISTEN:{port},bind=127.0.0.1,reuseaddr,fork TCP:{target}{source_bind}
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
"""
        changed = self._put(a, unit_file, text, 0o644)
        if changed:
            a.sh(["systemctl", "daemon-reload"], check=False)
        active = a.sh(["systemctl", "is-active", unit], check=False)[1].strip() == "active"
        if changed or not active:
            a.sh(["systemctl", "enable", "--now", unit], check=False)
        return f"127.0.0.1:{port}"

    def _cascade(self, a, node, p):
        c, unit = node.get("cascade"), self.client_unit(node)
        unit_file, cdir = f"/etc/systemd/system/{unit}.service", f"{p.etc}/cascade"
        if not c:  # каскад выключен или удалён: клиент снимается
            if a.exists(unit_file):
                a.sh(["systemctl", "disable", "--now", unit], check=False)
                os.remove(a._l(unit_file))
                a.sh(["systemctl", "daemon-reload"], check=False)
                a.sh(["systemctl", "reset-failed", unit], check=False)
            return
        # carrier-tcp принимает только IP, поэтому имя выхода разрешается здесь; смена адреса перепишет файл и перезапустит клиент
        ip = socket.getaddrinfo(c["host"], int(c["port"]), socket.AF_INET, socket.SOCK_STREAM)[0][4][0]
        user, state = a.node_user(node), f"{p.state}/cascade"
        a.mkdir(f"{cdir}/modules", 0o755)
        a.mkdir(state, 0o755)
        changed = False
        files = {
            "snolc.toml": _SNOLC_CLIENT_ENGINE.format(state=state),
            "exit.pub": c["public_key"].strip() + "\n",
            "modules/socks5.toml": _snolc_module("socks5-main", "adapter-socks5",
                'listen = "127.0.0.1:%d"\nmax_connections = 256\nmax_udp_associations = 64\nmax_request_bytes = 1024\nreject_fragments = true' % self.socks_port(node), "client"),
            "modules/noise.toml": _snolc_module("noise-main", "protection-noise",
                'mode = "client"\nserver_public_key_file = "%s/exit.pub"' % cdir, "client"),
            "modules/tcp.toml": _snolc_module("tcp-main", "carrier-tcp",
                'mode = "connect"\nendpoint_ip = "%s:%d"\nmax_connections = 2\nnodelay = true' % (ip, int(c["port"])), "client"),
            "modules/policy.toml": _snolc_module("policy-main", "policy-dummy", "pump_buffer_bytes = 16384", "client"),
        }
        for rel, text in files.items():
            changed |= self._put(a, f"{cdir}/{rel}", text)
        a.sh(["chown", "-R", f"{user}:{user}", state], check=False)
        a.sh(["chown", "-R", f"root:{user}", cdir], check=False)
        unit_changed = self._put(a, unit_file, _SNOLC_CLIENT_UNIT.format(node=int(node["id"]), user=user, exe=f"{p.bin}/{self.exe}",
                                                                          cfg=f"{cdir}/snolc.toml", state=state))
        if unit_changed:
            a.sh(["systemctl", "daemon-reload"], check=False)
        active = a.sh(["systemctl", "is-active", unit], check=False)[1].strip() == "active"
        if unit_changed or not active:
            a.sh(["systemctl", "enable", "--now", unit], check=False)
        elif changed:
            a.sh(["systemctl", "restart", unit], check=False)

    def _probe(self, a, node):
        """Сквозная проверка: через клиент каскада открывается TCP до 1.1.1.1:443 (значит туннель, выход и его сеть живы). Не чаще раза в минуту."""
        cache = a.__dict__.setdefault("_snolc_probe", {})
        now = time.time()
        if now - cache.get(node["id"], (0, "0"))[0] < 60:
            return cache[node["id"]][1]
        ok = "0"
        try:
            with socket.create_connection(("127.0.0.1", self.socks_port(node)), timeout=3) as s:
                s.settimeout(8)
                s.sendall(b"\x05\x01\x00")
                if s.recv(2) == b"\x05\x00":
                    s.sendall(b"\x05\x01\x00\x01\x01\x01\x01\x01\x01\xbb")
                    ok = "1" if s.recv(10)[1:2] == b"\x00" else "0"
        except OSError:
            pass
        cache[node["id"]] = (now, ok)
        return ok

    def _cascade_facts(self, a, node):
        unit = self.client_unit(node)
        active = a.sh(["systemctl", "is-active", unit], check=False)[1].strip() == "active"
        c = node["cascade"]
        return {"casc_active": "1" if active else "0", "casc_exit": f"{c['host']}:{c['port']}", "casc_up": self._probe(a, node) if active else "0"}

    def pre_uninstall(self, a, node, p):
        try:
            self._cascade(a, {**node, "cascade": None}, p)
        except Exception:  # noqa: BLE001 - снятие узла не должно упираться в разбор настроек
            pass


# ---------------------------------------------------------------- MasterDNS
class MasterDns(Base):
    key, artifact, net, exe = "masterdns", "masterdns-server", "udp", "masterdns-server"

    def files(self, node, p):
        prm = node["params"]
        domains = clean_list(prm.get("domains"), [])
        if not domains:
            raise ValueError("не указан домен туннеля")
        upstream = [x if ":" in x else x + ":53" for x in clean_list(prm.get("dns_upstream"), ["1.1.1.1:53", "8.8.8.8:53"])]
        enc = max(0, min(5, int(prm.get("enc", 1))))
        arr = lambda items: ", ".join('"%s"' % toml_str(i) for i in items)
        cfg = (
            'PROTOCOL_TYPE = "SOCKS5"\n'
            f"DOMAIN = [{arr(domains)}]\n"
            'UDP_HOST = ""\n'
            f"UDP_PORT = {int(node['port'])}\n"
            f"DATA_ENCRYPTION_METHOD = {enc}\n"
            f'ENCRYPTION_KEY_FILE = "{p.etc}/encrypt_key.txt"\n'
            "SUPPORTED_UPLOAD_COMPRESSION_TYPES = [0, 1, 2, 3]\n"
            "SUPPORTED_DOWNLOAD_COMPRESSION_TYPES = [0, 1, 2, 3]\n"
            f"DNS_UPSTREAM_SERVERS = [{arr(upstream)}]\n"
            "USE_EXTERNAL_SOCKS5 = false\n"
            'LOG_LEVEL = "INFO"\n')
        return {"server_config.toml": cfg}

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} -config {p.etc}/server_config.toml -nowait"

    def prepare(self, a, node, p):
        a.sh([f"{p.bin}/{self.exe}", "-config", f"{p.etc}/server_config.toml", "-genkey", "-nowait"])
        a.sh(["chmod", "600", f"{p.etc}/encrypt_key.txt"])

    def validate(self, a, node, p):
        pass

    def facts(self, a, node, p):
        return {"key": a.read(f"{p.etc}/encrypt_key.txt").strip()}

    def sync_users(self, a, node, p, allowed, last):
        """Делегирование DNS всегда идёт на порт 53, а он занят системным резолвером: узел слушает свой порт, агент перенаправляет на него 53."""
        udp_redirect(a, node)
        return []

    def pre_uninstall(self, a, node, p):
        udp_redirect(a, node, on=False)


# ---------------------------------------------------------------- Freeturn (режим udp: WireGuard выход)
class Freeturn(Base):
    """freeturn-server принимает туннель и отдаёт его в WireGuard-интерфейс узла (ftwg<порт>) с NAT.
    Ключи создаются один раз и лежат в каталоге secrets (только root); клиенту уходят
    ключ обфускации и готовая конфигурация WireGuard."""
    key, artifact, net, exe = "freeturn", "freeturn-server", "udp", "freeturn-server"

    def addr(self, node):
        port = int(node["port"])
        n = port % 250 + 1
        return n, 51820 + n

    def iface(self, node):
        return f"ftwg{int(node['port'])}"

    def pre_install(self, a, node, p):
        if a.sh(["sh", "-c", "command -v wg"], check=False)[0] != 0:
            a.log("info", "ставлю wireguard-tools")
            a.sh(["apt-get", "install", "-y", "wireguard-tools"])
        if a.sh(["sh", "-c", "command -v iptables"], check=False)[0] != 0:
            raise ValueError("на узле нет iptables: нужен для NAT туннеля")

    def files(self, node, p):
        return {}

    def _key(self, a, path, argv):
        if not a.exists(path):
            _, out = a.sh(argv)
            a.write(path, out.strip() + "\n", 0o600)
        return a.read(path).strip()

    def prepare(self, a, node, p):
        n, wg_port = self.addr(node)
        iface = self.iface(node)
        os_dirs = (p.secrets,)
        for d in os_dirs:
            a.mkdir(d, 0o700)
        spriv = self._key(a, f"{p.secrets}/wg_server.key", ["wg", "genkey"])
        cpriv = self._key(a, f"{p.secrets}/wg_client.key", ["wg", "genkey"])
        spub = a.sh(["wg", "pubkey"], stdin=spriv)[1].strip()
        cpub = a.sh(["wg", "pubkey"], stdin=cpriv)[1].strip()
        self.prepare_transport(a, node, p)
        _, route = a.sh(["ip", "route", "show", "default"], check=False)
        m = re.search(r"dev (\S+)", route)
        wan = m.group(1) if m else "eth0"
        conf = (
            "[Interface]\n"
            f"Address = 10.7.{n}.1/24\nListenPort = {wg_port}\nPrivateKey = {spriv}\n"
            "PostUp = sysctl -w net.ipv4.ip_forward=1\n"
            f"PostUp = iptables -t nat -A POSTROUTING -s 10.7.{n}.0/24 -o {wan} -j MASQUERADE\n"
            f"PostUp = iptables -I FORWARD 1 -i {iface} -j ACCEPT\nPostUp = iptables -I FORWARD 1 -o {iface} -j ACCEPT\n"
            f"PostDown = iptables -t nat -D POSTROUTING -s 10.7.{n}.0/24 -o {wan} -j MASQUERADE\n"
            f"PostDown = iptables -D FORWARD -i {iface} -j ACCEPT\nPostDown = iptables -D FORWARD -o {iface} -j ACCEPT\n\n"
            + self.common_peer(cpub, n))
        path = f"/etc/wireguard/{iface}.conf"
        changed = not (a.exists(path) and a.read(path) == conf)
        if changed:
            a.write(path, conf, 0o600)
        a.sh(["systemctl", "enable", f"wg-quick@{iface}"])
        a.sh(["systemctl", "restart" if changed else "start", f"wg-quick@{iface}"])
        prm = node["params"]
        local = int(prm.get("local_port", 9000))
        client = (
            "[Interface]\n"
            f"PrivateKey = {cpriv}\nAddress = 10.7.{n}.2/32\nDNS = {prm.get('dns', '1.1.1.1')}\nMTU = {int(prm.get('mtu', 1200))}\n\n"
            f"[Peer]\nPublicKey = {spub}\nEndpoint = 127.0.0.1:{local}\nAllowedIPs = 0.0.0.0/0\nPersistentKeepalive = 25\n")
        a.write(f"{p.secrets}/client.conf", client, 0o600)

    def prepare_transport(self, a, node, p):
        self._key(a, f"{p.secrets}/obf.key", [f"{p.bin}/{self.exe}", "-gen-obf-key"])

    def common_peer(self, public_key, net):
        return f"[Peer]\nPublicKey = {public_key}\nAllowedIPs = 10.7.{net}.2/32\n"

    def validate(self, a, node, p):
        pass

    def exec_start(self, a, node, p):
        _, wg_port = self.addr(node)
        prof = re.sub(r"[^a-z0-9]", "", str(node["params"].get("obf_profile", "rtpopus")).lower()) or "rtpopus"
        key = a.read(f"{p.secrets}/obf.key").strip()
        return (f"{p.bin}/{self.exe} -listen 0.0.0.0:{int(node['port'])} -connect 127.0.0.1:{wg_port} "
                f"-mode udp -obf-profile {prof} -obf-key {key}")

    def pre_uninstall(self, a, node, p):
        iface = self.iface(node)
        a.sh(["systemctl", "stop", f"wg-quick@{iface}"], check=False)       # PostDown сам снимает правила iptables
        a.sh(["systemctl", "disable", f"wg-quick@{iface}"], check=False)
        conf = a._l(f"/etc/wireguard/{iface}.conf")
        if os.path.exists(conf):
            os.remove(conf)

    def unit_lines(self, node, p):
        dep = f"wg-quick@{self.iface(node)}.service"
        return [f"After={dep}", f"Requires={dep}"], []

    def facts(self, a, node, p):
        out = {"obf_key": a.read(f"{p.secrets}/obf.key").strip(), "wg_conf": a.read(f"{p.secrets}/client.conf")}
        rc, pub = a.sh(["wg", "pubkey"], stdin=a.read(f"{p.secrets}/wg_server.key").strip(), check=False)
        if rc == 0 and pub.strip():
            out["wg_server_pub"] = pub.strip()  # панель по нему выдаёт каждому пользователю личный ключ
        # у кого личный пир уже стоит на узле: личный ключ выдаётся только им, остальные остаются на общем (он всегда работает)
        out["wg_ready"] = getattr(a, "wg_ready", "")
        return out

    def sync_users(self, a, node, p, allowed, last):
        """Личные пиры WireGuard: у каждого допущенного пользователя свой ключ и адрес, поэтому трафик виден по людям.
        Общий пир из конфигурации не трогаем. Пиры, которые добавил агент и которых панель больше не допускает, снимаются.
        last - сохранённые счётчики {публичный ключ: байт всего}; возвращает [{user_id, bytes}] с прошлого раза."""
        iface = self.iface(node)
        n, _ = self.addr(node)
        want = {}
        for u in allowed:
            key, addr = str(u.get("public_key", "")), str(u.get("address", ""))
            if re.fullmatch(r"[A-Za-z0-9+/]{43}=", key) and re.fullmatch(rf"10\.7\.{n}\.\d{{1,3}}/32", addr):
                want[key] = u
        rc, out = a.sh(["wg", "show", iface, "dump"], check=False)
        if rc != 0:
            return []
        have, ips = {}, {}
        for line in out.strip().splitlines()[1:]:  # первая строка - сам интерфейс
            f = line.split("\t")
            if len(f) >= 7 and f[5].isdigit() and f[6].isdigit():
                have[f[0]] = int(f[5]) + int(f[6])
                ips[f[0]] = f[3]
        for key, u in want.items():
            if key not in have or ips.get(key) != u["address"]:  # нет пира или у него старый адрес - привести к выданному панелью
                a.sh(["wg", "set", iface, "peer", key, "allowed-ips", u["address"]], check=False)
                have.setdefault(key, 0)
        for key in [k for k in last if k not in want]:
            a.sh(["wg", "set", iface, "peer", key, "remove"], check=False)
            last.pop(key, None)
        a.wg_ready = ",".join(str(u["user_id"])[:8] for u in want.values())  # пир только что подтверждён в wg show/set
        usage = []
        for key, u in want.items():
            cur, prev = have.get(key, 0), last.get(key, 0)
            delta = cur - prev if cur >= prev else cur  # счётчик обнулился (перезапуск интерфейса)
            last[key] = cur
            if delta > 0:
                usage.append({"user_id": u["user_id"], "bytes": delta})
        return usage


# ---------------------------------------------------------------- AmneziaWG (userspace amneziawg-go, личные ключи пользователей)
def x25519(k: bytes, u: bytes = b"\x09" + b"\x00" * 31) -> bytes:
    """Скалярное умножение на кривой 25519 (RFC 7748): публичный ключ WireGuard из приватного без внешних программ."""
    P, a24 = 2 ** 255 - 19, 121665
    kk = bytearray(k)
    kk[0] &= 248
    kk[31] &= 127
    kk[31] |= 64
    kn, x1 = int.from_bytes(kk, "little"), int.from_bytes(u, "little") & ((1 << 255) - 1)
    x2, z2, x3, z3, swap = 1, 0, x1, 1, 0
    for t in range(254, -1, -1):
        bit = (kn >> t) & 1
        swap ^= bit
        if swap:
            x2, x3, z2, z3 = x3, x2, z3, z2
        swap = bit
        A, B, C, D = (x2 + z2) % P, (x2 - z2) % P, (x3 + z3) % P, (x3 - z3) % P
        AA, BB, DA, CB = A * A % P, B * B % P, D * A % P, C * B % P
        E = (AA - BB) % P
        x3, z3 = pow(DA + CB, 2, P), x1 * pow(DA - CB, 2, P) % P
        x2, z2 = AA * BB % P, E * (AA + a24 * E) % P
    if swap:
        x2, z2 = x3, z3
    return (x2 * pow(z2, P - 2, P) % P).to_bytes(32, "little")


def default_wan(a):
    m = re.search(r"dev (\S+)", a.sh(["ip", "route", "show", "default"], check=False)[1])
    return m.group(1) if m else "eth0"


class AmneziaWG(Base):
    """amneziawg-go в режиме пользовательского пространства: tun, адрес и NAT агент поднимает сам, настройку отдаёт через UAPI-сокет.
    Каждому допущенному пользователю панель выдаёт личный ключ и адрес (sync_users), так что трафик виден по людям."""
    key, artifact, net, exe = "amneziawg", "amneziawg-server", "udp", "amneziawg-go"
    privileged = True
    wait_after_start = 3

    def n(self, node):
        return int(node["port"]) % 250 + 1

    def iface(self, node):
        return f"qawg{int(node['port'])}"

    def files(self, node, p):
        return {}

    def pre_install(self, a, node, p):
        if not os.path.exists(a._l("/dev/net/tun")):
            raise ValueError("на узле нет /dev/net/tun (в контейнере или VPS без TUN amneziawg-go не запустится)")
        for tool in ("iptables", "ip"):
            if a.sh(["sh", "-c", f"command -v {tool}"], check=False)[0] != 0:
                raise ValueError(f"на узле нет {tool}: он нужен для адреса и NAT туннеля")

    def prepare(self, a, node, p):
        a.mkdir(p.secrets, 0o700)
        keyfile = f"{p.secrets}/awg_server.key"
        if not a.exists(keyfile):
            a.write(keyfile, base64.b64encode(os.urandom(32)).decode() + "\n", 0o600)
        cfg = f"{p.etc}/awg.json"
        if a.exists(cfg):  # параметры маскировки создаются один раз: выданные ссылки продолжают работать
            cur = json.loads(a.read(cfg))
        else:
            rnd = random.SystemRandom()
            s1 = rnd.randint(15, 80)
            s2 = rnd.choice([x for x in range(15, 81) if x != s1 + 56])
            hs = rnd.sample(range(5, 2 ** 31 - 1), 4)
            cur = {"Jc": rnd.randint(4, 8), "Jmin": 40, "Jmax": 70, "S1": s1, "S2": s2,
                   "H1": hs[0], "H2": hs[1], "H3": hs[2], "H4": hs[3]}
        new = dict(cur)  # значения, заданные в настройках узла, важнее созданных; пустые остаются как есть
        for k in cur:
            v = str(node.get("params", {}).get(k, "")).strip()
            if v:
                if not v.isdigit():
                    raise ValueError(f"{k}: нужно целое число")
                new[k] = int(v)
        if not (1 <= new["Jc"] <= 128 and 0 < new["Jmin"] <= new["Jmax"] <= 1280 and 0 <= new["S1"] <= 1132 and 0 <= new["S2"] <= 1188
                and new["S1"] + 56 != new["S2"] and len({new[h] for h in ("H1", "H2", "H3", "H4")}) == 4
                and all(5 <= new[h] < 2 ** 32 for h in ("H1", "H2", "H3", "H4"))):
            raise ValueError("параметры AmneziaWG вне допустимых пределов: Jc 1–128, Jmin ≤ Jmax ≤ 1280, S1 ≤ 1132, S2 ≤ 1188, S1+56 ≠ S2, H1–H4 разные и ≥ 5")
        if new != cur or not a.exists(cfg):
            a.write(cfg, json.dumps(new), 0o644)

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} -f {self.iface(node)}"

    def unit_lines(self, node, p):
        return [], ["RuntimeDirectory=amneziawg", "RuntimeDirectoryPreserve=yes", "Environment=LOG_LEVEL=error"]

    def _priv(self, a, p):
        return base64.b64decode(a.read(f"{p.secrets}/awg_server.key").strip())

    def facts(self, a, node, p):
        out = {"server_public_key": base64.b64encode(x25519(self._priv(a, p))).decode(), "wg_pool": f"10.8.{self.n(node)}.0/24"}
        out.update({k: str(v) for k, v in json.loads(a.read(f"{p.etc}/awg.json")).items()})
        out["wg_ready"] = getattr(a, "wg_ready", "")
        out.update(self._cascade_facts(a, node))
        return out

    def _cascade_facts(self, a, node):
        """Состояние каскада для страницы «Каскады»: рукопожатие и трафик туннеля, подключённые клиенты, маршрут и NAT."""
        if not node.get("cascade"):
            return {}
        x, n, now = f"qawgx{int(node['port'])}", self.n(node), int(time.time())
        table, sub = 7000 + n, f"10.8.{n}.0/24"
        out = {"casc_hs": "-1", "casc_rx": "0", "casc_tx": "0", "casc_clients": "0"}
        try:
            rx = tx = 0
            for line in self.uapi(a, node, "get=1", x).splitlines():
                k, _, v = line.partition("=")
                if k == "last_handshake_time_sec" and v.isdigit() and int(v):
                    out["casc_hs"] = str(max(0, now - int(v)))
                elif k in ("rx_bytes", "tx_bytes") and v.isdigit():
                    rx, tx = (rx + int(v), tx) if k == "rx_bytes" else (rx, tx + int(v))
            out["casc_rx"], out["casc_tx"] = str(rx), str(tx)
            hs = [int(l.partition("=")[2]) for l in self.uapi(a, node, "get=1").splitlines()
                  if l.startswith("last_handshake_time_sec=") and l.partition("=")[2].isdigit()]
            out["casc_clients"] = str(sum(1 for t in hs if t and now - t < 180))
        except (OSError, ValueError):
            out["casc_hs"] = "-2"  # устройство каскада не отвечает
        out["casc_rule"] = "1" if f"{table}:" in a.sh(["ip", "rule", "show"], check=False)[1] else "0"
        out["casc_route"] = "1" if x in a.sh(["ip", "route", "show", "table", str(table)], check=False)[1] else "0"
        out["casc_nat"] = "1" if a.sh(["iptables", "-t", "nat", "-C", "POSTROUTING", "-s", sub, "-o", x, "-j", "MASQUERADE"], check=False)[0] == 0 else "0"
        return out

    def uapi(self, a, node, text, iface=None):
        """Один обмен по UAPI-сокету amneziawg-go; возвращает ответ без завершающей пустой строки."""
        iface = iface or self.iface(node)
        hook = getattr(a, "uapi", None)
        if hook:
            return hook(iface, text)
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(5)
        try:
            s.connect(a._l(f"/var/run/amneziawg/{iface}.sock"))
            s.sendall(text.encode() + b"\n\n")
            buf = b""
            while not buf.endswith(b"\n\n"):
                chunk = s.recv(65536)
                if not chunk:
                    break
                buf += chunk
        finally:
            s.close()
        return buf.decode().strip()

    def _device(self, a, node, p):
        """Приводит устройство к настройкам узла: ключ, порт, маскировка, адрес, NAT. Безопасно вызывать каждый цикл."""
        iface, n, port = self.iface(node), self.n(node), int(node["port"])
        cfg = json.loads(a.read(f"{p.etc}/awg.json"))
        have = self.uapi(a, node, "get=1").splitlines()
        if f"listen_port={port}" not in have or f"jc={cfg['Jc']}" not in have or f"h4={cfg['H4']}" not in have:
            lines = ["set=1", f"private_key={self._priv(a, p).hex()}", f"listen_port={port}"]
            lines += [f"{k.lower()}={cfg[k]}" for k in ("Jc", "Jmin", "Jmax", "S1", "S2", "H1", "H2", "H3", "H4")]
            if "errno=0" not in self.uapi(a, node, "\n".join(lines)):
                raise ValueError("amneziawg-go не принял настройку")
        if f"10.8.{n}.1/24" not in a.sh(["ip", "-4", "-br", "addr", "show", "dev", iface], check=False)[1]:
            a.sh(["ip", "addr", "add", f"10.8.{n}.1/24", "dev", iface], check=False)
        a.sh(["ip", "link", "set", "dev", iface, "mtu", "1280", "up"], check=False)
        a.sh(["sysctl", "-w", "net.ipv4.ip_forward=1"], check=False)
        wan = default_wan(a)
        for table, chain, add, rule in (("nat", "POSTROUTING", ["-A"], ["-s", f"10.8.{n}.0/24", "-o", wan, "-j", "MASQUERADE"]),
                                        ("filter", "FORWARD", ["-I", "FORWARD", "1"], ["-i", iface, "-j", "ACCEPT"]),
                                        ("filter", "FORWARD", ["-I", "FORWARD", "1"], ["-o", iface, "-j", "ACCEPT"])):
            if a.sh(["iptables", "-t", table, "-C", chain] + rule, check=False)[0] != 0:
                a.sh(["iptables", "-t", table] + (add if len(add) > 1 else add + [chain]) + rule, check=False)

    def _cascade(self, a, node, p):
        """Каскад: трафик подсети узла уходит не в интернет, а во второй туннель к узлу выхода (второй amneziawg-go в роли клиента).
        Входящие клиенты и их личные ключи остаются на этом узле, выходит трафик уже с узла выхода."""
        c, n = node.get("cascade"), self.n(node)
        x, sub, table = f"qawgx{int(node['port'])}", f"10.8.{n}.0/24", 7000 + n
        rule = ["from", sub, "lookup", str(table), "pref", str(table)]
        nat = ["-s", sub, "-o", x, "-j", "MASQUERADE"]
        self._cascade_gc(a, node, p, keep=x if c else "")
        have_rule = f"{table}:" in a.sh(["ip", "rule", "show"], check=False)[1]
        active = a.sh(["systemctl", "is-active", x], check=False)[1].strip() == "active"
        if not c:  # каскад выключен: убрать то, что осталось от прежних настроек
            if have_rule:
                a.sh(["ip", "rule", "del"] + rule, check=False)
            a.sh(["iptables", "-t", "nat", "-D", "POSTROUTING"] + nat, check=False)
            if active:
                a.sh(["systemctl", "stop", x], check=False)
            return
        if not active:
            a.sh(["mkdir", "-p", "/var/run/amneziawg"], check=False)
            a.sh(["systemd-run", "--unit", x, "--collect", "-p", "Restart=always", "-p", "MemoryMax=128M",
                  "-p", "Environment=LOG_LEVEL=error", f"{p.bin}/{self.exe}", "-f", x], check=False)
            time.sleep(1)
        pub = base64.b64decode(c["server_public_key"]).hex()
        ep = c.get("endpoint") or f"{socket.gethostbyname(c['host'])}:{int(c['port'])}"  # свой адрес выхода: например, локальный вход обёртки UDP в TCP, когда UDP до выхода не ходит
        have = self.uapi(a, node, "get=1", x).splitlines()
        i1 = c.get("i1", "")
        if not i1 and any(l.startswith("i1=") for l in have):  # маскировку выключили: устройство само её не забывает, поднимаем заново
            a.sh(["systemctl", "restart", x], check=False)
            time.sleep(1)
            have = self.uapi(a, node, "get=1", x).splitlines()
        want ={f"public_key={pub}", f"endpoint={ep}", f"jc={c['Jc']}", f"h4={c['H4']}"} | ({f"i1={i1}"} if i1 else set())
        if not want <= set(have):
            lines = ["set=1", f"private_key={base64.b64decode(c['private_key']).hex()}"]
            lines += [f"{k.lower()}={c[k]}" for k in ("Jc", "Jmin", "Jmax", "S1", "S2", "H1", "H2", "H3", "H4")]
            lines += [f"i1={i1}"] if i1 else []
            lines += ["replace_peers=true", f"public_key={pub}", f"endpoint={ep}", "persistent_keepalive_interval=25",
                      "replace_allowed_ips=true", "allowed_ip=0.0.0.0/0"]
            if "errno=0" not in self.uapi(a, node, "\n".join(lines), x):
                raise ValueError("второй amneziawg-go (каскад) не принял настройку")
        # на интерфейсе должен быть ровно один адрес: NAT берёт первый, а выход принимает только выданный этому узлу
        have_addr = re.findall(r"inet (\S+)", a.sh(["ip", "-4", "-o", "addr", "show", "dev", x], check=False)[1])
        for stale in [h for h in have_addr if h != c["address"]]:
            a.sh(["ip", "addr", "del", stale, "dev", x], check=False)
        if c["address"] not in have_addr:
            a.sh(["ip", "addr", "add", c["address"], "dev", x], check=False)
        a.sh(["ip", "link", "set", "dev", x, "mtu", str(int(c.get("mtu") or 1280)), "up"], check=False)  # внутри другого туннеля (например, WARP) нужен меньше
        a.sh(["ip", "route", "replace", "default", "dev", x, "table", str(table)], check=False)
        if not have_rule:
            a.sh(["ip", "rule", "add"] + rule, check=False)
        if a.sh(["iptables", "-t", "nat", "-C", "POSTROUTING"] + nat, check=False)[0] != 0:
            a.sh(["iptables", "-t", "nat", "-A", "POSTROUTING"] + nat, check=False)

    def _cascade_gc(self, a, node, p, keep=""):
        """Убирает следы прежних настроек каскада: устройства qawgx*, у которых нет хозяина (узел удалён) или которые остались
        от прежнего порта этого узла, вместе с их правилом маршрутизации и NAT. Устройство keep не трогается, если оно принадлежит узлу."""
        for line in a.sh(["systemctl", "list-units", "qawgx*", "--all", "--plain", "--no-legend"], check=False)[1].splitlines():
            m = re.fullmatch(r"qawgx(\d+)(\.service)?", (line.split() or [""])[0])
            if not m:
                continue
            unit = f"qawgx{m.group(1)}"
            path = re.search(r"path=(\S+)", a.sh(["systemctl", "show", "-p", "ExecStart", "--value", unit], check=False)[1])
            owner = re.match(r"/opt/qp-node/(\d+)/", path.group(1)) if path else None
            mine = bool(path) and path.group(1).startswith(f"{p.base}/")
            orphan = bool(owner) and a.sh(["systemctl", "cat", f"qp-node-{owner.group(1)}.service"], check=False)[0] != 0
            if not (orphan or (mine and unit != keep)):
                continue
            n_old = int(m.group(1)) % 250 + 1
            sub, table = f"10.8.{n_old}.0/24", 7000 + n_old
            a.sh(["systemctl", "stop", unit], check=False)
            a.sh(["ip", "rule", "del", "from", sub, "lookup", str(table), "pref", str(table)], check=False)
            a.sh(["ip", "route", "flush", "table", str(table)], check=False)
            a.sh(["iptables", "-t", "nat", "-D", "POSTROUTING", "-s", sub, "-o", unit, "-j", "MASQUERADE"], check=False)
            a.log("info", f"убрано устройство каскада {unit}: у него нет хозяина или сменился порт")

    def post_start(self, a, node, p):
        try:
            self._device(a, node, p)
        except OSError as exc:  # сокет мог ещё не появиться: настроит следующий цикл (sync_users)
            a.log("warn", f"amneziawg-go ещё не готов: {exc}")

    def pre_uninstall(self, a, node, p):
        self._cascade(a, {**node, "cascade": None}, p)  # устройство каскада, его правило и NAT уходят вместе с узлом
        iface, n, wan = self.iface(node), self.n(node), default_wan(a)
        for table, chain, rule in (("nat", "POSTROUTING", ["-s", f"10.8.{n}.0/24", "-o", wan, "-j", "MASQUERADE"]),
                                   ("filter", "FORWARD", ["-i", iface, "-j", "ACCEPT"]), ("filter", "FORWARD", ["-o", iface, "-j", "ACCEPT"])):
            a.sh(["iptables", "-t", table, "-D", chain] + rule, check=False)

    def sync_users(self, a, node, p, allowed, last):
        """Личные пиры: ключ и адрес каждого допущенного пользователя ставит панель. Возвращает [{user_id, bytes}] с прошлого раза."""
        n = self.n(node)
        self._device(a, node, p)
        try:  # каскад не должен мешать выдаче ключей и учёту трафика
            self._cascade(a, node, p)
        except (OSError, ValueError) as exc:
            a.log("warn", f"каскад не применён: {exc}")
        want = {}
        for u in allowed:
            key, addr = str(u.get("public_key", "")), str(u.get("address", ""))
            if re.fullmatch(r"[A-Za-z0-9+/]{43}=", key) and re.fullmatch(rf"10\.8\.{n}\.\d{{1,3}}/32", addr):
                want[base64.b64decode(key).hex()] = u
        have, ips, cur_peer = {}, {}, None
        for line in self.uapi(a, node, "get=1").splitlines():
            k, _, v = line.partition("=")
            if k == "public_key":
                cur_peer = v
                have[v] = 0
            elif cur_peer and k in ("rx_bytes", "tx_bytes") and v.isdigit():
                have[cur_peer] += int(v)
            elif cur_peer and k == "allowed_ip":
                ips.setdefault(cur_peer, []).append(v)
        for hexkey, u in want.items():
            if hexkey not in have or ips.get(hexkey) != [u["address"]]:
                self.uapi(a, node, f"set=1\npublic_key={hexkey}\nreplace_allowed_ips=true\nallowed_ip={u['address']}")
                have.setdefault(hexkey, 0)
        for hexkey in [k for k in last if k not in want]:
            self.uapi(a, node, f"set=1\npublic_key={hexkey}\nremove=true")
            last.pop(hexkey, None)
        a.wg_ready = ",".join(str(u["user_id"])[:8] for u in want.values())
        usage = []
        for hexkey, u in want.items():
            cur, prev = have.get(hexkey, 0), last.get(hexkey, 0)
            delta = cur - prev if cur >= prev else cur
            last[hexkey] = cur
            if delta > 0:
                usage.append({"user_id": u["user_id"], "bytes": delta})
        return usage


# ---------------------------------------------------------------- VK TURN (режим tcp: тот же freeturn-server, выход - локальный Xray/sing-box)
class VkTurn(Base):
    """freeturn-server в режиме tcp принимает агрегированные потоки клиента и отдаёт их на локальный сервер выхода
    (Xray или sing-box с тем же пользователем, что и в ссылке-выходе). Сам выход агент не ставит: адрес задаётся в настройках узла."""
    key, artifact, net, exe = "vkturn", "freeturn-server", "udp", "freeturn-server"

    def files(self, node, p):
        return {}

    def backend(self, node):
        value = str(node["params"].get("backend") or "127.0.0.1:443").strip()
        if not re.fullmatch(r"[0-9A-Za-z.\-]+:\d{1,5}", value):
            raise ValueError("адрес выхода должен быть вида host:порт")
        return value

    def prepare(self, a, node, p):
        a.mkdir(p.secrets, 0o700)
        keyfile = f"{p.secrets}/obf.key"
        if not a.exists(keyfile):
            _, out = a.sh([f"{p.bin}/{self.exe}", "-gen-obf-key"])
            a.write(keyfile, out.strip() + "\n", 0o600)
        self.backend(node)

    def exec_start(self, a, node, p):
        prof = re.sub(r"[^a-z0-9]", "", str(node["params"].get("obf_profile", "rtpopus")).lower()) or "rtpopus"
        return (f"{p.bin}/{self.exe} -listen 0.0.0.0:{int(node['port'])} -connect {self.backend(node)} "
                f"-mode tcp -obf-profile {prof} -obf-key {a.read(f'{p.secrets}/obf.key').strip()}")

    def facts(self, a, node, p):
        return {"obf_key": a.read(f"{p.secrets}/obf.key").strip()}


# ---------------------------------------------------------------- qWDTT (wdtt-server: сам поднимает WireGuard, NAT и BBR, поэтому от root)
class QWdtt(Base):
    key, artifact, net, exe = "qwdtt", "wdtt-server", "udp", "wdtt-server"
    privileged = True

    def files(self, node, p):
        return {}

    def pre_install(self, a, node, p):
        for tool in ("iptables", "ip"):
            if a.sh(["sh", "-c", f"command -v {tool}"], check=False)[0] != 0:
                raise ValueError(f"на узле нет {tool}: он нужен wdtt-server для NAT")

    def prepare(self, a, node, p):
        a.mkdir(p.secrets, 0o700)
        given = str(node["params"].get("password") or "").strip()
        keyfile = f"{p.secrets}/password"
        if given:
            if not re.fullmatch(r"[\x21-\x7e]{6,128}", given):
                raise ValueError("пароль: 6-128 печатных символов без пробелов")
            a.write(keyfile, given + "\n", 0o600)
        elif not a.exists(keyfile):
            a.write(keyfile, base64.urlsafe_b64encode(os.urandom(12)).decode() + "\n", 0o600)

    def exec_start(self, a, node, p):
        dns = ",".join(clean_list(node["params"].get("dns"), ["8.8.8.8"]))
        return (f"{p.bin}/{self.exe} -listen 0.0.0.0:{int(node['port'])} -password-file {p.secrets}/password "
                f"-dns {dns} -config-dir {p.state}")

    def facts(self, a, node, p):
        return {"password": a.read(f"{p.secrets}/password").strip()}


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



# ---------------------------------------------------------------- olcRTC (серверная сторона srv, настройка одним YAML-файлом)
class OlcRtc(Base):
    key, artifact, net, exe = "olcrtc", "olcrtc", None, "olcrtc"
    PROVIDERS = ("jitsi", "telemost", "wbstream", "salutejazz", "mtslink", "vkcalls")
    TRANSPORTS = ("datachannel", "vp8channel", "seichannel", "videochannel")

    def files(self, node, p):
        return {}

    def _key(self, a, node, p):
        given = str(node["params"].get("key") or "").strip().lower()
        if given:
            if not re.fullmatch(r"[0-9a-f]{64}", given):
                raise ValueError("ключ должен быть 64 hex-символа")
            return given
        path = f"{p.secrets}/crypto.key"
        if not a.exists(path):
            a.mkdir(p.secrets, 0o700)
            a.write(path, os.urandom(32).hex() + "\n", 0o600)
        return a.read(path).strip()

    def prepare(self, a, node, p):
        prm = node["params"]
        provider, transport = str(prm.get("provider", "")), str(prm.get("transport", ""))
        room = str(prm.get("room") or "").strip()
        if provider not in self.PROVIDERS:
            raise ValueError("провайдер: jitsi, telemost, wbstream, salutejazz, mtslink или vkcalls")
        if transport not in self.TRANSPORTS:
            raise ValueError("транспорт: datachannel, vp8channel, seichannel или videochannel")
        if not room or any(c in room for c in "\r\n"):
            raise ValueError("не указана комната")
        if provider == "salutejazz":
            room = jazz_room(room)
        dns = str(prm.get("dns") or "8.8.8.8:53").strip()
        if not re.fullmatch(r"[0-9A-Za-z.\-]+:\d{1,5}", dns):
            raise ValueError("DNS должен быть вида host:порт")
        key = self._key(a, node, p)
        token = str(prm.get("auth_token") or "").strip()
        a.write(f"{p.etc}/server.yaml", self._yaml(provider, transport, room, key, token, dns), 0o640)
        # Мультикомната: по отдельному процессу olcRTC на каждую дополнительную комнату (у ядра одна комната на процесс).
        extra = self.extra_rooms(prm, key)
        for i in range(2, self.MAX_EXTRA + 2):  # лишние файлы от прежних настроек убираем
            self._rm(a, f"{p.etc}/server-{i}.yaml")
        for i, r in enumerate(extra, start=2):
            a.write(f"{p.etc}/server-{i}.yaml", self._yaml(r["provider"], r["transport"], r["room"], r["key"], token, dns), 0o640)
        if extra:
            # Каждая комната под своим присмотром. Раньше упавший процесс ронял всю службу (wait -n; exit 1): одна
            # мёртвая комната (закрыта, ссылка устарела, площадка отвечает 403) перезапускала службу каждые 5 секунд
            # и убивала остальные, которые не успевали даже подключиться. Теперь упавшая комната ждёт и пробует снова
            # (5, 10, 20, 40, 60 секунд; после минуты работы счёт заново), а соседние не трогаются.
            files = [f"{p.etc}/server.yaml"] + [f"{p.etc}/server-{i}.yaml" for i in range(2, len(extra) + 2)]
            run = ["#!/bin/bash", "trap 'kill 0' EXIT",
                   "room() {",
                   "  local d=5 t",
                   "  while true; do",
                   "    t=$SECONDS",
                   '    "$1" "$2"',
                   "    [ $((SECONDS - t)) -ge 60 ] && d=5",
                   '    echo "room $2 stopped, retry in ${d}s"',
                   '    sleep "$d"',
                   "    d=$((d * 2 > 60 ? 60 : d * 2))",
                   "  done",
                   "}"]
            run += [f"room {p.bin}/{self.exe} {f} &" for f in files]
            run += ["wait"]
            a.write(f"{p.etc}/run.sh", "\n".join(run) + "\n", 0o750)
        else:
            self._rm(a, f"{p.etc}/run.sh")

    MAX_EXTRA = 4

    @staticmethod
    def _rm(a, path):
        try:
            os.remove(a._l(path))
        except OSError:
            pass

    @staticmethod
    def _yaml(provider, transport, room, key, token, dns):
        q = json.dumps  # строка в двойных кавычках: безопасна и для YAML
        lines = ["mode: srv", "auth:", f"  provider: {q(provider)}"]
        if token:
            lines.append(f"  token: {q(token)}")
        lines += ["room:", f"  id: {q(room)}", "crypto:", f"  key: {q(key)}",
                  "net:", f"  transport: {q(transport)}", f"  dns: {q(dns)}"]
        return "\n".join(lines) + "\n"

    def extra_rooms(self, prm, default_key):
        """Дополнительные комнаты из строк «провайдер|транспорт|комната[|ключ]» (панель уже проверила их, здесь - второй раз)."""
        rooms = []
        for line in str(prm.get("extra_rooms") or "").splitlines():
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = [x.strip() for x in line.split("|")]
            if len(parts) not in (3, 4):
                raise ValueError("дополнительная комната: провайдер|транспорт|комната|ключ")
            provider, transport, room = parts[:3]
            key = (parts[3] if len(parts) == 4 else "").lower() or default_key
            if provider not in self.PROVIDERS or transport not in self.TRANSPORTS:
                raise ValueError("дополнительная комната: неизвестный провайдер или транспорт")
            if provider == "salutejazz":
                room = jazz_room(room)
            if not room or any(c in room for c in "\r\n"):
                raise ValueError("дополнительная комната: не указана комната")
            if not re.fullmatch(r"[0-9a-f]{64}", key):
                raise ValueError("дополнительная комната: ключ должен быть 64 hex-символа")
            rooms.append({"provider": provider, "transport": transport, "room": room, "key": key})
        if len(rooms) > self.MAX_EXTRA:
            raise ValueError(f"дополнительных комнат не больше {self.MAX_EXTRA}")
        return rooms

    def rooms_count(self, node):
        return 1 + len([l for l in str(node["params"].get("extra_rooms") or "").splitlines() if l.strip() and not l.strip().startswith("#")])

    def exec_start(self, a, node, p):
        if self.extra_rooms(node["params"], self._key(a, node, p)):
            return f"/bin/bash {p.etc}/run.sh"
        return f"{p.bin}/{self.exe} {p.etc}/server.yaml"

    def facts(self, a, node, p):
        return {"key": self._key(a, node, p)}


# ---------------------------------------------------------------- OpenFlux (выходная нода, режим l4)
class OpenFlux(Base):
    """Выходная нода OpenFlux: сама ничего не слушает, а подключается к площадке-носителю
    (документ Яндекса, Mail.ru и т. п.). Адрес документа и токен лежат в файле окружения,
    потому что символы %XX в адресе systemd принял бы за свои подстановки."""
    key, artifact, net, exe = "openflux", "openflux-server", None, "openflux"
    restart_sec = 60      # неудачный вход не должен долбить площадку (капча от этого только глубже)
    wait_after_start = 8
    TRANSPORTS = ("yandex", "vyandex", "mailru", "cupsonline", "telemost", "oneme", "avito")

    @staticmethod
    def own_rooms(prm) -> bool:
        """Нода сама создаёт комнаты и печатает их список (--share): Avito всегда, cups.online когда ссылка на комнату не задана."""
        t = prm.get("transport")
        return t == "avito" or (t == "cupsonline" and not str(prm.get("doc_url", "")).strip())

    def files(self, node, p):
        prm = node["params"]
        transport = str(prm.get("transport", "yandex"))
        if transport not in self.TRANSPORTS:
            raise ValueError("неизвестный транспорт OpenFlux")
        url = str(prm.get("doc_url", "")).strip()
        if transport != "oneme" and not self.own_rooms(prm) and not url.lower().startswith("http"):
            raise ValueError("нужен адрес документа площадки (http…)")
        if transport == "oneme" and not str(prm.get("max_token", "")).strip():
            raise ValueError("для MAX нужен токен")
        if transport == "avito" and not str(prm.get("avito_cookies", "")).strip():
            raise ValueError("для Avito нужны cookies аккаунта")
        def q(v):
            return '"' + str(v).replace("\\", "\\\\").replace('"', '\\"').replace("\n", "") + '"'
        env = (f"OPENFLUX_TRANSPORT={q(transport)}\nOPENFLUX_DOC_URL={q(url)}\nOPENFLUX_MAX_TOKEN={q(prm.get('max_token', ''))}\n"
               f"OPENFLUX_AVITO_COOKIES={q(prm.get('avito_cookies', ''))}\n")
        rooms = int(prm.get("rooms") or 0)
        if transport == "cupsonline" and self.own_rooms(prm):
            env += f"CUPS_ROOMS={rooms or 10}\n"  # комната отдаёт около 130-200 КБ/с, скорость растёт с их числом; 10 - без перегиба для площадки
        elif transport == "avito" and rooms:
            env += f"AVITO_ROOMS={rooms}\n"  # у Avito это число ПАР комнат; без значения ядро берёт 8
        return {"openflux.env": env}

    def prepare(self, a, node, p):
        a.sh(["chmod", "600", f"{p.etc}/openflux.env"])

    def validate(self, a, node, p):
        pass

    def exec_start(self, a, node, p):
        transport = node["params"].get("transport")
        tail = " --share" if self.own_rooms(node["params"]) else "" if transport == "oneme" else " --url ${OPENFLUX_DOC_URL}"  # --share печатает ссылку с комнатами
        return f"{p.bin}/{self.exe} --role=exit --mode=l4 --transport ${{OPENFLUX_TRANSPORT}}{tail}"

    def unit_lines(self, node, p):
        return [], [f"EnvironmentFile={p.etc}/openflux.env", f"Environment=HOME={p.state}"]

    def post_start(self, a, node, p):
        """Упавший вход на площадку не виден как сбой службы (Restart=always), поэтому читаем журнал."""
        _, out = a.sh(["journalctl", "-u", f"qp-node-{node['id']}", "--since", "-15s", "-o", "cat", "--no-pager"], check=False)
        closed = [x for x in out.splitlines() if "cannot open the document" in x]
        if closed:  # документ не открылся без входа в аккаунт: ссылка неверная, удалена или доступна только после входа
            raise ValueError("площадка не открывает документ анонимно (" + closed[-1].split("document:")[-1].strip()[:100] + "): проверьте, что ссылка открывается в приватном окне без входа и даёт право редактирования")
        bad = [x for x in out.splitlines() if "Failed to start transport" in x]
        if bad:
            if "captcha" in bad[-1].lower():
                raise ValueError("площадка показывает этому серверу капчу: попробуйте другой сервер или транспорт")
            raise ValueError("узел не подключился к площадке: " + bad[-1].split("Failed to start transport:")[-1].strip()[:150])

    def facts(self, a, node, p):
        """Avito и cups.online без ссылки: комнаты нода создаёт при каждом запуске и печатает в ссылке (--share); берём из журнала последнюю."""
        if not self.own_rooms(node["params"]):
            return {}
        _, out = a.sh(["journalctl", "-u", f"qp-node-{node['id']}", "-n", "600", "-o", "cat", "--no-pager"], check=False)
        links = re.findall(r"^openflux://v1/([A-Za-z0-9_-]+)\s*$", out, re.M)
        if not links:
            return {}
        try:
            body = links[-1] + "=" * (-len(links[-1]) % 4)
            doc = json.loads(zlib.decompress(base64.urlsafe_b64decode(body), -15))
            return {("avito_rooms" if node["params"].get("transport") == "avito" else "cups_rooms"): doc["transports"][0]["url"]}
        except (ValueError, KeyError, IndexError, zlib.error):
            return {}


# ---------------------------------------------------------------- TrustTunnel (сервер для людей и вход/выход каскада)
_TT_QUIC = """[listen_protocols.quic]
recv_udp_payload_size = 1350
send_udp_payload_size = 1350
initial_max_data = 104857600
initial_max_stream_data_bidi_local = 1048576
initial_max_stream_data_bidi_remote = 1048576
initial_max_stream_data_uni = 1048576
initial_max_streams_bidi = 4096
initial_max_streams_uni = 4096
max_connection_window = 25165824
max_stream_window = 16777216
disable_active_migration = true
enable_early_data = true
message_queue_capacity = 4096

"""

_TT_VPN = """# Настройки сервера TrustTunnel. Файл создаёт агент панели: ручные правки будут перезаписаны.
listen_address = "0.0.0.0:{port}"
ipv6_available = false
allow_private_network_connections = false
tls_handshake_timeout_secs = 10
client_listener_timeout_secs = 600
connection_establishment_timeout_secs = 30
tcp_connections_timeout_secs = 3600
udp_connections_timeout_secs = 300
credentials_file = "{etc}/credentials.toml"

[listen_protocols.http1]
upload_buffer_size = 32768

[listen_protocols.http2]
initial_connection_window_size = 8388608
initial_stream_window_size = 131072
max_concurrent_streams = 1000
max_frame_size = 16384
header_table_size = 65536

{quic}
[metrics]
address = "127.0.0.1:{metrics}"
request_timeout_secs = 3
per_client_metrics = true

{forward}
"""

_TT_CLIENT = """loglevel = "info"
vpn_mode = "general"
killswitch_enabled = true
killswitch_allow_ports = []
post_quantum_group_enabled = true
exclusions = []

[endpoint]
hostname = "{hostname}"
addresses = ["{address}"]
custom_sni = ""
has_ipv6 = false
username = "{username}"
password = "{password}"
client_random = ""
skip_verification = false
certificate = \"\"\"{certificate}\"\"\"
upstream_protocol = "{proto}"
anti_dpi = false
dns_upstreams = []

[listener]
[listener.socks]
address = "127.0.0.1:{socks}"
"""

_TT_CLIENT_UNIT = """[Unit]
Description=TrustTunnel cascade client (node {node})
After=network-online.target
Wants=network-online.target

[Service]
User={user}
ExecStart={exe} -c {cfg}
Restart=always
RestartSec=3
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
PrivateTmp=true
MemoryMax=200M

[Install]
WantedBy=multi-user.target
"""


class Mieru(Base):
    """Official Mieru server (mita) with optional Mieru egress cascade."""
    key, artifact, net, exe = "mieru", "mita", "udp", "mita"
    client_artifact, client_exe = "mieru", "mieru"

    def socks_port(self, node):
        return 23000 + int(node["id"]) % 20000

    def rpc_port(self, node):
        return 24000 + int(node["id"]) % 20000

    def client_unit(self, node):
        return f"qpmieruc{int(node['id'])}"

    def _put(self, a, path, text, mode=0o644):
        if a.exists(path) and a.read(path) == text:
            return False
        a.write(path, text, mode)
        return True

    def unit_lines(self, node, p):
        return [], [f"Environment=MITA_CONFIG_JSON_FILE={p.etc}/server.json", "Environment=MITA_INSECURE_UDS=1",
                    "RuntimeDirectory=mita", "RuntimeDirectoryMode=0750"]

    def files(self, node, p):
        # The real file (including users and optional egress) is written by sync_users.
        return {"server.json": json.dumps({"portBindings": [{"port": int(node["port"]), "protocol": node["params"].get("transport", "UDP")}], "users": [], "mtu": int(node["params"].get("mtu", 1280)), "dns": {"dualStack": "PREFER_IPv4"}}, separators=(",", ":"))}

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} run"

    def _client_ready(self, a, p):
        name = f"{self.client_artifact}-linux-{a.arch()}.gz"
        sha = getattr(a, "artifacts", {}).get(name)
        if not sha:
            raise ValueError(f"в панели нет файла {name}: загрузите его в «Серверные части»")
        exe, stamp = f"{p.bin}/{self.client_exe}", f"{p.bin}/{self.client_exe}.sha"
        if not (a.exists(exe) and a.exists(stamp) and a.read(stamp).strip() == sha):
            data = a.fetch(f"/api/node/v1/artifact/{name}")
            if hashlib.sha256(data).hexdigest() != sha:
                raise ValueError("контрольная сумма Mieru-клиента не совпала")
            with open(a._l(exe), "wb") as f:
                f.write(gzip.decompress(data))
            os.chmod(a._l(exe), 0o755)
            a.write(stamp, sha + "\n", 0o644)
        return exe

    def _cascade(self, a, node, p):
        c, unit = node.get("cascade"), self.client_unit(node)
        unit_file, cfg = f"/etc/systemd/system/{unit}.service", f"{p.etc}/cascade-client.json"
        if not c:
            if a.exists(unit_file):
                a.sh(["systemctl", "disable", "--now", unit], check=False)
                os.remove(a._l(unit_file)); a.sh(["systemctl", "daemon-reload"], check=False)
            return None
        exe = self._client_ready(a, p)
        payload = {"profiles": [{"profileName": "cascade", "user": {"name": c["username"], "password": c["password"]}, "servers": [{"domainName": c["host"], "portBindings": [{"port": int(c["port"]), "protocol": c.get("transport", "UDP")}]}], "mtu": int(c.get("mtu", 1280))}], "activeProfile": "cascade", "rpcPort": self.rpc_port(node), "socks5Port": self.socks_port(node), "loggingLevel": "WARN"}
        changed = self._put(a, cfg, json.dumps(payload, separators=(",", ":")), 0o640)
        user = a.node_user(node); a.sh(["chown", f"{user}:{user}", cfg], check=False)
        text = f"[Unit]\nDescription=Mieru cascade client (node {int(node['id'])})\nAfter=network-online.target\n\n[Service]\nUser={user}\nEnvironment=MIERU_CONFIG_JSON_FILE={cfg}\nExecStart={exe} run\nRestart=always\nRestartSec=3\nNoNewPrivileges=true\nProtectSystem=strict\nProtectHome=true\nPrivateTmp=true\nReadWritePaths={p.state}\n\n[Install]\nWantedBy=multi-user.target\n"
        unit_changed = self._put(a, unit_file, text, 0o644)
        if unit_changed: a.sh(["systemctl", "daemon-reload"], check=False)
        if unit_changed or a.sh(["systemctl", "is-active", unit], check=False)[1].strip() != "active":
            a.sh(["systemctl", "enable", "--now", unit], check=False)
        elif changed: a.sh(["systemctl", "restart", unit], check=False)
        return {"name": "cascade", "protocol": "SOCKS5_PROXY_PROTOCOL", "host": "127.0.0.1", "port": self.socks_port(node)}

    def sync_users(self, a, node, p, allowed, last):
        proxy = self._cascade(a, node, p)
        cfg = {"portBindings": [{"port": int(node["port"]), "protocol": node["params"].get("transport", "UDP")}], "users": [{"name": str(u["username"]), "password": str(u["cred"])} for u in allowed if re.fullmatch(r"u[0-9a-f]{12}", str(u.get("username", "")))], "mtu": int(node["params"].get("mtu", 1280)), "dns": {"dualStack": "PREFER_IPv4"}, "loggingLevel": "WARN"}
        if proxy:
            cfg["egress"] = {"proxies": [proxy], "rules": [{"ipRanges": ["*"], "domainNames": ["*"], "action": "PROXY", "proxyNames": ["cascade"]}]}
        cfg_path = f"{p.etc}/server.json"
        changed = self._put(a, cfg_path, json.dumps(cfg, separators=(",", ":")), 0o640)
        user = a.node_user(node)
        a.sh(["chown", f"{user}:{user}", cfg_path], check=False)
        if changed:
            a.sh(["systemctl", "restart", a.unit_name(node)], check=False)
        return []


class TrustTunnel(Base):
    """Сервер TrustTunnel: TCP и UDP на одном порту. Каждый допущенный человек - строка credentials.toml (логин u<12 знаков id>, пароль от панели).
    Каскад: на входе работает клиент TrustTunnel в режиме SOCKS5 (служба qpttc<id>), а сервер пересылает на него весь исходящий трафик;
    на выходе технический пользователь каскада - обычная строка credentials.toml."""
    key, artifact, net, exe = "trusttunnel", "trusttunnel-endpoint", "tcp", "trusttunnel_endpoint"
    extra_net = ("udp",)
    client_artifact, client_exe = "trusttunnel-endpoint-client", "trusttunnel_client"

    def extra_nets(self, node):
        return [] if node["params"].get("tcp_only") else ["udp"]  # без QUIC UDP-порт не занимается и не открывается

    def socks_port(self, node):
        return 20000 + int(node["id"]) % 20000

    def metrics_port(self, node):
        return 21000 + int(node["id"]) % 20000  # только 127.0.0.1: в метриках видны логины

    def client_unit(self, node):
        return f"qpttc{int(node['id'])}"

    def _cert(self, node, p):
        prm = node["params"]
        own = not (prm.get("cert_path") and prm.get("key_path"))
        return (f"{p.etc}/certs/cert.pem", f"{p.etc}/certs/key.pem", True) if own else (str(prm["cert_path"]), str(prm["key_path"]), False)

    def files(self, node, p):
        prm = node["params"]
        host = str(prm.get("hostname", "")).strip().lower()
        if not host or re.fullmatch(r"[0-9.:]+", host) or not re.fullmatch(r"[a-z0-9.-]+", host):
            raise ValueError("укажите домен узла (не IP-адрес): он нужен для сертификата и ссылки")
        cert, key, _ = self._cert(node, p)
        forward = ("[forward_protocol.socks5]\naddress = \"127.0.0.1:%d\"\nextended_auth = false" % self.socks_port(node)
                   if node.get("cascade") else "[forward_protocol]\ndirect = {}")
        quic = "" if prm.get("tcp_only") else _TT_QUIC  # только TCP (HTTP/2): UDP-порт остаётся свободным, например под AmneziaWG на том же номере
        return {"vpn.toml": _TT_VPN.format(port=int(node["port"]), etc=p.etc, forward=forward, metrics=self.metrics_port(node), quic=quic),
                "hosts.toml": '[[main_hosts]]\nhostname = "%s"\ncert_chain_path = "%s"\nprivate_key_path = "%s"\n' % (toml_str(host), toml_str(cert), toml_str(key))}

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} {p.etc}/vpn.toml {p.etc}/hosts.toml"

    def pre_install(self, a, node, p):
        if self._cert(node, p)[2] and a.sh(["sh", "-c", "command -v openssl"], check=False)[0] != 0:
            raise ValueError("на узле нет openssl: он нужен для самоподписанного сертификата (или укажите свои файлы сертификата)")

    def prepare(self, a, node, p):
        """Самоподписанный сертификат создаётся один раз для домена узла: ссылки с ним продолжают работать после переустановки."""
        cert, key, own = self._cert(node, p)
        a.mkdir(f"{p.etc}/certs", 0o755)
        if own:
            host, stamp = str(node["params"]["hostname"]).strip().lower(), f"{p.etc}/certs/host.txt"
            if a.exists(cert) and a.exists(key) and not a.exists(stamp):  # сертификат поставлен прежней настройкой: оставляем, если он выписан на этот домен
                txt = a.sh(["openssl", "x509", "-in", cert, "-noout", "-text"], check=False)[1]
                if f"DNS:{host}" in txt or f"CN = {host}" in txt or f"CN={host}" in txt:
                    a.write(stamp, host + "\n", 0o644)
            if not (a.exists(cert) and a.exists(key) and a.exists(stamp) and a.read(stamp).strip() == host):
                a.sh(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-keyout", key, "-out", cert,
                      "-days", "3650", "-subj", f"/CN={host}", "-addext", f"subjectAltName=DNS:{host}"])
                a.write(stamp, host + "\n", 0o644)
            a.sh(["chmod", "600", key])
        if not a.exists(f"{p.etc}/credentials.toml"):  # до первой выдачи пользователей сервер должен запуститься: пишем строку, под которой не войти
            a.write(f"{p.etc}/credentials.toml", self._credentials([("_unused", self._unused(node))]), 0o644)

    def _unused(self, node):
        """Постоянная строка-заглушка: серверу нужен хотя бы один логин, а войти под ней нельзя (пароль не выдаётся никому)."""
        return hashlib.sha256(f"unused:{int(node['id'])}".encode()).hexdigest()[:24]

    def _credentials(self, clients):
        return "".join('[[client]]\nusername = "%s"\npassword = "%s"\n\n' % (toml_str(u), toml_str(pw)) for u, pw in sorted(clients))

    def facts(self, a, node, p):
        cert, _, own = self._cert(node, p)
        out = {"hostname": str(node["params"].get("hostname", "")).strip().lower(), "cert_pem": a.read(cert).strip() if own and a.exists(cert) else ""}
        if node.get("cascade"):
            out.update(self._cascade_facts(a, node))
        return out

    def _put(self, a, path, text, mode=0o644):
        """Записывает файл, если он изменился. Возвращает True при изменении."""
        if a.exists(path) and a.read(path) == text:
            return False
        a.write(path, text, mode)
        return True

    def _redirect(self, a, node, on=True):
        if not node["params"].get("tcp_only"):  # без QUIC UDP не нужен, а номер публичного порта может занимать другой протокол
            udp_redirect(a, node, on)

    def sync_users(self, a, node, p, allowed, last):
        self._redirect(a, node)
        clients = [(str(u["username"]), str(u["cred"])) for u in allowed
                   if re.fullmatch(r"u[0-9a-f]{12}", str(u.get("username", ""))) and re.fullmatch(r"[0-9a-f]{16,64}", str(u.get("cred", "")))]
        text = self._credentials(clients or [("_unused", self._unused(node))])
        if self._put(a, f"{p.etc}/credentials.toml", text):
            a.sh(["systemctl", "restart", a.unit_name(node)], check=False)  # сервер читает логины при запуске
        a.wg_ready = ",".join(str(u["user_id"])[:8] for u in allowed)
        try:
            self._cascade(a, node, p)
        except Exception as exc:  # noqa: BLE001 - каскад не должен мешать выдаче логинов
            a.log("warn", f"каскад не применён: {exc}")
        return self._usage(a, node, allowed, last)

    def _usage(self, a, node, allowed, last):
        """Трафик по людям (и по техпользователю каскада): сервер сам считает байты каждого логина, агент читает его метрики на loopback.
        Возвращает [{user_id, bytes}] с прошлого раза; после перезапуска сервера счётчик начинается заново."""
        url = f"http://127.0.0.1:{self.metrics_port(node)}/metrics"
        try:
            hook = getattr(a, "http_get", None)
            text = hook(url) if hook else urllib.request.urlopen(url, timeout=3).read().decode("utf-8", "replace")
        except (OSError, ValueError):
            return []
        totals = {}
        for m in re.finditer(r'(?m)^(?:inbound|outbound)_traffic_bytes_per_user\{username="([^"]*)"\}\s+(\d+)', text):
            totals[m.group(1)] = totals.get(m.group(1), 0) + int(m.group(2))
        by_name = {str(u.get("username")): u["user_id"] for u in allowed}
        usage = []
        for name, cur in totals.items():
            if name not in by_name:
                continue
            prev = last.get(name, 0)
            delta = cur - prev if cur >= prev else cur
            last[name] = cur
            if delta > 0:
                usage.append({"user_id": by_name[name], "bytes": delta})
        return usage

    # ----- каскад
    def _client_ready(self, a, node, p, c):
        """Файл клиента берётся из панели рядом с файлом сервера; возвращает путь к исполняемому файлу."""
        name = f"{self.client_artifact}-linux-{a.arch()}.gz"
        sha = getattr(a, "artifacts", {}).get(name)
        if not sha:
            raise ValueError(f"в панели нет файла {name}: загрузите его в разделе «Серверные части»")
        exe, stamp = f"{p.bin}/{self.client_exe}", f"{p.bin}/{self.client_exe}.sha"
        if not (a.exists(exe) and a.exists(stamp) and a.read(stamp).strip() == sha):
            data = a.fetch(f"/api/node/v1/artifact/{name}")
            if hashlib.sha256(data).hexdigest() != sha:
                raise ValueError("контрольная сумма клиента каскада не совпала")
            with open(a._l(exe), "wb") as f:
                f.write(gzip.decompress(data))
            os.chmod(a._l(exe), 0o755)
            a.write(stamp, sha + "\n", 0o644)
        return exe

    def _cascade(self, a, node, p):
        c, unit = node.get("cascade"), self.client_unit(node)
        unit_file, cfg = f"/etc/systemd/system/{unit}.service", f"{p.etc}/client.toml"
        vpn = self.files(node, p)["vpn.toml"]
        restart_main = False
        if not c:  # каскад выключен или удалён: клиент снимается, сервер выходит напрямую
            if a.exists(unit_file):
                a.sh(["systemctl", "disable", "--now", unit], check=False)
                os.remove(a._l(unit_file))
                a.sh(["systemctl", "daemon-reload"], check=False)
                a.sh(["systemctl", "reset-failed", unit], check=False)
            if a.exists(cfg):
                os.remove(a._l(cfg))
        else:
            exe = self._client_ready(a, node, p, c)
            user = a.node_user(node)
            bridge_address = self._transport_bridge(a, node, c)
            address = str(bridge_address or c.get("transport_address") or f"{c['host']}:{int(c['port'])}").strip()
            text = _TT_CLIENT.format(hostname=toml_str(c["hostname"]), address=toml_str(address), username=toml_str(c["username"]),
                                     password=toml_str(c["password"]), certificate=c.get("cert", "").strip(), proto=c.get("proto", "http2"),
                                     socks=self.socks_port(node))
            changed = self._put(a, cfg, text, 0o640)
            a.sh(["chown", f"{user}:{user}", cfg], check=False)
            unit_changed = self._put(a, unit_file, _TT_CLIENT_UNIT.format(node=int(node["id"]), user=user, exe=exe, cfg=cfg), 0o644)
            if unit_changed:
                a.sh(["systemctl", "daemon-reload"], check=False)
            active = a.sh(["systemctl", "is-active", unit], check=False)[1].strip() == "active"
            if unit_changed or not active:
                a.sh(["systemctl", "enable", "--now", unit], check=False)
            elif changed:
                a.sh(["systemctl", "restart", unit], check=False)
        if self._put(a, f"{p.etc}/vpn.toml", vpn):
            restart_main = True
        if restart_main:
            a.sh(["systemctl", "restart", a.unit_name(node)], check=False)

    def _cascade_facts(self, a, node):
        unit = self.client_unit(node)
        active = a.sh(["systemctl", "is-active", unit], check=False)[1].strip() == "active"
        _, log = a.sh(["journalctl", "-u", unit, "-n", "60", "--no-pager", "-o", "cat"], check=False)
        states = re.findall(r"raise_state: \[\d+\] VPN_SS_(\w+)", log)
        c = node["cascade"]
        return {"casc_active": "1" if active else "0", "casc_state": states[-1] if states else "", "casc_exit": f"{c['host']}:{c['port']}",
                "casc_proto": c.get("proto", "http2")}

    def pre_uninstall(self, a, node, p):
        self._redirect(a, node, on=False)
        try:
            self._cascade(a, {**node, "cascade": None}, p)
        except Exception:  # noqa: BLE001 - снятие узла не должно упираться в разбор настроек
            pass


class Turnable(Freeturn):
    key, artifact, exe = "turnable", "turnable-server", "turnable"
    wait_after_start = 3

    def iface(self, node):
        return f"trwg{int(node['port'])}"

    def common_peer(self, public_key, net):
        return ""

    def sync_users(self, a, node, p, allowed, last):
        a.turnable_ready = ""
        usage = super().sync_users(a, node, p, allowed, last)
        _, out = a.sh(["wg", "show", self.iface(node), "allowed-ips"])
        actual = dict(line.split(None, 1) for line in out.splitlines() if line.strip())
        a.turnable_ready = ",".join(str(u["seq"]) for u in allowed
                                    if actual.get(u["public_key"]) == u["address"])
        return usage

    def prepare_transport(self, a, node, p):
        call_id = str(node["params"].get("call_id", ""))
        if not re.fullmatch(r"[A-Za-z0-9_-]{3,256}", call_id):
            raise ValueError("Turnable: нужен ID звонка VK")
        ip = socket.gethostbyname(node["host"])
        binary = f"{p.bin}/{self.exe}"
        keys_path = f"{p.secrets}/turnable-keys.json"
        keys = json.loads(self._key(a, keys_path, [binary, "config", "keygen", "--json"]))
        user_path = f"{p.secrets}/turnable-user"
        if not a.exists(user_path):
            a.write(user_path, str(uuid.uuid4()) + "\n", 0o600)
        user = a.read(user_path).strip()
        _, wg_port = self.addr(node)
        cfg = {
            "servers": {"main": {
                "type": "relay", "platform_id": "vk.com", "call_id": call_id,
                "pub_key": keys["pub_key"], "priv_key": keys["priv_key"], "proto": "dtls",
                "listen_addr": f"0.0.0.0:{int(node['port'])}", "public_ip": ip,
                "cloak": "none", "provider": "local",
            }},
            "providers": {"local": {
                "type": "raw", "routes": [{"id": "wireguard", "name": "WireGuard",
                                          "address": "127.0.0.1", "port": wg_port, "socket": "udp",
                                          "transport": "mpath", "encryption": "handshake"}],
                "users": [{"uuid": user, "allowed_routes": ["wireguard"], "type": "relay", "peers": 5}],
            }},
        }
        path = f"{p.etc}/turnable.json"
        a.write(path, json.dumps(cfg), 0o600)
        _, out = a.sh([binary, "config", "generate", "main", user, "wireguard", "-c", path])
        link = next((line.strip() for line in out.splitlines() if line.strip().startswith("turnable://")), "")
        if not link:
            raise ValueError("Turnable не выдал клиентскую ссылку")
        a.write(f"{p.secrets}/turnable.link", link + "\n", 0o600)

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} server -c {p.etc}/turnable.json"

    def post_start(self, a, node, p):
        a.sh(["systemctl", "is-active", f"qp-node-{node['id']}"])

    def facts(self, a, node, p):
        server = a.read(f"{p.secrets}/wg_server.key").strip()
        _, public = a.sh(["wg", "pubkey"], stdin=server)
        return {"turnable_link": a.read(f"{p.secrets}/turnable.link").strip(),
                "wg_server_pub": public.strip(), "turnable_ready": getattr(a, "turnable_ready", "")}


class Naive(Base):
    key, artifact, net, exe = "naive", "naive-server", "tcp", "sing-box"
    wait_after_start = 2

    def cert_dir(self, node):
        host = node["host"]
        if not re.fullmatch(r"[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+", host):
            raise ValueError("NaiveProxy: нужен домен с сертификатом Let's Encrypt")
        return f"/etc/letsencrypt/live/{host}"

    def config(self, a, node, p, users):
        socks_port = int(node["params"].get("socks_port") or 0)
        if not 1 <= socks_port <= 65535 or socks_port == int(node["port"]):
            raise ValueError("NaiveProxy: нужен отдельный порт локального SOCKS5")
        path = f"{p.etc}/naive.json"
        login = [{"username": u["user_id"], "password": u["cred"]} for u in users]
        if not login:
            login = [{"username": "disabled", "password": secrets.token_urlsafe(32)}]
            if a.exists(path):
                previous = json.loads(a.read(path))["inbounds"][0]["users"]
                if len(previous) == 1 and previous[0]["username"] == "disabled":
                    login = previous
        cred = f"/run/credentials/qp-node-{int(node['id'])}.service"
        cfg = {
            "inbounds": [{"type": "naive", "listen": "0.0.0.0", "listen_port": int(node["port"]),
                          "network": "tcp", "users": login, "tls": {"enabled": True,
                          "certificate_path": f"{cred}/naive-cert", "key_path": f"{cred}/naive-key"}}],
            "outbounds": [{"type": "socks", "tag": "cascade", "server": "127.0.0.1", "server_port": socks_port}],
            "route": {"final": "cascade"},
        }
        value = json.dumps(cfg, sort_keys=True)
        if a.exists(path) and a.read(path) == value:
            return False
        cert = self.cert_dir(node)
        cfg["inbounds"][0]["tls"].update(certificate_path=f"{cert}/fullchain.pem", key_path=f"{cert}/privkey.pem")
        a.sh([f"{p.bin}/{self.exe}", "check", "-c", "/dev/stdin"], stdin=json.dumps(cfg))
        a.write(path, value, 0o600)
        return True

    def files(self, node, p):
        return {}

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} run -c {p.etc}/naive.json"

    def unit_lines(self, node, p):
        cert = self.cert_dir(node)
        return [], [f"LoadCredential=naive-cert:{cert}/fullchain.pem", f"LoadCredential=naive-key:{cert}/privkey.pem"]

    def post_start(self, a, node, p):
        a.sh(["systemctl", "is-active", a.unit_name(node)])

    def sync_users(self, a, node, p, allowed, last):
        if self.config(a, node, p, allowed):
            user = a.node_user(node)
            a.sh(["chown", f"{user}:{user}", f"{p.etc}/naive.json"])
            a.sh(["systemctl", "restart", a.unit_name(node)])
        return []

    def renewal_hook(self, node):
        return f"/etc/letsencrypt/renewal-hooks/deploy/qp-naive-{int(node['id'])}"

    def prepare(self, a, node, p):
        self.config(a, node, p, [])
        cert = self.cert_dir(node)
        unit = a.unit_name(node)
        a.write(self.renewal_hook(node), "#!/bin/sh\n"
                f'[ "$RENEWED_LINEAGE" != "{cert}" ] || systemctl try-restart {unit}\n', 0o755)

    def pre_uninstall(self, a, node, p):
        hook = self.renewal_hook(node)
        if a.exists(hook):
            os.unlink(a._l(hook))


def _uuid5(x):
    return str(uuid.uuid5(uuid.NAMESPACE_URL, f"yptun:{x}"))


class Xray(Base):
    """VLESS-сервер на Xray-core: TCP/WS/gRPC/HTTPUpgrade/xHTTP + REALITY/TLS/none, клиенты — пользователи панели."""

    key, artifact, net, exe = "vless", "xray-server", "tcp", "xray"
    wait_after_start = 2

    def _reality(self, a, node, p):
        path = f"{p.secrets}/reality.json"
        if a.exists(path):
            return json.loads(a.read(path))
        rc, out = a.sh([f"{p.bin}/{self.exe}", "x25519"], check=False)
        priv = pub = ""
        for line in out.splitlines():
            if "PrivateKey" in line:
                priv = line.split(":", 1)[-1].strip()
            elif "PublicKey" in line:
                # Xray 26 prints "Password (PublicKey): <key>" instead of "PublicKey: <key>".
                pub = line.split(":", 1)[-1].strip()
        if not priv or not pub:
            raise ValueError("xray x25519 не выдал ключевую пару")
        data = {"private": priv, "public": pub, "sid": uuid.uuid4().hex[:16]}
        a.write(path, json.dumps(data), 0o600)
        return data

    def facts(self, a, node, p):
        try:
            r = json.loads(a.read(f"{p.secrets}/reality.json"))
            sni = str((node.get("params") or {}).get("sni") or "www.microsoft.com")
            return {"pbk": r["public"], "sid": r["sid"], "sni": sni}
        except Exception:
            return {}

    def config(self, a, node, p, users):
        par = node["params"]
        r = self._reality(a, node, p)
        sid = str(par.get("sid") or r["sid"])
        sni = str(par.get("sni") or "www.microsoft.com")
        net = str(par.get("type") or "tcp")
        sec = str(par.get("security") or "reality")
        fp = str(par.get("fp") or "chrome")
        flow = str(par.get("flow") or "")
        shared_uuid = str(par.get("uuid") or "").strip()
        if shared_uuid:
            clients = [{"id": shared_uuid, "email": "shared"}]
        else:
            clients = [{"id": _uuid5(u["user_id"]), "email": str(u["user_id"])} for u in users]
        if not clients:
            clients = [{"id": _uuid5(0), "email": "disabled"}]
        if flow:
            for c in clients:
                c["flow"] = flow
        elif sec == "reality" and net == "tcp":
            for c in clients:
                c["flow"] = "xtls-rprx-vision"
        ss = {"network": net, "security": sec, "fingerprint": fp}
        if sec == "reality":
            ss["realitySettings"] = {
                "dest": f"{sni}:443",
                "serverNames": [sni],
                "privateKey": r["private"],
                "shortIds": [sid],
            }
        elif sec == "tls":
            host = par.get("host") or node["host"]
            le = f"/etc/letsencrypt/live/{host}"
            if a.sh(["test", "-f", le + "/fullchain.pem"], check=False)[0] == 0:
                cert, key = le + "/fullchain.pem", le + "/privkey.pem"
            else:
                cert, key = f"{p.state}/tls.crt", f"{p.state}/tls.key"
                if not a.exists(cert):
                    a.sh(["openssl", "req", "-x509", "-nodes", "-days", "3650", "-newkey", "rsa:2048",
                          "-keyout", key, "-out", cert, "-subj", f"/CN={host}"], check=True)
            ss["tlsSettings"] = {"serverName": sni, "certificates": [{"certificatePath": cert, "keyPath": key}]}
        if net == "ws":
            ss["wsSettings"] = {"path": str(par.get("path") or "/"), "host": str(par.get("host") or "")}
        elif net == "httpupgrade":
            ss["httpupgradeSettings"] = {"path": str(par.get("path") or "/"), "host": str(par.get("host") or "")}
        elif net == "grpc":
            ss["grpcSettings"] = {"serviceName": str(par.get("service_name") or "")}
        elif net in ("xhttp", "splithttp"):
            ss["xhttpSettings"] = {
                "path": str(par.get("path") or "/"),
                "host": str(par.get("host") or ""),
                "mode": str(par.get("xhttp_mode") or "auto"),
            }
        cfg = {
            "log": {"level": "warning"},
            "inbounds": [{
                "port": int(node["port"]),
                "protocol": "vless",
                "settings": {"clients": clients, "decryption": "none"},
                "streamSettings": ss,
            }],
            "outbounds": [{"protocol": "freedom", "tag": "direct"}],
        }
        path = f"{p.etc}/xray.json"
        value = json.dumps(cfg, sort_keys=True)
        if a.exists(path) and a.read(path) == value:
            return False
        # Write config to disk first: xray does not read /dev/stdin reliably.
        a.write(path, value, 0o600)
        a.sh([f"{p.bin}/{self.exe}", "run", "-test", "-c", path])
        return True

    def files(self, node, p):
        return {}

    def exec_start(self, a, node, p):
        return f"{p.bin}/{self.exe} run -c {p.etc}/xray.json"

    def prepare(self, a, node, p):
        self.config(a, node, p, [])

    def sync_users(self, a, node, p, allowed, last):
        if self.config(a, node, p, allowed):
            user = a.node_user(node)
            a.sh(["chown", f"{user}:{user}", f"{p.etc}/xray.json"])
            a.sh(["systemctl", "restart", a.unit_name(node)])
        return []

    def renewal_hook(self, node):
        return None


RECIPES = {r.key: r for r in (Snolc(), MasterDns(), Freeturn(), AmneziaWG(), VkTurn(), QWdtt(), OlcRtc(), OpenFlux(), Mieru(), TrustTunnel(), Turnable(), Naive(), Xray())}
