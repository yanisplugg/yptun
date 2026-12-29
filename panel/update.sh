#!/bin/bash
set -euo pipefail

# One-command updater for standalone YPtun Panel (no git required).
# Usage: sudo bash update.sh [release|beta|main|<tag-or-branch>]
# Environment overrides:
#   PANEL_REPO=yanisplugg/yptun
#   PANEL_NAME=yptun-panel-standalone
#   PANEL_PORT=8081
#   PANEL_BIND=127.0.0.1

[[ $EUID == 0 ]] || { echo "Запустите через sudo: sudo bash update.sh [release|beta|main|<tag>]" >&2; exit 1; }
command -v docker >/dev/null || { echo "Docker не найден. Сначала установите панель через install.sh." >&2; exit 1; }
command -v curl >/dev/null || { echo "Не найден curl. Установите: sudo apt-get install -y curl" >&2; exit 1; }
command -v tar >/dev/null || { echo "Не найден tar." >&2; exit 1; }

repo=${PANEL_REPO:-yanisplugg/yptun}
name=${PANEL_NAME:-yptun-panel-standalone}
state=/var/lib/yptun-panel-standalone
config=/etc/yptun-panel-standalone
channel=${1:-release}

if [[ ! -f "$config/panel.env" ]]; then
  echo "Не найден $config/panel.env. Сначала установите панель через install.sh." >&2
  exit 1
fi

# Resolve ref (release -> latest GitHub release tag, beta -> Beta branch, main -> main branch).
resolve_ref() {
  local ch="$1"
  case "${ch,,}" in
    release|stable|latest)
      local tag
      tag=$(curl -fsSL -H "Accept: application/vnd.github+json" -H "User-Agent: YPtun-Panel-Updater" \
        "https://api.github.com/repos/${repo}/releases/latest" 2>/dev/null \
        | sed -n 's/.*"tag_name":[[:space:]]*"\([^"]*\)".*/\1/p' | head -n1 || true)
      if [[ -z "$tag" ]]; then
        # Fallback to releases.atom when GitHub API is rate-limited.
        tag=$(curl -fsSL -H "User-Agent: YPtun-Panel-Updater" \
          "https://github.com/${repo}/releases.atom" 2>/dev/null \
          | sed -n 's|.*<id>tag:github\.com,2008:Repository/[0-9]*/\([^<]*\)</id>.*|\1|p' | head -n1 || true)
      fi
      if [[ -n "$tag" ]]; then
        echo "$tag"
      else
        echo "main"
      fi
      ;;
    beta)
      echo "Beta"
      ;;
    main)
      echo "main"
      ;;
    *)
      if [[ ! "$ch" =~ ^[A-Za-z0-9._/\-]+$ ]]; then
        echo "Некорректное имя ветки или тега: $ch" >&2
        exit 1
      fi
      echo "$ch"
      ;;
  esac
}

ref=$(resolve_ref "$channel")
cur_version=$(docker exec "$name" cat /srv/VERSION 2>/dev/null || echo "неизвестна")
echo "Текущая версия панели: ${cur_version}"
echo "Канал: ${channel} -> ref: ${ref} (${repo})"

# Detect current bind/port from the running container unless overridden via env.
detected=$(docker inspect -f '{{range $p, $conf := .HostConfig.PortBindings}}{{if eq $p "8081/tcp"}}{{(index $conf 0).HostIp}}:{{(index $conf 0).HostPort}}{{end}}{{end}}' "$name" 2>/dev/null || true)
bind=${PANEL_BIND:-${detected%%:*}}
port=${PANEL_PORT:-${detected##*:}}
bind=${bind:-127.0.0.1}
port=${port:-8081}
if [[ "$bind" != "127.0.0.1" && "$bind" != "0.0.0.0" ]]; then
  bind=127.0.0.1
fi
if [[ ! "$port" =~ ^[0-9]{1,5}$ ]] || (( port < 1 || port > 65535 )); then
  port=8081
fi

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

tar_url="https://codeload.github.com/${repo}/tar.gz/${ref}"
echo "Скачиваю ${tar_url} ..."
curl -fsSL "$tar_url" -o "$work/src.tar.gz"
tar -xzf "$work/src.tar.gz" -C "$work"

src_panel=$(find "$work" -mindepth 2 -maxdepth 2 -type d -name panel | head -n1 || true)
if [[ -z "$src_panel" || ! -f "$src_panel/Dockerfile" ]]; then
  echo "В архиве (${ref}) не найден каталог panel/ с Dockerfile." >&2
  exit 1
fi
new_version=$(cat "$src_panel/VERSION" 2>/dev/null || echo "неизвестна")
echo "Найдена версия: ${new_version}"

# Backup SQLite database before recreating the container.
if [[ -f "$state/panel.db" ]]; then
  bak="$state/panel.db.bak-$(date +%Y%m%d-%H%M%S)"
  cp -a "$state/panel.db" "$bak"
  echo "Резервная копия БД: ${bak}"
fi

# Preserve previous image for automatic rollback on healthcheck failure.
had_prev=false
if docker image inspect "$name:local" >/dev/null 2>&1; then
  docker tag "$name:local" "$name:prev"
  had_prev=true
fi

echo "Собираю образ ${name}:local ..."
docker build -t "$name:local" "$src_panel"

start_container() {
  docker rm -f "$name" >/dev/null 2>&1 || true
  docker run -d --name "$name" --restart unless-stopped \
    --env-file "$config/panel.env" -v "$state:/data" \
    -p "${bind}:${port}:8081" "$name:local" >/dev/null
}

wait_health() {
  for ((i=0;i<30;i++)); do
    if docker exec "$name" python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8081/api/v1/health',timeout=2).close()" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

echo "Перезапускаю контейнер ${name} (${bind}:${port}) ..."
start_container

if wait_health; then
  echo "Готово! Панель обновлена: ${cur_version} -> ${new_version} (${bind}:${port}/admin/)."
else
  echo "ОШИБКА: новая версия не прошла проверку /api/v1/health." >&2
  if [[ "$had_prev" == true ]]; then
    echo "Откатываюсь на предыдущий образ ${name}:prev ..." >&2
    docker tag "$name:prev" "$name:local"
    start_container
    if wait_health; then
      echo "Откат выполнен успешно. Панель снова работает (${cur_version})." >&2
    else
      echo "Откат также не прошёл проверку. См. sudo docker logs ${name}" >&2
    fi
  fi
  exit 1
fi
