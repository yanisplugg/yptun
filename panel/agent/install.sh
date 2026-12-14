#!/bin/sh
# Установка агента узла QuofortpostProtocols.
# Запуск: curl -fsSL <адрес панели>/agent/install.sh | sudo PANEL_URL=<адрес панели> NODE_ID=<номер узла> NODE_TOKEN=<токен> sh
# На одном сервере можно поставить несколько узлов: у каждого свой NODE_ID, своя служба qp-agent-<номер>.
# Нужны: root, python3, curl. Скрипт ничего не удаляет: только добавляет каталоги и службу qp-agent.
set -e
: "${PANEL_URL:?не задан PANEL_URL}"
: "${NODE_TOKEN:?не задан NODE_TOKEN}"
[ "$(id -u)" = 0 ] || { echo "Запустите от root (sudo)"; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "Нужен python3"; exit 1; }
command -v curl >/dev/null 2>&1 || { echo "Нужен curl"; exit 1; }
mkdir -p /opt/qp-agent /var/lib/qp-agent /etc/qp-agent
for f in agent.py recipes.py; do
  curl -fsSL "$PANEL_URL/agent/$f" -o "/opt/qp-agent/$f.new" && mv "/opt/qp-agent/$f.new" "/opt/qp-agent/$f"
done
NAME=qp-agent
if [ -n "${NODE_ID:-}" ]; then NAME="qp-agent-$NODE_ID"; fi
SFX=""; [ -n "${NODE_ID:-}" ] && SFX="-$NODE_ID"
( umask 077
  printf 'PANEL_URL=%s\nNODE_TOKEN=%s\n' "$PANEL_URL" "$NODE_TOKEN" > "/etc/qp-agent/env$SFX"
  if [ -n "${NODE_ID:-}" ]; then printf 'STATE_FILE=/var/lib/qp-agent/state-%s.json\nLOCAL_FILE=/var/lib/qp-agent/local-%s.json\n' "$NODE_ID" "$NODE_ID" >> "/etc/qp-agent/env$SFX"; fi )
cat > "/etc/systemd/system/$NAME.service" <<UNIT
[Unit]
Description=QuofortpostProtocols node agent ($NAME)
After=network-online.target
Wants=network-online.target

[Service]
EnvironmentFile=/etc/qp-agent/env$SFX
WorkingDirectory=/opt/qp-agent
ExecStart=/usr/bin/python3 /opt/qp-agent/agent.py
Restart=always
RestartSec=10

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable "$NAME" >/dev/null 2>&1
systemctl restart "$NAME"
echo "Агент установлен и запущен. Состояние узла появится в панели через несколько секунд."
