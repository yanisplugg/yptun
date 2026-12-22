#!/bin/bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
[[ $EUID == 0 ]] || { echo "Запустите sudo bash install.sh" >&2; exit 1; }
. /etc/os-release
case "$ID" in debian|ubuntu) ;; *) echo "Требуется Debian или Ubuntu" >&2; exit 1;; esac
case "$(dpkg --print-architecture)" in amd64|arm64) ;; *) echo "Требуется amd64 или arm64" >&2; exit 1;; esac
name=yptun-panel-standalone
state=/var/lib/yptun-panel-standalone
config=/etc/yptun-panel-standalone
url=${1:-http://127.0.0.1:8081}
port=${PANEL_PORT:-8081}
bind=${PANEL_BIND:-127.0.0.1}
if [[ $# -gt 1 || ! "$url" =~ ^https?://[a-zA-Z0-9.-]+(:[0-9]{1,5})?/?$ ]]; then
  echo "Укажите адрес панели, например https://panel.example.org" >&2; exit 1
fi
if [[ ! "$port" =~ ^[0-9]{1,5}$ ]] || (( port < 1 || port > 65535 )); then
  echo "Некорректный порт панели: $port" >&2; exit 1
fi
if [[ "$bind" != "127.0.0.1" && "$bind" != "0.0.0.0" ]]; then
  echo "Некорректный bind-адрес: $bind (ожидается 127.0.0.1 или 0.0.0.0)" >&2; exit 1
fi
if ! command -v docker >/dev/null; then
  apt-get update
  apt-get install -y docker.io
fi
systemctl enable --now docker
if docker container inspect "$name" >/dev/null 2>&1; then
  echo "Контейнер $name уже существует. Проверьте его через sudo docker ps -a."; exit 1
fi
docker build -t "$name:local" .
umask 077
install -d -m 700 "$config"
if [[ ! -f "$config/panel.env" ]]; then
  [[ ! -e "$state/panel.db" ]] || { echo "Восстановите panel.env из бэкапа существующей базы." >&2; exit 1; }
  tmp=$(mktemp "$config/.env.XXXXXX")
  trap 'rm -f -- "$tmp"' EXIT
  secret() { od -An -N48 -tx1 /dev/urandom | tr -d ' \n'; }
  printf 'PANEL_SECRET=%s\nPANEL_SESSION_SECRET=%s\nPANEL_PUBLIC_URL=%s\n' "$(secret)" "$(secret)" "${url%/}" > "$tmp"
  mv -- "$tmp" "$config/panel.env"
fi
install -d -m 700 "$state"
chown 10001:10001 "$state"
docker run -d --name "$name" --restart unless-stopped \
  --env-file "$config/panel.env" -v "$state:/data" \
  -p "${bind}:${port}:8081" "$name:local" >/dev/null
if [[ "$bind" == "0.0.0.0" ]]; then
  if command -v ufw >/dev/null 2>&1; then ufw allow "${port}/tcp" || true; fi
  if command -v firewall-cmd >/dev/null 2>&1; then firewall-cmd --add-port="${port}/tcp" --permanent && firewall-cmd --reload || true; fi
fi
ready=false
for ((i=0;i<30;i++)); do
  if docker exec "$name" python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8081/api/v1/health',timeout=2).close()" >/dev/null 2>&1; then ready=true; break; fi
  sleep 1
done
if [[ $ready != true ]]; then echo "Панель не прошла проверку. См. docker logs $name" >&2; exit 1; fi
echo "Панель запущена на ${bind}:${port}/admin/."
if [[ $(docker exec "$name" python -c "from app import core; print(core.connect('/data/panel.db').execute('SELECT count(*) FROM admins').fetchone()[0])") == 0 ]]; then
  if [[ -t 0 && -t 1 ]]; then
    docker exec -it "$name" python -m app.cli create-admin admin
  else
    echo "Создайте администратора: sudo docker exec -it $name python -m app.cli create-admin admin"
  fi
fi
