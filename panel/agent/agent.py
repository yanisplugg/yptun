"""Агент узла QuofortpostProtocols.

Раз в INTERVAL секунд спрашивает у панели состояние узла и:
  - записывает версию настроек и список допустимых пользователей в STATE_FILE;
  - выполняет команду панели (install / start / stop / restart) по фиксированному рецепту;
  - при смене версии настроек переписывает конфигурацию службы и перезапускает её;
  - отвечает панели: применённая версия, состояние службы, ключи, ошибки.
Работает от root как служба systemd (ставится скриптом install.sh), только стандартная библиотека.
"""
import gzip
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import tarfile
import time
import urllib.request

try:
    from recipes import RECIPES, Paths
except ImportError:  # запуск как пакета из тестов
    from .recipes import RECIPES, Paths

VERSION = "39"
GENERIC = ("drop", "update_agent", "uninstall_unit")  # команды, которые агент выполняет на любом узле
BASE = "/opt/qp-node"
SERVICE_USER = "qpnode"


class AgentError(Exception):
    pass


class Agent:
    def __init__(self, get, post, fetch, sh=None, root="", state_file="/var/lib/qp-agent/state.json", local_file="/var/lib/qp-agent/local.json"):
        self.get, self.post, self.fetch = get, post, fetch
        self.sh = sh or self._sh
        self.root = root  # приставка к путям: нужна только тестам
        self.state_file, self.local_file = state_file, local_file
        self.logs = []

    # ---------- ввод-вывод
    def _sh(self, argv, check=True, stdin=None):
        try:
            res = subprocess.run(argv, capture_output=True, text=True, input=stdin)
        except FileNotFoundError:  # программы нет на узле (например, ufw)
            if check:
                raise AgentError(f"на узле нет программы {argv[0]}")
            return 127, ""
        if check and res.returncode:
            raise AgentError(f"{' '.join(argv[:3])}: {(res.stderr or res.stdout).strip()[:300]}")
        out = res.stdout or ""
        if res.returncode:  # сообщения об ошибках; при успехе stderr (журнал программы) в результат не попадает
            out += res.stderr or ""
        return res.returncode, out

    def _l(self, path):
        return self.root + path

    def exists(self, path):
        return os.path.exists(self._l(path))

    def read(self, path):
        with open(self._l(path), encoding="utf-8") as f:
            return f.read()

    def mkdir(self, path, mode=0o755):
        os.makedirs(self._l(path), exist_ok=True)
        os.chmod(self._l(path), mode)

    def write(self, path, text, mode=0o644):
        full = self._l(path)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        tmp = full + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            f.write(text)
        os.chmod(tmp, mode)
        os.replace(tmp, full)

    def log(self, level, msg):
        self.logs.append({"level": level, "message": msg})

    def local(self):
        try:
            return json.load(open(self._l(self.local_file), encoding="utf-8"))
        except (OSError, ValueError):
            return {"version": 0, "done_seq": 0, "installed": False}

    def save_local(self, data):
        self.write(self.local_file, json.dumps(data), 0o600)

    # ---------- службы
    def unit_name(self, node):
        return f"qp-node-{node['id']}"

    def service_state(self, node):
        _, out = self.sh(["systemctl", "is-active", self.unit_name(node)], check=False)
        word = out.strip().splitlines()[0] if out.strip() else ""
        return {"active": "running", "inactive": "stopped", "failed": "failed"}.get(word, "stopped" if word else "unknown")

    def paths(self, node):
        base = f"{BASE}/{node['id']}"
        return Paths(base, f"{base}/bin", f"{base}/etc", f"{base}/state", f"{base}/secrets")

    # ---------- установка
    def arch(self):
        m = platform.machine().lower()
        return {"x86_64": "amd64", "amd64": "amd64", "aarch64": "arm64", "arm64": "arm64"}.get(m, m)

    def install(self, st, rec):
        node, p = st["node"], self.paths(st["node"])
        name = f"{rec.artifact}-linux-{self.arch()}.gz"
        sha = st["artifacts"].get(name)
        if not sha:
            raise AgentError(f"в панели нет файла {name}: загрузите его в разделе «Серверные части»")
        net = rec.net
        # 1. каталоги (свой пользователь узла создаётся в write_unit)
        for d in (p.bin, p.etc, p.state, f"{p.etc}/modules", p.secrets):
            os.makedirs(self._l(d), exist_ok=True)
        # 2. файл серверной части: скачать, сверить контрольную сумму, распаковать
        exe_path = f"{p.bin}/{rec.exe}"
        stamp = self._l(exe_path + ".sha")
        if not (self.exists(exe_path) and self.exists(exe_path + ".sha") and open(stamp).read() == sha):
            data = self.fetch(f"/api/node/v1/artifact/{name}")
            if hashlib.sha256(data).hexdigest() != sha:
                raise AgentError("контрольная сумма файла не совпала, установка остановлена")
            self.sh(["systemctl", "stop", self.unit_name(node)], check=False)
            with open(self._l(exe_path), "wb") as f:
                f.write(gzip.decompress(data))
            os.chmod(self._l(exe_path), 0o755)
            open(stamp, "w").write(sha)
            self.log("info", f"файл {name} установлен")
        # 3. порт не должен быть занят чужой службой; недостающие пакеты
        for n_ in ([net] if net else []) + rec.extra_nets(node):  # у некоторых протоколов TCP и UDP на одном порту
            self.check_port(node, n_)
        rec.pre_install(self, node, p)
        # 4. ключи, конфигурация, проверка
        self.configure(st, rec, p)
        # 5. служба systemd
        self.write_unit(st, rec, p)
        self.sh(["systemctl", "daemon-reload"])
        self.sh(["systemctl", "enable", self.unit_name(node)])
        for n_ in ([net] if net else []) + rec.extra_nets(node):
            self.open_firewall(node["port"], n_)
        self.sh(["chmod", "700", p.secrets], check=False) if self.exists(p.secrets) else None
        self.sh(["systemctl", "restart" if st["desired"] == "running" else "stop", self.unit_name(node)], check=False)
        if st["desired"] == "running" and rec.wait_after_start:
            time.sleep(rec.wait_after_start)
            rec.post_start(self, node, p)
        self.log("info", "узел установлен" + (f", порт {node['port']}/{net}" if net else ""))

    def reapply(self, st, rec):
        """Записать конфигурацию узла и его unit заново (без перезапуска)."""
        p = self.paths(st["node"])
        self.configure(st, rec, p)
        self.write_unit(st, rec, p)
        self.sh(["systemctl", "daemon-reload"])

    def unit_text(self, node):
        path = f"/etc/systemd/system/{self.unit_name(node)}.service"
        return self.read(path) if self.exists(path) else ""

    def configure(self, st, rec, p):
        node = st["node"]
        for rel, text in rec.files(node, p).items():
            self.write(f"{p.etc}/{rel}", text, 0o644)
        rec.prepare(self, node, p)
        rec.validate(self, node, p)

    def node_user(self, node):
        return f"{SERVICE_USER}{int(node['id'])}"

    def own(self, node, p, rec):
        """Свой системный пользователь на каждый узел: протоколы не читают файлы друг друга и не видят чужие процессы."""
        if rec.privileged:  # узел сам настраивает сеть и работает от root: каталог закрываем целиком
            self.sh(["chmod", "700", p.base])
            return
        user = self.node_user(node)
        self.sh(["id", user], check=False)[0] == 0 or self.sh(
            ["useradd", "--system", "--no-create-home", "--shell", "/usr/sbin/nologin", user])
        for d in (p.state, p.etc):
            self.sh(["chown", "-R", f"{user}:{user}", d])
        self.sh(["chown", f"root:{user}", p.base])
        self.sh(["chmod", "750", p.base])  # в каталог узла заходит только его группа

    def write_unit(self, st, rec, p):
        node = st["node"]
        self.own(node, p, rec)
        mem = int(node["params"].get("mem_mb", 256)) * (rec.rooms_count(node) if hasattr(rec, "rooms_count") else 1)  # olcRTC: процесс на комнату
        extra_unit, extra_service = rec.unit_lines(node, p)
        if rec.privileged:  # свой tun/NAT: root, сетевые права и /dev/net/tun; остальное закрыто как у всех
            who = ("User=root\n", "AmbientCapabilities=CAP_NET_ADMIN CAP_NET_RAW CAP_NET_BIND_SERVICE\n"
                   "CapabilityBoundingSet=CAP_NET_ADMIN CAP_NET_RAW CAP_NET_BIND_SERVICE\n"
                   "DeviceAllow=/dev/net/tun rw\nDeviceAllow=char-misc rw\nPrivateDevices=false\nProtectKernelTunables=false\n"
                   "ProtectKernelModules=true\nRestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX AF_NETLINK AF_PACKET\n")
        else:
            who = (f"User={self.node_user(node)}\n", "AmbientCapabilities=CAP_NET_BIND_SERVICE\nCapabilityBoundingSet=CAP_NET_BIND_SERVICE\n"
                   "PrivateDevices=true\nProtectKernelTunables=true\nProtectKernelModules=true\n"
                   "RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX AF_NETLINK\n")
        unit = (
            "[Unit]\n"
            f"Description=QuofortpostProtocols node {node['name']} ({node['protocol']})\n"
            "After=network-online.target\nWants=network-online.target\n"
            + "".join(x + "\n" for x in extra_unit) + "\n"
            "[Service]\n"
            + who[0] +
            f"ExecStart={rec.exec_start(self, node, p)}\n"
            + "".join(x + "\n" for x in extra_service) +
            f"Restart=always\nRestartSec={rec.restart_sec}\nLimitNOFILE=65536\n"
            f"MemoryMax={max(64, mem)}M\nIPAccounting=yes\n"
            + who[1] +
            f"NoNewPrivileges=true\nProtectSystem=strict\nProtectHome=true\nPrivateTmp=true\nReadWritePaths={p.state}\n"
            "ProtectProc=invisible\nProcSubset=pid\nProtectControlGroups=true\nRestrictSUIDSGID=true\n"
            "LockPersonality=true\nRestrictNamespaces=true\n\n"
            "[Install]\nWantedBy=multi-user.target\n")
        self.write(f"/etc/systemd/system/{self.unit_name(node)}.service", unit, 0o600)  # в строке запуска может быть ключ

    def check_port(self, node, net):
        flag = "-ltnH" if net == "tcp" else "-lunH"
        _, out = self.sh(["ss", flag, f"sport = :{int(node['port'])}"], check=False)
        if out.strip() and self.service_state(node) != "running":
            raise AgentError(f"порт {node['port']}/{net} уже занят другой службой, выберите другой порт")

    def open_firewall(self, port, net):
        rc, out = self.sh(["ufw", "status"], check=False)
        if rc == 0 and "Status: active" in out:
            self.sh(["ufw", "allow", f"{int(port)}/{net}", "comment", "qp-node"], check=False)
            self.log("info", f"ufw: открыт порт {port}/{net}")


    # ---------- показатели сервера (только чтение /proc и systemctl show)
    def _proc(self, path):
        try:
            with open(path, encoding="utf-8") as f:
                return f.read()
        except OSError:
            return ""

    def tt_cascade(self):
        """Каскад TrustTunnel: служба tt-cascade (клиент) гонит исходящий трафик входа на другой сервер. Возвращает None, если её нет."""
        _, text = self.sh(["systemctl", "show", "tt-cascade", "-p", "LoadState", "-p", "ActiveState", "-p", "WorkingDirectory"], check=False)
        kv = dict(l.split("=", 1) for l in text.splitlines() if "=" in l)
        if kv.get("LoadState") != "loaded":
            return None
        info = {"active": kv.get("ActiveState") == "active", "state": ""}
        try:  # из конфига берём только адрес выхода и протокол, учётных данных не читаем
            cfg = self.read(f"{kv.get('WorkingDirectory') or '/opt/tt-cascade/client'}/client.toml")
            for key, pat in (("exit", r'(?m)^addresses\s*=\s*\["([^"]+)"'), ("proto", r'(?m)^upstream_protocol\s*=\s*"(\w+)"')):
                m = re.search(pat, cfg)
                if m:
                    info[key] = m.group(1)
        except OSError:
            pass
        _, log = self.sh(["journalctl", "-u", "tt-cascade", "-n", "60", "--no-pager", "-o", "cat"], check=False)
        states = re.findall(r"raise_state: \[\d+\] VPN_SS_(\w+)", log)
        info["state"] = states[-1] if states else ""
        return info

    def stats(self, node):
        """Снимок состояния сервера для панели. Любой недоступный показатель просто пропускается."""
        out, now = {}, time.time()
        try:
            cpu = [int(x) for x in self._proc("/proc/stat").splitlines()[0].split()[1:]]
            idle, total = cpu[3] + cpu[4], sum(cpu)
            prev = getattr(self, "_cpu", None)
            if prev and total > prev[1]:
                out["cpu"] = round(100 * (1 - (idle - prev[0]) / (total - prev[1])), 1)
            self._cpu = (idle, total)
            out["cores"] = os.cpu_count() or 1
        except (ValueError, IndexError):
            pass
        try:
            mem = {l.split(":")[0]: int(l.split()[1]) * 1024 for l in self._proc("/proc/meminfo").splitlines() if ":" in l}
            out["mem_total"] = mem["MemTotal"]
            out["mem_used"] = mem["MemTotal"] - mem.get("MemAvailable", mem["MemFree"])
        except (KeyError, ValueError, IndexError):
            pass
        try:
            out["load1"] = float(self._proc("/proc/loadavg").split()[0])
            out["uptime"] = int(float(self._proc("/proc/uptime").split()[0]))
        except (ValueError, IndexError):
            pass
        try:
            st = os.statvfs("/")
            out["disk_total"], out["disk_used"] = st.f_blocks * st.f_frsize, (st.f_blocks - st.f_bfree) * st.f_frsize
        except (OSError, AttributeError):
            pass
        try:
            rx = tx = 0
            for line in self._proc("/proc/net/dev").splitlines()[2:]:
                name, data = line.split(":", 1)
                if name.strip() != "lo":
                    cols = data.split()
                    rx, tx = rx + int(cols[0]), tx + int(cols[8])
            prev = getattr(self, "_net", None)
            if prev and now > prev[2] and rx >= prev[0] and tx >= prev[1]:
                out["rx_bps"], out["tx_bps"] = int((rx - prev[0]) / (now - prev[2])), int((tx - prev[1]) / (now - prev[2]))
            self._net = (rx, tx, now)
            out["net_rx"], out["net_tx"] = rx, tx
        except (ValueError, IndexError):
            pass
        for line in self._proc("/etc/os-release").splitlines():
            if line.startswith("PRETTY_NAME="):
                out["os"] = line.split("=", 1)[1].strip('"')[:60]
        if node.get("protocol") == "trusttunnel":
            info = self.tt_cascade()
            if info:
                out["ttcasc"] = json.dumps(info, ensure_ascii=False)
        port = int(node.get("port") or 0)
        if port:
            ips = set()
            for flag in ("-tnH", "-unH"):
                _, text = self.sh(["ss", flag, "state", "established", f"sport = :{port}"], check=False)
                for l in text.splitlines():
                    cols = l.split()
                    if len(cols) >= 4:
                        ips.add(cols[-1].rsplit(":", 1)[0].strip("[]"))
            out["conns"], out["ips"] = len(ips), sorted(ips)[:200]
        unit = self.unit_name(node)
        _, text = self.sh(["systemctl", "show", unit, "-p", "ActiveState", "-p", "MemoryCurrent",
                           "-p", "IPIngressBytes", "-p", "IPEgressBytes", "-p", "ActiveEnterTimestampMonotonic"], check=False)
        kv = dict(l.split("=", 1) for l in text.splitlines() if "=" in l)
        if kv.get("ActiveState"):
            u = {"active": kv["ActiveState"] == "active"}
            if not (kv.get("IPIngressBytes", "").isdigit() and kv.get("IPEgressBytes", "").isdigit()):
                # учёт сетевого обмена у старых служб включаем на лету, без перезапуска
                self.sh(["systemctl", "set-property", "--runtime", unit, "IPAccounting=yes"], check=False)
            for key, name in (("MemoryCurrent", "mem"), ("IPIngressBytes", "ip_in"), ("IPEgressBytes", "ip_out")):
                if kv.get(key, "").isdigit():
                    u[name] = int(kv[key])
            if u["active"] and kv.get("ActiveEnterTimestampMonotonic", "").isdigit() and out.get("uptime"):
                u["since"] = max(0, int(out["uptime"] - int(kv["ActiveEnterTimestampMonotonic"]) / 1e6))
            out["unit"] = u
        return out

    PROTECTED = ("ssh", "sshd", "docker", "containerd", "nginx", "dbus", "cron", "rsyslog", "networking", "networkd", "network",
                 "ufw", "fail2ban", "postgres", "redis", "remnawave", "qp-agent", "systemd", "getty", "polkit", "user@")

    def run_generic(self, node, action, arg=""):
        """drop: разорвать подключения клиентов; update_agent: взять свежий код агента; uninstall_unit: удалить службу по имени."""
        if action == "uninstall_unit":
            unit = re.sub(r"\.service$", "", str(arg or "").strip())
            if not re.fullmatch(r"[A-Za-z0-9_.@-]{1,64}", unit):
                raise AgentError("недопустимое имя службы")
            if any(unit == p or unit.startswith(p + "-") or unit.startswith(p + ".") or unit.startswith(p + "@") for p in self.PROTECTED) \
                    or unit.startswith("systemd-"):
                raise AgentError(f"служба {unit} защищена: агент её не удаляет")
            rc, _ = self.sh(["systemctl", "cat", f"{unit}.service"], check=False)
            if rc != 0:
                raise AgentError(f"служба {unit} не найдена на сервере")
            self.sh(["systemctl", "stop", unit], check=False)
            self.sh(["systemctl", "disable", unit], check=False)
            unit_file = self._l(f"/etc/systemd/system/{unit}.service")
            if os.path.exists(unit_file):
                os.remove(unit_file)  # только файл службы в /etc/systemd/system; данные и пакеты не трогаем
            self.sh(["systemctl", "daemon-reload"], check=False)
            self.sh(["systemctl", "reset-failed", unit], check=False)
            self.log("info", f"служба {unit} остановлена и удалена")
            return
        if action == "drop":
            port = int(node.get("port") or 0)
            if not port:
                raise AgentError("у этого узла нет порта для сброса подключений")
            rc, _ = self.sh(["ss", "-K", "state", "established", f"sport = :{port}"], check=False)
            if rc == 127:
                raise AgentError("на узле нет программы ss")
            self.sh(["conntrack", "-D", "-p", "udp", "--dport", str(port)], check=False)
            self.log("info", f"подключения к порту {port} сброшены")
        elif action == "update_agent":
            here = os.path.dirname(os.path.abspath(__file__))
            new = {}
            for name in ("agent.py", "recipes.py"):
                data = self.fetch(f"/agent/{name}")
                compile(data, name, "exec")  # битый файл не ставим
                new[name] = data
            for name, data in new.items():
                path = os.path.join(here, name)
                if os.path.exists(path):
                    shutil.copy2(path, path + ".bak")
                with open(path + ".new", "wb") as f:
                    f.write(data)
                os.replace(path + ".new", path)
            self.log("info", "агент обновлён, перезапуск")
            self.restart_pending = True

    # ---------- удаление протокола с сервера
    def uninstall(self, st, rec):
        """Убирает с сервера всё, что создал агент для этого протокола: службу, каталог с файлами и ключами, правило ufw.
        Общие вещи (пользователь qpnode, установленные пакеты, каталог /opt/qp-node) остаются: ими могут пользоваться другие протоколы."""
        node, p = st["node"], self.paths(st["node"])
        unit = self.unit_name(node)
        self.sh(["systemctl", "stop", unit], check=False)
        self.sh(["systemctl", "disable", unit], check=False)
        rec.pre_uninstall(self, node, p)
        unit_file = self._l(f"/etc/systemd/system/{unit}.service")
        if os.path.exists(unit_file):
            os.remove(unit_file)
        self.sh(["systemctl", "daemon-reload"], check=False)
        self.sh(["systemctl", "reset-failed", unit], check=False)
        target = self._l(f"{BASE}/{int(node['id'])}")  # путь строится только из номера протокола
        if os.path.isdir(target):
            shutil.rmtree(target)
        for n_ in ([rec.net] if rec.net else []) + rec.extra_nets(node):
            self.close_firewall(node, n_)
        self.log("info", f"протокол {node['name']} удалён с сервера")

    def close_firewall(self, node, net):
        if not net:
            return
        rc, out = self.sh(["ufw", "status", "numbered"], check=False)
        if rc != 0 or "Status: active" not in out:
            return
        port = f"{int(node['port'])}/{net}"
        nums = []
        for line in out.splitlines():  # удаляем только правила, которые добавил агент (комментарий qp-node)
            m = re.match(r"\s*\[\s*(\d+)\]", line)
            if m and "qp-node" in line and port in line:
                nums.append(int(m.group(1)))
        for n in sorted(nums, reverse=True):
            self.sh(["ufw", "--force", "delete", str(n)], check=False)
        if nums:
            self.log("info", f"ufw: закрыт порт {port}")

    # ---------- один цикл
    def tick(self):
        st = self.get("/api/node/v1/state")
        self.artifacts = st.get("artifacts", {})  # имя файла серверной части -> контрольная сумма: нужно рецептам, которые скачивают второй файл
        node, loc = st["node"], self.local()
        self.write(self.state_file, json.dumps(st), 0o600)
        rec = RECIPES.get(node["protocol"]) if st.get("deploy") else None
        report = {"applied_version": node["version"], "agent_ver": VERSION}
        error = None
        gcmd = st.get("cmd")
        if gcmd and gcmd["seq"] > loc["done_seq"] and gcmd["action"] in GENERIC:
            try:
                self.run_generic(node, gcmd["action"], gcmd.get("arg", ""))
            except (AgentError, OSError, SyntaxError, ValueError) as exc:
                error = str(exc)[:300]
                self.log("error", error)
            loc["done_seq"] = gcmd["seq"]
            self.save_local(loc)
            report["done_seq"] = loc["done_seq"]
            if gcmd["action"] == "uninstall_unit" and not error:
                report["install"], report["service"] = "none", "unknown"
        try:
            report["stats"] = self.stats(node)
        except Exception as exc:  # noqa: BLE001 - показатели не должны ломать работу агента
            self.log("warn", f"показатели сервера не собраны: {exc}")
        if rec:
            cmd = st.get("cmd")
            try:
                if cmd and cmd["seq"] > loc["done_seq"]:
                    if loc["installed"] and cmd["action"] not in ("install", "uninstall") and loc["version"] != node["version"]:
                        # Команда (перезапуск и т. п.) помечает настройки применёнными, поэтому сначала записываем их:
                        # иначе сохранённые в панели изменения (комнаты, ключи) так и не доходили до узла.
                        self.reapply(st, rec)
                    self.run_command(st, rec, cmd["action"])
                    loc.update(done_seq=cmd["seq"], version=node["version"],
                               installed=(loc["installed"] or cmd["action"] == "install") and cmd["action"] != "uninstall")
                elif loc["installed"] and (loc["version"] != node["version"] or loc.get("agent_ver") != VERSION):
                    # настройки изменились (или агент обновился): переписать конфигурацию; служба перезапускается,
                    # если изменились настройки, а после обновления агента - только если изменился её unit
                    changed = loc["version"] != node["version"]
                    before = self.unit_text(node)
                    self.reapply(st, rec)
                    if st["desired"] == "running" and (changed or self.unit_text(node) != before):
                        self.sh(["systemctl", "restart", self.unit_name(node)])
                    loc["version"] = node["version"]
                    self.log("info", f"применена версия настроек {node['version']}" if changed else "агент обновлён: конфигурация узла перечитана")
                loc["agent_ver"] = VERSION
            except (AgentError, ValueError, OSError) as exc:
                error = str(exc)[:300]
                self.log("error", error)
                if cmd and cmd["seq"] > loc["done_seq"]:
                    loc["done_seq"] = cmd["seq"]  # неудачную команду не повторяем без нового нажатия
                    report["install"] = "failed"
            self.save_local(loc)
            self.wg_ready = ""
            sync = getattr(rec, "sync_users", None)
            if sync and loc["installed"] and st["desired"] == "running":
                try:  # расход по людям: счётчики сохраняются только после того, как панель приняла отчёт
                    usage = sync(self, node, self.paths(node), st.get("allowed", []), loc.setdefault("wg_peers", {}))
                    if usage:
                        report["usage"] = usage
                except Exception as exc:  # noqa: BLE001 - учёт по людям не должен ломать работу протокола
                    self.log("warn", f"учёт трафика по пользователям не выполнен: {exc}")
            if loc["installed"]:
                report["install"] = report.get("install") if error and report.get("install") else "installed"
                try:
                    report["facts"] = rec.facts(self, node, self.paths(node))
                except (OSError, ValueError):
                    pass
                report["service"] = self.service_state(node)
            if cmd and cmd["action"] == "uninstall" and not error and not loc["installed"]:
                report["install"], report["service"] = "none", "unknown"
            report["done_seq"] = loc["done_seq"]
            report["applied_version"] = loc["version"]
        report["error"] = error
        report["logs"], self.logs = self.logs, []
        self.post("/api/node/v1/report", report)
        if "usage" in report or loc.get("wg_peers"):
            self.save_local(loc)
        if getattr(self, "restart_pending", False):
            raise SystemExit(0)  # systemd (Restart=always) поднимет уже обновлённый агент
        return report

    def run_command(self, st, rec, action):
        node = st["node"]
        if action == "install":
            if (st.get("cmd") or {}).get("arg") == "binary-only":
                self.update_binary(st, rec)
            else:
                self.install(st, rec)
        elif action == "uninstall":
            self.uninstall(st, rec)
        elif action in ("start", "stop", "restart"):
            self.sh(["systemctl", action, self.unit_name(node)])
        else:
            raise AgentError(f"неизвестная команда {action}")
        self.log("info", f"команда {action} выполнена")

    def update_binary(self, st, rec):
        """Обновить только ядро; настройки, ключи и сетевые правила не переписывать."""
        node, p = st["node"], self.paths(st["node"])
        name = f"{rec.artifact}-linux-{self.arch()}.gz"
        sha = st["artifacts"].get(name)
        if not sha or st["desired"] != "running" or self.service_state(node) != "running":
            raise AgentError("обновление ядра требует работающий узел и архив панели")
        exe = self._l(f"{p.bin}/{rec.exe}")
        if not os.path.isfile(exe):
            raise AgentError("прежний бинарник не найден")
        data = self.fetch(f"/api/node/v1/artifact/{name}")
        if hashlib.sha256(data).hexdigest() != sha:
            raise AgentError("контрольная сумма архива не совпала")
        binary = gzip.decompress(data)
        machine = {"amd64": b"\x3e\x00", "arm64": b"\xb7\x00"}.get(self.arch())
        if len(binary) < 64 or binary[:6] != b"\x7fELF\x02\x01" or binary[18:20] != machine:
            raise AgentError("бинарник не соответствует архитектуре сервера")
        if hashlib.sha256(open(exe, "rb").read()).digest() == hashlib.sha256(binary).digest():
            self.log("info", "ядро уже соответствует архиву панели")
            return
        backups = self._l(f"{BASE}/backups")
        os.makedirs(backups, mode=0o700, exist_ok=True)
        os.chmod(backups, 0o700)
        backup = os.path.join(backups, f"{int(node['id'])}-{time.time_ns()}")
        os.mkdir(backup, 0o700)
        with tarfile.open(os.path.join(backup, "node.tgz"), "w:gz") as archive:
            archive.add(self._l(p.base), arcname=p.base.lstrip("/"))
            unit = f"/etc/systemd/system/{self.unit_name(node)}.service"
            if self.exists(unit):
                archive.add(self._l(unit), arcname=unit.lstrip("/"))
            if hasattr(rec, "iface"):
                wg = f"/etc/wireguard/{rec.iface(node)}.conf"
                if self.exists(wg):
                    archive.add(self._l(wg), arcname=wg.lstrip("/"))
        shutil.copy2(exe, os.path.join(backup, "previous"))
        stamp = exe + ".sha"
        old_stamp = open(stamp).read() if os.path.exists(stamp) else None
        with open(exe + ".new", "wb") as f:
            f.write(binary)
        shutil.copystat(exe, exe + ".new")
        try:
            self.sh(["systemctl", "stop", self.unit_name(node)])
            os.replace(exe + ".new", exe)
            self.sh(["systemctl", "start", self.unit_name(node)])
            time.sleep(max(3, rec.wait_after_start))
            if self.service_state(node) != "running":
                raise AgentError("новое ядро не запустилось")
            with open(stamp, "w") as f:
                f.write(sha)
        except Exception:
            self.sh(["systemctl", "stop", self.unit_name(node)], check=False)
            shutil.copy2(os.path.join(backup, "previous"), exe + ".restore")
            os.replace(exe + ".restore", exe)
            if old_stamp is not None:
                self.write(f"{p.bin}/{rec.exe}.sha", old_stamp, 0o644)
            self.sh(["systemctl", "start", self.unit_name(node)], check=False)
            raise
        self.log("info", f"ядро обновлено без изменения настроек; бэкап: {backup}")


