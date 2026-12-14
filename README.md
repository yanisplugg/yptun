<div align="center">

# YPtun

### Мультипротокольный сетевой клиент · Android, Windows и Linux · iOS в бете

*VLESS · Reality · XHTTP поверх **Xray** и **sing-box**, **OpenVPN**, **Hysteria2** (QUIC), обфусцированный **AmneziaWG**, туннель через звонки **VK-TURN**, DNS-туннель **MasterDNS**, отдельный Telegram-прокси через **WARP** — и **olcRTC** — транспорт поверх сервисов видеосвязи.*

<br>

[![Последний релиз](https://img.shields.io/github/v/release/yanisplugg/yptun?style=for-the-badge&color=4c8eff&label=%D1%81%D0%BA%D0%B0%D1%87%D0%B0%D1%82%D1%8C)](https://github.com/yanisplugg/yptun/releases/latest)
[![Загрузки](https://img.shields.io/github/downloads/yanisplugg/yptun/total?style=for-the-badge&color=2ea043&label=%D0%B7%D0%B0%D0%B3%D1%80%D1%83%D0%B7%D0%BA%D0%B8)](https://github.com/yanisplugg/yptun/releases)
[![Звёзды](https://img.shields.io/github/stars/yanisplugg/yptun?style=for-the-badge&color=f0b429)](https://github.com/yanisplugg/yptun/stargazers)

💎 **Поддержать проект** — TON или USDT (сеть TON):

```
UQAPC9J9UY8oaYV4AwjEAYIIJMswo7qVzJDkf4pzY8kVtzJ-
```

🇷🇺 **Поддержать из России** — через DonationAlerts:<br>
[![DonationAlerts](https://img.shields.io/badge/DonationAlerts-%D0%BF%D0%BE%D0%B4%D0%B4%D0%B5%D1%80%D0%B6%D0%B0%D1%82%D1%8C-F57D07?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://www.donationalerts.com/r/yanisplugg)

![Платформа](https://img.shields.io/badge/%D0%BF%D0%BB%D0%B0%D1%82%D1%84%D0%BE%D1%80%D0%BC%D0%B0-Android%206.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)
![Платформа](https://img.shields.io/badge/%D0%BF%D0%BB%D0%B0%D1%82%D1%84%D0%BE%D1%80%D0%BC%D0%B0-Windows%2010%2B-0078d4?style=flat-square&logo=windows&logoColor=white)
![Платформа](https://img.shields.io/badge/%D0%BF%D0%BB%D0%B0%D1%82%D1%84%D0%BE%D1%80%D0%BC%D0%B0-Linux%20.deb-fcc624?style=flat-square&logo=linux&logoColor=black)
[![Платформа](https://img.shields.io/badge/%D0%BF%D0%BB%D0%B0%D1%82%D1%84%D0%BE%D1%80%D0%BC%D0%B0-iOS%20TestFlight-007aff?style=flat-square&logo=apple&logoColor=white)](https://testflight.apple.com/join/XqRGaz8p)
![Ядра](https://img.shields.io/badge/%D1%8F%D0%B4%D1%80%D0%B0-Xray%20%2B%20sing--box-blueviolet?style=flat-square)
![Лицензия](https://img.shields.io/badge/%D0%BB%D0%B8%D1%86%D0%B5%D0%BD%D0%B7%D0%B8%D1%8F-GPL--3.0-blue?style=flat-square)

<br>

**Русский** · [English](README.en.md) · [فارسی](README.fa.md) · [简体中文](README.zh.md)

</div>

---

## Зачем YPtun?

Большинство VPN-клиентов дают одно ядро и один способ подключения. **YPtun даёт набор инструментов.** В одном приложении сразу несколько сетевых движков: один транспорт работает нестабильно — переключился на другой и работаешь дальше.

> **Главное — универсальность.** Xray и sing-box со всеми ходовыми протоколами и транспортами, обфусцированный WireGuard через AmneziaWG, туннелирование через реальные звонки (VK-TURN и olcRTC), DNS-туннель MasterDNS, импорт чего угодно и Happ-совместимые профили маршрутизации. Если один способ подключения не подходит — рядом ещё несколько.

> Для тех, кому нужен гибкий контроль над сетевыми соединениями: свои серверы, свои подписки, своя маршрутизация.

> **Теперь и на Windows** — установщик и портативная версия одним `.exe`, x64 и нативный ARM64. То же приложение и те же движки, что на телефоне: подписки, профили маршрутизации, каскад, VK-TURN, olcRTC, MasterDNS, Trust Tunnel.

---

## Что нового в 4.0.3

| | |
|---|---|
| **MasterDNS Smart Pool (`resolvers=auto`)** | Автопоиск и пробинг DNS-резолверов, отключение батчинга ACK и адаптивный polling — ускорение DNS-туннеля в 2–3× (#97). |
| **olcRTC (Ghostlane) v0.17.0** | Добавлены провайдеры **DION** (`vp8channel`) и **Контур Толк** (`datachannel`) (#98). |
| **qWDTT 1.5.1 и free-turn-proxy 5.1.0** | Режим маскировки **«Голос + видео (unified)»**, выбор провайдера VK Teams / VK Calls (#102), гостевой VK WorkSpace и исправление `qWDTT` Raw SOCKS5 (`netstack` → `Dispatcher`). |
| **Управление сервером с клиента** | Кнопки перезагрузки, обновления/переустановки и удаления с VPS для всех 8 серверных движков (#100). |
| **iOS (TestFlight)** | Нативный `NEPacketTunnelProvider` под лимит 50 МБ Jetsam, `NWPathMonitor` + детектор сна для стабильного Wi-Fi ↔ LTE, qWDTT (`VK Teams / VK Calls`, Raw-режим), MasterDNS Smart Pool, OpenVPN, AmneziaWG 1.5/2.0 и тумблер маршрутизации пушей Apple (APNs) для сетей с белыми списками. |
| **Платформы и исправления** | Встроенный мини-браузер VK-авторизации на ПК, автоочистка удалённых приложений в Split Tunneling на Android (#99), фикс `libjpeg62-turbo` для `.deb` на Ubuntu 24.04 (#103) и санитайзер `geosite:`/`geoip:` в Xray. |

---

## Ядра, которые мы используем

| Ядро | Версия | Для чего |
|---|---|---|
| [Xray-core](https://github.com/XTLS/Xray-core) | 26.11.9 (локальные патчи) | VLESS · Reality · XHTTP |
| [sing-box](https://github.com/SagerNet/sing-box) | 1.14.4 | OpenVPN, Hysteria2, TUN, маршрутизация |
| [AmneziaWG](https://github.com/amnezia-vpn/amneziawg-go) | amneziawg-go | обфусцированный WireGuard |
| [olcRTC](https://github.com/ghostlane-project/olcrtc) | форк ghostlane | трафик поверх видеозвонков |
| [free-turn-proxy (VK-TURN)](https://github.com/samosvalishe/free-turn-proxy) | 5.1.0 | туннель через звонки VK / VK Workspace |
| [qWDTT](https://github.com/SpaceNeuroX/proxy-turn-vk-android) | 1.5.1 | вариант TURN-туннеля (VK Teams) |
| [Turnable](https://github.com/theairblow/turnable) | 0.9.0 | TURN-релей с поддержкой WireGuard |
| [MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN) | — | DNS-туннель |
| [OpenFlux](https://github.com/p1neappleXpress/OpenFlux) | 0.13.0 (4f9c786) | транспорт через Яндекс Документы / MAX |
| [TrustTunnel](https://github.com/TrustTunnel/TrustTunnelClient) | 1.1.11 | протокол Trust Tunnel |
| [csqtt](https://github.com/yanisplugg/yptun/tree/main/csqtt) | 2.5.0 (fd936ef) | третье ядро VK-TURN |
| [snolc](https://github.com/yanisplugg/yptun/tree/main/snolc) | 0.0.4 | Rust-движок |
| [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) | — | TUN → SOCKS5 (Android) |
| [tun2socks](https://github.com/xjasonlyu/tun2socks) | — | TUN → SOCKS5 (ПК) |

---

## Возможности

| | |
|---|---|
| **Несколько движков** | Xray, sing-box, AmneziaWG, VK-TURN, MasterDNS — ядро подбирается под протокол автоматически либо вручную. |
| **Протоколы** | VLESS · VMess · Trojan · Shadowsocks · OpenVPN · Hysteria2 · WireGuard / AmneziaWG |
| **Транспорты** | TCP · WS · gRPC · HTTPUpgrade · XHTTP · TLS · Reality · отпечатки uTLS |
| **MasterDNS (DNS-туннель)** | Туннель поверх DNS-запросов (MasterDnsVPN: свой ARQ-транспорт, несколько резолверов сразу, дублирование пакетов) — вариант для сетей, где доступен только DNS. Автоустановка сервера на VPS по SSH в один тап. |
| **Telegram-прокси через WARP** | Лёгкий фоновый сервис: WARP-туннель + локальный SOCKS5 для Telegram, независимо от основного подключения. |
| **olcRTC** | Транспорт [olcRTC](https://github.com/ghostlane-project/olcrtc) — трафик идёт через реальные сервисы видеозвонков (Jazz, MTS Link, VK Calls, Telemost, Jitsi); трафик передаётся поверх этих сервисов. |
| **Умный импорт** | ссылки vless/vmess/trojan/ss, base64, JSON-панели, **полные сырые конфиги Xray / sing-box**, самодостаточные OpenVPN `.ovpn`, AmneziaWG `.conf`/QR, olcRTC-URI, Happ-профили, массовый импорт списка ссылок. |
| **DNS и маршруты** | Happ-совместимые профили маршрутизации (запретить/напрямую/через прокси по `geoip:`/`geosite:`/`asn:`/доменам/CIDR), per-rule правила v2rayNG-стиля, тумблер фильтрации РФ-доменов, свои DNS и fakedns. |
| **Авто-выбор сервера** | Подключение к быстрейшему живому узлу в один тап, с перебором при неудаче. |
| **HTTP-прокси** | Happ-совместимый локальный HTTP-прокси поверх активного движка. |
| **Тонкая настройка соединения** | Фрагментация TLS, мультиплексирование, обфускация AmneziaWG, отключение QUIC там, где он протекает. |
| **Без утечек** | Перехватывает и IPv4, и IPv6 — мимо туннеля ничего не уходит. |
| **Раздельный туннель** | Выбираешь, какие приложения идут через VPN. |
| **Подписки** | Автообновление (можно отключать поштучно), счётчик доступных серверов, описания серверов, трафик/остаток, группы со сворачиванием/закрепом/сортировкой по пингу, папки. |

---

## Скачать

Бери последний подписанный APK со **[страницы релизов](https://github.com/yanisplugg/yptun/releases/latest)**.

| Сборка | Кому |
|--------|------|
| **`arm64-v8a`** | Современные телефоны — бери эту, если сомневаешься |
| `armeabi-v7a` | Старые 32-битные устройства |
| `x86_64` | Эмуляторы / x86-планшеты |
| `universal` | Один файл на всё (самый большой) |

Минимум — **Android 6.0** (API 23).

### iOS (TestFlight)

Клиент для **iOS 16.0+** развивается на ветке `feat/testflight-deploy` и доступен через **[Apple TestFlight](https://testflight.apple.com/join/XqRGaz8p)**. Работает через нативный `NEPacketTunnelProvider` (Swift + Rust FFI + единый `Coreapi.xcframework`) с поддержкой Xray (VLESS / Reality / XHTTP), sing-box (OpenVPN / Hysteria2 / WireGuard / AmneziaWG 1.5–2.0), qWDTT (WireGuard и Raw, VK Teams / VK Calls), FreeTurn, Turnable, Mieru, TrustTunnel и MasterDNS. Подробности архитектуры и сборки — в [docs/ios.md](docs/ios.md).

---

## Разрешения и зачем они нужны

YPtun запрашивает только то, без чего не работает конкретная функция. Камеру, уведомления, работу без ограничений батареи и установку обновлений приложение спрашивает в тот момент, когда вы пользуетесь этой функцией, а не при установке.

### Android

| Разрешение | Зачем |
|---|---|
| **VPN** (`BIND_VPN_SERVICE`) | Системный запрос «Разрешить подключение VPN» при первом подключении. Без него приложение не может поднять туннель и пропустить через него трафик. |
| **Интернет и состояние сети** (`INTERNET`, `ACCESS_NETWORK_STATE`) | Соединение с серверами, пинг, загрузка подписок; переподключение при смене Wi-Fi ↔ мобильная сеть. |
| **Работа в фоне** (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `WAKE_LOCK`) | VPN и Telegram-прокси работают как службы с уведомлением, чтобы система не останавливала их при выключенном экране. |
| **Уведомления** (`POST_NOTIFICATIONS`, Android 13+) | Уведомление о подключении со скоростью и кнопкой отключения — Android требует его для фоновой службы. |
| **Без ограничений батареи** (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) | Только по кнопке в настройках: исключение из Doze, чтобы туннель не рвался ночью. Без вашего нажатия не запрашивается. |
| **Камера** (`CAMERA`) | Сканер QR-кодов для импорта серверов. Запрашивается при первом открытии сканера; кадры обрабатываются на телефоне и никуда не отправляются. Без камеры QR можно импортировать из файла. |
| **Список приложений** (`QUERY_ALL_PACKAGES`) | Раздельное туннелирование: показать все установленные приложения, включая системные без значка, чтобы выбрать, какие идут через VPN. Список не покидает телефон. |
| **Установка приложений** (`REQUEST_INSTALL_PACKAGES`) | Обновление из самого приложения: скачанный APK передаётся системному установщику, который всё равно спросит подтверждение. |
| **Задачи после перезагрузки** (`RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE_DATA_SYNC`) | Добавляет библиотека WorkManager, чтобы периодическая задача пережила перезагрузку. Задача одна — ежедневная отметка для подписок с Happ `providerid` (см. ниже). Своего автозапуска у YPtun нет. |
| **Перенос данных** (`org.olcbox.app.permission.MIGRATION`) | Собственное право уровня signature: переносит настройки со старой установки `org.olcbox.app` на новую `org.yptun.app`. Прочитать эти данные может только APK с той же подписью. |

### Windows

| Право | Зачем |
|---|---|
| **Администратор** (UAC) | Только для режима «Туннель»: создать сетевой адаптер (wintun) и прописать маршруты. Запрос появляется один раз при запуске, если выбран этот режим. В режиме «Прокси» права администратора не нужны. |
| **Системный прокси** | В режиме «Прокси» приложение прописывает прокси Windows для текущего пользователя и возвращает прежние настройки при отключении. Если приложение упало, оставшийся прокси убирается при следующем запуске. |
| **Список процессов** | Разделение по процессам — и поиск другого запущенного VPN-клиента, который мешает подключению. Закрыть его приложение предложит, но без вашего согласия ничего не завершает. |

### iOS

| Разрешение | Зачем |
|---|---|
| **Конфигурация VPN** (`NETunnelProviderManager`) | Системный запрос «Разрешить добавление конфигураций VPN» при первом подключении. Нужен для запуска нативного `NEPacketTunnelProvider`. |
| **App Group** (`group.org.yptun.app`) | Локальный обмен настройками, логами и статусом между основным приложением и сетевым расширением. Данные не покидают устройство. |
| **Камера** (`NSCameraUsageDescription`) | Сканер QR-кодов для импорта серверов. Запрашивается только при открытии сканера; обработка идёт локально на устройстве. |
| **Системный браузер** (`SFSafariViewController`) | Необязательный вход в сессию VK при использовании VK-TURN; приложение не использует скрытые WebView и не перехватывает пароли. |

### Куда приложение обращается, кроме ваших серверов

- **GitHub** — проверка обновлений и, по умолчанию, списки для маршрутизации (geoip/geosite, ASN).
- **`check.happ-proxy.com`** — только если в подписке есть Happ `providerid`: раз в сутки, как и Happ, приложение отправляет туда отметку с теми же данными устройства, что получает сама подписка (HWID, ОС, модель, версия приложения). Без `providerid` этого запроса нет.
- **Сервисы выбранного способа подключения** — VK (VK-TURN), Cloudflare (Telegram через WARP), сервисы звонков (olcRTC), Яндекс Документы или MAX (OpenFlux).

---

## Как это работает

```
┌──────────────┐   пакеты   ┌───────────────┐   SOCKS5   ┌────────────────────────────┐
│  Приложения  │ ─────────▶ │  Android TUN  │ ─────────▶ │     Движок (1 процесс)     │
└──────────────┘            │  (IPv4+IPv6)  │            │  ┌──────────────────────┐  │
                            └───────────────┘            │  │  Xray / sing-box     │  │
                                                         │  │  AmneziaWG / VK-TURN │  │
                                                         │  │  MasterDNS / стелс olcRTC│  │
                                                         │  └──────────────────────┘  │
                                                         └─────────────┬──────────────┘
                                                                       ▼
                                                                открытый интернет
```

Все нативные ядра собраны в **одну** `gomobile`-библиотеку (единый Go-рантайм), поэтому Xray, sing-box, AmneziaWG, VK-TURN, MasterDNS и olcRTC уживаются в одном процессе без конфликтов. Приложение поднимает `VpnService`, отдаёт пакеты в TUN и заворачивает их в выбранный движок через локальный SOCKS5.

---

## Движки — простыми словами

- **Xray / sing-box** — классические прокси-ядра: VLESS+Reality, XHTTP, WS+TLS и т.д. Ядро выбирается под транспорт автоматически.
- **AmneziaWG** — WireGuard с обфускацией: рукопожатие и пакеты отличаются от стандартного WireGuard.
- **Hysteria2** — быстрый протокол поверх QUIC с обфускацией Salamander и перескоком портов; хорошо держит скорость на нестабильных каналах.
- **VK-TURN** — поднимает локальный WireGuard и гонит его через TURN-серверы звонков VK; несколько «звонков» связываются для пропускной способности.
- **MasterDNS** — туннель поверх DNS-запросов; для сетей, где доступен только DNS.
- **olcRTC** — транспорт через сервисы видеоконференций: трафик передаётся поверх реального звонка.
- **Telegram-прокси через WARP** — отдельный фоновый прокси для Telegram поверх Cloudflare WARP.

---

## Сборка из исходников

Всё необходимое уже в репозитории (`cores`, `olcrtc`, `sing-box`, `awgproxy`, `hysteria2proxy`, `free-turn-proxy`, `masterdns`, `wdtt`, `amneziawg-go`). Понадобится:

- **JDK 17** (подойдёт встроенный в Android Studio)
- **Android SDK** (укажи `sdk.dir` в `YPtun/local.properties`) + **NDK `28.2.13676358`**
- **Go** + [`gomobile`](https://pkg.go.dev/golang.org/x/mobile/cmd/gomobile) в `PATH`

> `gomobile` вызывает `javac`, поэтому добавь `bin/` из JDK в `PATH` — не только `JAVA_HOME`.

```bash
cd YPtun
./gradlew :androidApp:assembleRelease \
  -Polcbox.version=3.6.0 -Polcbox.versionCode=381
```

APK появятся в `YPtun/androidApp/build/outputs/apk/release/`.
Хочешь только под свой телефон и быстрее — добавь `-Polcbox.android.abiFilters=arm64-v8a`.

Нативная сборка Windows использует **C# + WinUI 3 (.NET)**, а модели, импорт, генерация конфигов и
оркестрация VPN остаются в общем Rust-ядре. Нужны .NET 9 SDK, Rust, Go и MinGW-совместимый C-компилятор:

```powershell
powershell -File windowsApp/build.ps1 -Architecture x64
powershell -File windowsApp/package.ps1 -Architecture x64 -Version 4.0.0
```

Как и раньше, Windows выдаёт два EXE: установщик и один самораспаковывающийся portable. Portable
хранит всё в каталоге `Data` рядом с собой; установщик использует совместимый с прежним клиентом
`%APPDATA%\YPtun`.

Compose-модуль `YPtun/desktopApp` пока остаётся оболочкой Linux/macOS и резервным Windows-клиентом
на время достижения полного функционального паритета нативного WinUI-приложения.

<details>
<summary>Подпись своих релизных сборок (опционально, для мейнтейнеров)</summary>

<br>

По умолчанию Gradle собирает debug-подписанные APK. Если хочешь публиковать свои подписанные релизы — создай keystore и укажи его в `YPtun/keystore.properties`:

```properties
storeFile=release.keystore
storePassword=твой-пароль
keyAlias=твой-алиас
keyPassword=твой-пароль
```

Этот файл (и сам `.keystore`) — в `.gitignore` и никогда не коммитятся, живут только на твоей машине. Береги keystore: тем же ключом подписываются обновления, чтобы они ставились поверх прошлых версий.

</details>

---

## Процесс разработки

YPtun использует родной UI каждой платформы и одно сетевое ядро:

- **Android** — Kotlin + Jetpack Compose.
- **Windows** — C# + WinUI 3 (.NET), мост к `core/yptun-core` через компактный C ABI.
- **Linux/macOS** — существующий Compose Desktop остаётся рабочим до отдельных нативных оболочек.
- **Локализация** — русский, английский, فارسی и 简体中文 в одном файле строк.
- **Общая логика** — Rust (`core/yptun-core`): модели, импорт, подписки, маршрутизация и конфигурации движков.
- **Native-движки** — Go: Android получает gomobile-AAR, Windows — `yptuncore` DLL с тем же набором движков.
- **Тесты** — Kotlin/JVM и Rust (`./gradlew :sharedUI:jvmTest`, `cargo test --manifest-path core/Cargo.toml`).
- **Ветки** — стабильное в `main`, активная разработка в `Beta`, десктопная — в `pc-client-beta`; релизы тегируются `vX.Y.Z`.

Нашёл баг или хочешь фичу — открывай issue или PR, см. **[CONTRIBUTING.md](CONTRIBUTING.md)**.

---

## Структура проекта

```
YPtun/            Kotlin Multiplatform приложение — Compose UI, Android VpnService, движки
windowsApp/       Нативное Windows-приложение — C#, WinUI 3, упаковка installer/portable
core/             Общее Rust-ядро + Android/Apple/Windows FFI
cores/            Go-связка: один gomobile-AAR из sing-box + olcRTC + Xray + AmneziaWG + VK-TURN + MasterDNS
olcrtc/           olcRTC — транспорт поверх видеозвонков          (сторонний, вендорено)
sing-box/         sing-box / libbox                                (вендорено)
awgproxy/         обёртка AmneziaWG → локальный SOCKS5             (Go-модуль)
hysteria2proxy/   обёртка Hysteria2 (apernet) → локальный SOCKS5   (Go-модуль)
free-turn-proxy/  VK-TURN — туннель через звонки VK                (Go-модуль)
masterdns/        MasterDNS — туннель поверх DNS                    (клиент + сервер)
wdtt/             WDTT — вариант туннеля                           (клиент + сервер)
amneziawg-go/     реализация AmneziaWG                             (вендорено)
```

---

## Планы

- [x] Релиз на Android
- [x] Движки AmneziaWG, VK-TURN и MasterDNS
- [x] Профили маршрутизации (Happ-совместимые) + ASN
- [x] Сборка под **Windows** (x64 и ARM64)
- [x] Сборка под **Linux** (`.deb`, x64 и ARM64)
- [ ] Сборка под **iOS** — *в бете*

---

## Участие

PR и issue приветствуются. Перед началом загляни в:
- **[CONTRIBUTING.md](CONTRIBUTING.md)** — как собрать, оформить и прислать изменения
- **[CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)** — правила общения
- **[SECURITY.md](SECURITY.md)** — как сообщить об уязвимости

---

## Благодарности

На плечах гигантов:
[Xray-core](https://github.com/XTLS/Xray-core) ·
[sing-box](https://github.com/SagerNet/sing-box) ·
[olcRTC](https://github.com/ghostlane-project/olcrtc) ·
[AmneziaWG](https://github.com/amnezia-vpn/amneziawg-go) ·
[OpenFlux](https://github.com/p1neappleXpress/OpenFlux) ·
[qWDTT](https://github.com/SpaceNeuroX/proxy-turn-vk-android) ·
[MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN) ·
[free-turn-proxy](https://github.com/samosvalishe/free-turn-proxy) ·
[TrustTunnel](https://github.com/TrustTunnel/TrustTunnelClient) ·
[hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) ·
[tun2socks](https://github.com/xjasonlyu/tun2socks).

## Политика подписи кода

> [!NOTE]
> Подключение к SignPath Foundation находится в процессе финальной проверки и настройки CI; до выдачи production-сертификата Windows-сборки публикуются без Authenticode-подписи.

Бесплатная подпись кода — [SignPath.io](https://about.signpath.io), сертификат — [SignPath Foundation](https://signpath.org).
Подписываются Windows-установщик и portable, собранные в [GitHub Actions](.github/workflows/windows-desktop.yml) из этого репозитория.

- Коммиттеры и ревьюеры: [участники репозитория](https://github.com/yanisplugg/yptun/graphs/contributors)
- Утверждение подписи: [владелец репозитория](https://github.com/yanisplugg)

Конфиденциальность: приложение само не передаёт данные в другие сетевые системы, кроме тех, что выбрал пользователь (его серверы, подписки, выбранные им сервисы подключения), и проверки обновлений на GitHub. Подробности — в [политике приватности](PRIVACY.md), [архитектуре iOS](docs/ios.md) и разделе [«Разрешения и зачем они нужны»](#разрешения-и-зачем-они-нужны).

## Лицензия

[GPL-3.0](LICENSE) — приложение распространяется под GNU GPL v3.0, так как включает **sing-box** (тоже GPL-3.0): копилефт распространяется на весь продукт. Вендоренные компоненты сохраняют свои лицензии (`sing-box` — GPL-3.0, Xray — MPL-2.0, `amneziawg-go` — MIT, `olcrtc` — WTFPL, OpenFlux — GPL-3.0, qWDTT (`wdtt`) — GPL-3.0, MasterDnsVPN (`masterdns`) — MIT, `free-turn-proxy` — Happy Bunny License (MIT-подобная), Trust Tunnel — Apache-2.0, `hev-socks5-tunnel` — MIT, `tun2socks` — MIT).