def main():
    base, token = os.environ["PANEL_URL"].rstrip("/"), os.environ["NODE_TOKEN"]
    hdr = {"Authorization": f"Bearer {token}"}

    def call(method, path, body=None, raw=False):
        req = urllib.request.Request(base + path, method=method, headers={**hdr, "Content-Type": "application/json"},
                                     data=json.dumps(body).encode() if body is not None else None)
        with urllib.request.urlopen(req, timeout=60) as r:
            data = r.read()
        return data if raw else json.loads(data)

    agents = {}
    migrated = False
    while True:
        try:
            info = call("GET", "/api/node/v1/server")
            ids = [None] if info.get("scope") == "node" else info.get("nodes", [])  # None - прежний токен одного протокола
        except Exception as exc:  # noqa: BLE001 - панель старого образца или нет связи
            print("scope failed:", exc, flush=True)
            ids = list(agents) or [None]
        if not ids and info.get("scope") == "server":  # протоколов ещё нет: шлём только состояние сервера
            try:
                sysm = agents.setdefault("sys", Agent(lambda p: None, lambda p, b: None, lambda p: b"")).stats({"id": 0, "port": 0})
                call("POST", "/api/node/v1/server-report", {"stats": sysm, "agent_ver": VERSION})
            except Exception as exc:  # noqa: BLE001
                print("server report failed:", exc, flush=True)
        if not migrated and ids and None not in ids:
            migrated = True
            try:  # агент прежней схемы (один протокол) стал серверным: его состояние переносим, иначе готовый протокол поставился бы заново
                old = json.load(open("/var/lib/qp-agent/state.json", encoding="utf-8"))["node"]["id"]
                src, dst = "/var/lib/qp-agent/local.json", f"/var/lib/qp-agent/local-{old}.json"
                if os.path.exists(src) and not os.path.exists(dst):
                    shutil.copy2(src, dst)
            except (OSError, ValueError, KeyError):
                pass
        for nid in ids:
            if nid not in agents:
                suffix = "" if nid is None else f"-{nid}"
                q = (lambda p, n=nid: p if n is None else f"{p}{'&' if '?' in p else '?'}node={n}")
                agents[nid] = Agent(lambda p, q=q: call("GET", q(p)), lambda p, b, q=q: call("POST", q(p), b),
                                    lambda p: call("GET", p, raw=True),
                                    state_file=os.environ.get("STATE_FILE", "/var/lib/qp-agent/state.json") if nid is None else f"/var/lib/qp-agent/state{suffix}.json",
                                    local_file=os.environ.get("LOCAL_FILE", "/var/lib/qp-agent/local.json") if nid is None else f"/var/lib/qp-agent/local{suffix}.json")
            try:
                agents[nid].tick()
            except Exception as exc:  # noqa: BLE001 - агент не должен падать из-за сети
                print("tick failed:", nid, exc, flush=True)
        time.sleep(int(os.environ.get("INTERVAL", "15")))


if __name__ == "__main__":
    main()
