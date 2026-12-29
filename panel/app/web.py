"""HTTP-слой панели: три изолированные поверхности.

  /admin/*          веб-интерфейс администраторов и операторов (сессия, cookie SameSite=strict)
  /api/v1/*         сервисный API для QuoFortPost (Bearer, scope=bot)
  /api/node/v1/*    API агентов узлов (Bearer, scope=node, привязан к одному узлу)
  /sub/{token}      машиночитаемая подписка (список URI)
  /s/{token}        человекочитаемая страница подписки
Пользовательские ссылки не дают доступа ни к одной из остальных поверхностей.
"""
from __future__ import annotations

import hashlib
import logging
import hmac
import json
import os
import re
import secrets
import time
from collections import defaultdict
from pathlib import Path
from urllib.parse import urlsplit

from fastapi import Depends, FastAPI, File, Form, Header, Request, UploadFile
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, PlainTextResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles
from starlette.middleware.gzip import GZipMiddleware
from fastapi.exceptions import RequestValidationError
from fastapi.templating import Jinja2Templates
from starlette.exceptions import HTTPException as StarletteHTTPException
from starlette.middleware.sessions import SessionMiddleware

from . import artifacts_sync, core, errors, extra, panel_update, protocols, web_extra
from .core import check_password, hash_password  # noqa: F401  (hash_password нужен cli.py)

HERE = Path(__file__).parent
GIB = core.GIB
STRATEGIES = [("NO_RESET", "не сбрасывать"), ("DAY", "каждый день"), ("WEEK", "каждую неделю"),
              ("MONTH", "раз в месяц (1-го числа)"), ("MONTH_ROLLING", "раз в месяц от даты подписки")]



class CachedStatic(StaticFiles):
    """Статика с долгим кешем: адреса со ?v= меняются вместе с содержимым, шрифты не меняются."""
    async def get_response(self, path, scope):
        resp = await super().get_response(path, scope)
        if resp.status_code == 200:
            versioned = b"v=" in scope.get("query_string", b"") or path.startswith("fonts/")
            resp.headers["Cache-Control"] = "public, max-age=31536000, immutable" if versioned else "public, max-age=3600"
        return resp


def create_app(db_path: str | None = None) -> FastAPI:
    db_path = db_path or os.environ.get("PANEL_DB", "/data/panel.db")
    secret = os.environ.get("PANEL_SECRET", "dev-secret-change-me").encode()
    session_secret = os.environ.get("PANEL_SESSION_SECRET", "dev-session-change-me")
    public_url = os.environ.get("PANEL_PUBLIC_URL", "http://127.0.0.1:8081").rstrip("/")
    app = FastAPI(title="YPtun Panel", docs_url=None, redoc_url=None, openapi_url=None)
    app.add_middleware(SessionMiddleware, secret_key=session_secret, same_site="strict",
                       https_only=public_url.startswith("https"), max_age=8 * 3600)
    templates = Jinja2Templates(directory=str(HERE / "templates"))
    templates.env.filters.update(dt=extra.fmt_dt, dts=extra.fmt_dts, dm=extra.fmt_dm, d=extra.fmt_d, num=extra.fmt_num, flag=extra.flag,
                                  explain=errors.explain_agent_error, explain_hook=errors.explain_webhook)
    templates.env.globals["chart"] = extra.chart_geometry
    templates.env.filters["pport"] = extra.shown_port
    templates.env.globals["hidden_protocols"] = protocols.HIDDEN
    app.mount("/static", CachedStatic(directory=str(HERE / "static")), name="static")  # шрифт, стили и скрипт панели; секретов тут нет
    app.add_middleware(GZipMiddleware, minimum_size=700)

    @app.middleware("http")
    async def server_timing(request: Request, call_next):
        """Сколько страница делалась на сервере: видно в инструментах разработчика браузера."""
        t0 = time.perf_counter()
        resp = await call_next(request)
        resp.headers["Server-Timing"] = f"app;dur={(time.perf_counter() - t0) * 1000:.0f}"
        return resp

    @app.get("/manifest.webmanifest")
    async def manifest():
        return JSONResponse({"name": "YPtun Panel", "short_name": "Panel", "start_url": "/admin/", "scope": "/", "display": "standalone",
                             "background_color": "#000000", "theme_color": "#000000",
                             "icons": [{"src": "/static/icon-192.png", "sizes": "192x192", "type": "image/png", "purpose": "any"},
                                       {"src": "/static/icon-512.png", "sizes": "512x512", "type": "image/png", "purpose": "any"}]},
                            media_type="application/manifest+json")
    conn = core.connect(db_path)
    hits: dict[str, list[float]] = defaultdict(list)

    def db():
        return conn

    def base() -> str:
        """Адрес ссылок подписки: отдельный домен из настроек или адрес панели."""
        return extra.public_base(conn, public_url)

    panel_host = (urlsplit(public_url).hostname or "").lower()
    OPEN_PATHS = ("/s/", "/sub/", "/static/", "/favicon.ico", "/apple-touch-icon.png")

    @app.middleware("http")
    async def sub_domain_guard(request: Request, call_next):
        """Отдельный домен подписки отдаёт только страницу подписки, саму подписку и статику: панели на нём нет."""
        own = extra.sub_host(conn)
        if own and own != panel_host and (request.headers.get("host") or "").split(":")[0].lower() == own \
                and not request.url.path.startswith(OPEN_PATHS):
            return PlainTextResponse("not found", 404)
        return await call_next(request)

    # ------------------------------------------------------------ ошибки
    log = logging.getLogger("uvicorn.error")
    PAGES = {  # заголовок и объяснение для страницы ошибки
        403: ("Недостаточно прав", "Ваша роль не позволяет открыть эту страницу или выполнить действие. Попросите администратора."),
        404: ("Страница не найдена", "Такого адреса в панели нет, либо запись уже удалена. Вернитесь на главную и откройте нужный раздел из меню."),
        405: ("Действие не поддерживается", "Страница не принимает такой запрос. Обновите страницу и повторите действие кнопкой, не по старой ссылке."),
        500: ("Внутренняя ошибка панели", "Что-то пошло не так на стороне панели. Операция не применена: изменения сохраняются целиком или не сохраняются вовсе, поэтому данные не повреждены."),
    }

    def error_page(request: Request, status: int, code: str = "", detail: str = "") -> HTMLResponse:
        title, text = PAGES.get(status, ("Ошибка", errors.DEFAULT_HINT))
        return templates.TemplateResponse(request, "error.html", {"a": None, "flash": None, "flash_ok": None, "role": "", "status": status,
                                          "title": title, "text": text, "code": code, "detail": detail}, status_code=status)

    def is_admin_path(request: Request) -> bool:
        return request.url.path.startswith("/admin")

    @app.exception_handler(core.PanelError)
    async def panel_error(request: Request, exc: core.PanelError):
        hint = errors.hint_for(exc.code)
        if is_admin_path(request):
            if exc.status == 401:
                return RedirectResponse("/admin/login", 303)
            request.session["flash"] = {"msg": exc.message, "hint": hint, "code": exc.code}
            return RedirectResponse(request.headers.get("referer", "/admin/"), 303)
        return JSONResponse({"ok": False, "error": exc.code, "message": exc.message, "hint": hint}, exc.status)

    @app.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError):
        msg, hint = errors.validation_text(exc.errors())
        if is_admin_path(request):
            request.session["flash"] = {"msg": msg, "hint": hint, "code": "validation"}
            return RedirectResponse(request.headers.get("referer", "/admin/"), 303)
        return JSONResponse({"ok": False, "error": "validation", "message": msg, "hint": hint}, 422)

    @app.exception_handler(StarletteHTTPException)
    async def http_error(request: Request, exc: StarletteHTTPException):
        if is_admin_path(request) and exc.status_code in PAGES:
            return error_page(request, exc.status_code, str(exc.status_code))
        return JSONResponse({"detail": exc.detail}, exc.status_code, headers=getattr(exc, "headers", None))

    @app.exception_handler(Exception)
    async def server_error(request: Request, exc: Exception):
        eid = secrets.token_hex(3).upper()
        log.error("[%s] %s %s: %s", eid, request.method, request.url.path, exc, exc_info=exc)  # полный след - в журнале контейнера
        if request.url.path.startswith("/api") or request.url.path.startswith("/sub"):
            return JSONResponse({"ok": False, "error": "internal", "error_id": eid,
                                 "message": "Внутренняя ошибка панели", "hint": f"Сообщите код {eid} администратору."}, 500)
        return error_page(request, 500, eid, type(exc).__name__)

    def limited(request: Request, limit=60, window=60) -> bool:
        ip = request.client.host if request.client else "?"
        now = time.time()
        hits[ip] = [t for t in hits[ip] if now - t < window]
        hits[ip].append(now)
        return len(hits[ip]) > limit

    # ------------------------------------------------------------ сервисный API
    def client_auth(*scopes: str):
        async def dep(authorization: str = Header(default="")):
            token = authorization.removeprefix("Bearer ").strip()
            row = conn.execute("SELECT * FROM api_clients WHERE token_hash=? AND revoked=0",
                               (core.sha(token),)).fetchone() if token else None
            if not row or row["scope"] not in scopes:
                raise core.PanelError("unauthorized", "неверные сервисные учётные данные", 401)
            return dict(row)
        return dep

    bot = client_auth("bot")
    node_auth = client_auth("node", "server")  # токен протокола (прежний) или токен сервера

    def op_of(client: dict, idem: str | None, corr: str | None) -> core.Op:
        return core.Op(f"api:{client['name']}", idem, corr)

    H = lambda name: Header(default=None, alias=name)  # noqa: E731

    def user_dict(u):
        u = dict(u)
        u["subscription_url"] = f"{base()}/sub/{u['sub_token']}" if u.get("sub_token") else None
        u["page_url"] = f"{base()}/s/{u['sub_token']}" if u.get("sub_token") else None
        return u

    def wrap(res):
        if "user" in res:
            res["user"] = user_dict(res["user"])
        return res

    @app.get("/favicon.ico", include_in_schema=False)
    async def favicon():
        return FileResponse(HERE / "static" / "favicon.ico", media_type="image/x-icon")

    @app.get("/apple-touch-icon.png", include_in_schema=False)
    async def apple_icon():
        return FileResponse(HERE / "static" / "apple-touch-icon.png", media_type="image/png")

    @app.get("/")
    async def root():
        return RedirectResponse("/admin/", 303)

    @app.get("/api/v1/health")
    async def health():
        conn.execute("SELECT 1")
        return {"ok": True}

    @app.post("/api/v1/users")
    async def api_create(request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.create_user(conn, op_of(c, idem, corr), telegram_id=b.get("telegram_id"),
                                     kind=b.get("kind", "paid"), group=b.get("group", "vpn"), days=int(b.get("days", 0)),
                                     label=b.get("label", ""), traffic_limit_bytes=b.get("traffic_limit_bytes"),
                                     device_limit=b.get("device_limit"), tags=b.get("tags", ""), notes=b.get("notes", ""),
                                     reset_strategy=b.get("reset_strategy"), expires_at=b.get("expires_at"), groups=b.get("groups")))

    @app.get("/api/v1/users/by-telegram/{tg}")
    async def api_by_tg(tg: int, c=Depends(bot)):
        return {"ok": True, "user": user_dict(core.get_user(conn, telegram_id=tg, with_token=True))}

    @app.get("/api/v1/users/{uid}")
    async def api_get(uid: str, c=Depends(bot)):
        return {"ok": True, "user": user_dict(core.get_user(conn, uid, with_token=True))}

    @app.post("/api/v1/users/{uid}/apply-tariff")
    async def api_tariff(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.apply_tariff(conn, op_of(c, idem, corr), uid, b["group"], int(b["days"]), trial=bool(b.get("trial"))))

    @app.post("/api/v1/users/{uid}/extend")
    async def api_extend(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.extend(conn, op_of(c, idem, corr), uid, int(b["days"])))

    @app.post("/api/v1/users/{uid}/expiry")
    async def api_expiry(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.set_expiry(conn, op_of(c, idem, corr), uid, b["expires_at"]))

    @app.post("/api/v1/users/{uid}/block")
    async def api_block(uid: str, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        return wrap(core.set_blocked(conn, op_of(c, idem, corr), uid, True))

    @app.post("/api/v1/users/{uid}/unblock")
    async def api_unblock(uid: str, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        return wrap(core.set_blocked(conn, op_of(c, idem, corr), uid, False))

    @app.post("/api/v1/users/{uid}/revoke")
    async def api_revoke(uid: str, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        return wrap(core.revoke(conn, op_of(c, idem, corr), uid))

    @app.post("/api/v1/users/{uid}/traffic-limit")
    async def api_tlimit(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.set_traffic_limit(conn, op_of(c, idem, corr), uid, int(b["bytes"])))

    @app.post("/api/v1/users/{uid}/reset-traffic")
    async def api_rtraffic(uid: str, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        return wrap(core.reset_traffic(conn, op_of(c, idem, corr), uid))

    @app.post("/api/v1/users/{uid}/device-limit")
    async def api_dlimit(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.set_device_limit(conn, op_of(c, idem, corr), uid, int(b["limit"])))

    @app.post("/api/v1/users/{uid}/notice")
    async def api_notice(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.set_notice(conn, op_of(c, idem, corr), uid, b.get("text", "")))

    @app.get("/api/v1/users/{uid}/devices")
    async def api_devices(uid: str, c=Depends(bot)):
        u = core.get_user(conn, uid)
        return {"ok": True, "used": u["devices_used"], "limit": u["device_limit"], "devices": u["devices"]}

    @app.post("/api/v1/users/{uid}/devices")
    async def api_add_device(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.add_device(conn, op_of(c, idem, corr), uid, b["hwid"], b.get("name", ""), b.get("platform", "")))

    @app.post("/api/v1/users/{uid}/devices/delete")
    async def api_del_device(uid: str, request: Request, c=Depends(bot), idem=H("Idempotency-Key"), corr=H("X-Correlation-Id")):
        b = await request.json()
        return wrap(core.delete_device(conn, op_of(c, idem, corr), uid, b.get("hwid")))

    # ------------------------------------------------------------ API агентов узлов
    @app.get("/api/node/v1/state")
    async def node_state(c=Depends(node_auth), node: int | None = None):
        nid = extra.agent_node(conn, c, node)
        extra.touch(conn, nid)
        return core.node_state(conn, secret, nid)

    @app.get("/api/node/v1/server")
    async def node_server(c=Depends(node_auth)):
        if c["scope"] == "server":
            extra.server_report(conn, c["server_id"], {})  # сам запрос уже говорит, что агент на связи
        return {"ok": True, **extra.agent_scope(conn, c)}

    @app.post("/api/node/v1/server-report")
    async def node_server_report(request: Request, c=Depends(node_auth)):
        if c["scope"] != "server":
            raise core.PanelError("forbidden", "отчёт сервера принимается только от агента сервера", 403)
        b = await request.json()
        extra.server_report(conn, c["server_id"], b.get("stats") or {})
        return {"ok": True}

    @app.post("/api/node/v1/report")
    async def node_report(request: Request, c=Depends(node_auth), node: int | None = None):
        nid = extra.agent_node(conn, c, node)
        b = await request.json()
        n = core.report_usage(conn, b.get("usage", []))
        core.apply_node_report(conn, nid, b)
        extra.apply_stats(conn, nid, b)
        for line in b.get("logs", [])[:50]:
            core.log_node(conn, nid, line.get("level", "info"), line.get("message", ""))
        extra.finish_uninstall(conn, nid)
        return {"ok": True, "updated": n}

    @app.get("/api/node/v1/artifact/{name}")
    async def node_artifact(name: str, c=Depends(node_auth)):
        art = next((a for a in core.list_artifacts() if a["name"] == name), None)
        if not art:
            raise core.PanelError("not_found", "файл не найден", 404)
        return FileResponse(art["path"], media_type="application/octet-stream")

    # файлы агента публичны: в них нет секретов, токен узла передаётся отдельно
    AGENT_DIR = HERE.parent / "agent"
    CRLF, LF = bytes([13, 10]), bytes([10])

    @app.get("/agent/{name}")
    async def agent_file(name: str):
        if name not in ("agent.py", "recipes.py", "install.sh"):
            return PlainTextResponse("not found", 404)
        data = (AGENT_DIR / name).read_bytes().replace(CRLF, LF)  # скрипт для sh должен быть с LF
        return PlainTextResponse(data.decode("utf-8"))

    # ------------------------------------------------------------ подписка
    @app.get("/sub/{token}")
    async def sub(token: str, request: Request, x_hwid: str | None = Header(default=None),
            x_device_os: str = Header(default=""), x_device_model: str = Header(default="")):
        if limited(request, 120):
            return PlainTextResponse("too many requests", 429)
        u = core.user_by_token(conn, token)
        if not u:
            return PlainTextResponse("not found", 404)
        extra.log_sub_request(conn, u["id"], request.client.host if request.client else "", request.headers.get("user-agent", ""), x_hwid)
        settings = extra.get_settings(conn)
        extra_lines = []
        remote_body = None
        is_yptun = "yptun" in request.headers.get("user-agent", "").lower()
        if settings["sub_merge_remnawave"] == "1":
            if is_yptun:
                remote_lines = await extra.remnawave_subscription(u, x_hwid, x_device_os, x_device_model)
                extra_lines = extra.enrich_remnawave_lines(remote_lines, "", include_order=True)
            else:
                remote_body = await extra.remnawave_original_subscription(u, x_hwid, x_device_os, x_device_model)
        body, headers, status = core.render_subscription(
            conn, secret, u, x_hwid, x_device_model, x_device_os,
            extra_lines, remote_body, request.headers.get("user-agent", ""))
        return PlainTextResponse(body, status_code=status, headers=headers)

    @app.get("/sub/{token}/routing")
    async def sub_routing(token: str, request: Request):
        if limited(request, 120):
            return PlainTextResponse("too many requests", 429)
        u = core.user_by_token(conn, token)
        if not u:
            return PlainTextResponse("not found", 404)
        prof = extra.routing_profile(conn)
        if not prof:
            return PlainTextResponse("routing disabled", 404)
        return JSONResponse(prof)

    @app.get("/s/{token}", response_class=HTMLResponse)
    async def sub_page(token: str, request: Request):
        if limited(request, 120):
            return PlainTextResponse("too many requests", 429)
        u = core.user_by_token(conn, token)
        if not u:
            return PlainTextResponse("not found", 404)
        v = core.view(conn, u)
        names = [protocols.PROTOCOLS[n["protocol"]][0] for n in core.user_nodes(conn, u)] if v["access"] else []
        st = extra.get_settings(conn)
        reason = u["error_notice"]  # свой текст отказа показываем отдельной строкой; стандартный уже есть в заголовке
        left = (core.parse(v["expires_at"]) - core.utcnow()).total_seconds() / 86400
        return templates.TemplateResponse(request, "sub_page.html", {
            "v": v, "sub_url": f"{base()}/sub/{token}", "page_url": f"{base()}/s/{token}", "protocols": names,
            "desktop": not re.search(r"Android|iPhone|iPad|iPod|Mobile", request.headers.get("user-agent", "")), "reason": reason,
            "days_left": max(0, int(left + 0.999)) if left > 0 else None, "info": extra.public_info(conn, u),
            "gib": extra.fmt_gib})

    # ------------------------------------------------------------ админ-интерфейс
    async def admin(request: Request) -> dict:
        login = request.session.get("admin")
        row = conn.execute("SELECT * FROM admins WHERE login=?", (login,)).fetchone() if login else None
        if not row or request.session.get("epoch") != row["session_epoch"]:
            raise core.PanelError("unauthorized", "войдите в систему", 401)
        return dict(row)

    @app.exception_handler(401)
    async def need_login(request: Request, exc):
        return RedirectResponse("/admin/login", 303)

    def page(request, name, **ctx):
        flash = request.session.pop("flash", None)
        ok = request.session.pop("flash_ok", None)
        settings = extra.get_settings(conn)
        return templates.TemplateResponse(request, name, {"flash": flash, "flash_ok": ok, "gib": extra.fmt_gib,
                                                          "fb": extra.human_bytes, "ago": extra.ago, "hs": extra.human_secs,
                                                          "brand_logo_url": settings.get("sub_logo_url", ""),
                                                          "role": ctx.pop("role", ""), **ctx})

    def a_op(a: dict) -> core.Op:
        return core.Op(f"admin:{a['login']}")

    web_extra.register(app, conn, page, admin, a_op, public_url)

    @app.get("/admin/login", response_class=HTMLResponse)
    async def login_form(request: Request):
        return page(request, "login.html")

    @app.post("/admin/login")
    async def login(request: Request, login: str = Form(...), password: str = Form(...)):
        if limited(request, 10, 300):
            request.session["flash"] = "слишком много попыток, подождите"
            return RedirectResponse("/admin/login", 303)
        row = conn.execute("SELECT * FROM admins WHERE login=?", (login,)).fetchone()
        if not row or not check_password(password, row["pass_hash"]):
            request.session["flash"] = "неверный логин или пароль"
            return RedirectResponse("/admin/login", 303)
        request.session.clear()
        request.session["admin"] = login
        request.session["epoch"] = row["session_epoch"]
        return RedirectResponse("/admin/", 303)

    @app.post("/admin/logout")
    async def logout(request: Request):
        request.session.clear()
        return RedirectResponse("/admin/login", 303)

    @app.get("/admin/", response_class=HTMLResponse)
    async def home(request: Request, a=Depends(admin)):
        stats = {
            "users": conn.execute("SELECT COUNT(*) FROM users").fetchone()[0],
            "nodes": conn.execute("SELECT COUNT(*) FROM nodes WHERE enabled=1").fetchone()[0],
            "ops": conn.execute("SELECT COUNT(*) FROM audit WHERE ts > datetime('now','-1 day')").fetchone()[0]}
        return page(request, "home.html", a=a, role=a["role"], stats=stats, audit=core.audit_tail(conn, 8),
                    nodes=core.list_nodes(conn), protocols=protocols.PROTOCOLS, d=extra.dashboard(conn))

    @app.get("/admin/nodes", response_class=HTMLResponse)
    async def nodes(request: Request, a=Depends(admin)):
        return RedirectResponse("/admin/servers", 303)  # узлы теперь называются серверами, протоколы - внутри них

    @app.post("/admin/nodes")
    async def node_save(request: Request, a=Depends(admin), node_id: str = Form(""), name: str = Form(...),
                  protocol: str = Form(...), host: str = Form(...), port: int = Form(...),
                  params: str = Form("{}"), enabled: str = Form("")):
        try:
            parsed = json.loads(params or "{}")
        except json.JSONDecodeError:
            raise core.PanelError("bad_json", "параметры узла - некорректный JSON")
        core.save_node(conn, a_op(a), node_id=int(node_id) if node_id else None, name=name, protocol=protocol,
                       host=host, port=port, params=parsed, enabled=bool(enabled))
        return RedirectResponse("/admin/nodes", 303)

    @app.post("/admin/nodes/{nid}/toggle")
    async def node_toggle(nid: int, enabled: int = Form(...), a=Depends(admin)):
        core.toggle_node(conn, a_op(a), nid, bool(enabled))
        return RedirectResponse(f"/admin/servers/{extra.server_id_of(conn, nid)}", 303)

    @app.post("/admin/nodes/{nid}/rollback")
    async def node_rollback(nid: int, version: int = Form(...), a=Depends(admin)):
        core.rollback_node(conn, a_op(a), nid, version)
        return RedirectResponse(f"/admin/nodes/{nid}", 303)

    @app.post("/admin/nodes/{nid}/delete")
    async def node_delete(nid: int, a=Depends(admin)):
        if a["role"] != "admin":
            raise core.PanelError("forbidden", "удалять протоколы может только администратор", 403)
        sid = extra.server_id_of(conn, nid)
        core.delete_node(conn, a_op(a), nid)
        return RedirectResponse(f"/admin/servers/{sid}" if sid else "/admin/servers", 303)

    def node_ctx(nid: int, **more) -> dict:
        node = next((n for n in core.list_nodes(conn) if n["id"] == nid), None)
        if not node:
            raise core.PanelError("not_found", "узел не найден", 404)
        versions = [dict(r) for r in conn.execute("SELECT * FROM node_versions WHERE node_id=? ORDER BY version DESC", (nid,))]
        logs = [dict(r) for r in conn.execute("SELECT * FROM node_logs WHERE node_id=? ORDER BY id DESC LIMIT 50", (nid,))]
        spec = protocols.FORMS[node["protocol"]]
        extra_keys = {k: v for k, v in node["params"].items() if k not in {f["key"] for f in spec["fields"]}}
        row = conn.execute("SELECT * FROM nodes WHERE id=?", (nid,)).fetchone()
        server = extra.server_of_node(conn, nid)
        node.update(stats=json.loads(row["stats"] or "{}"), stats_at=row["stats_at"], online=bool(server and server["online"]),
                    traffic_used_bytes=row["traffic_used_bytes"])
        preview_val, preview_err = protocols.preview_link(node, secret)
        return dict(node=node, server=server, versions=versions, logs=logs, spec=spec, extra=extra_keys,
                    series=extra.usage_series(conn, 14, nid),
                    node_hosts=[h for h in extra.host_list(conn) if h["node_id"] == nid],
                    artifacts=[x for x in core.list_artifacts() if x["name"].startswith(spec.get("artifact", "\0"))],
                    preview_link=preview_val, preview_error=preview_err,
                    panel_url=public_url, **more)

    @app.get("/admin/nodes/{nid}", response_class=HTMLResponse)
    async def node_page(nid: int, request: Request, a=Depends(admin)):
        return page(request, "node.html", a=a, role=a["role"], **node_ctx(nid))

    @app.post("/admin/nodes/new")
    async def node_new(a=Depends(admin), name: str = Form(...), protocol: str = Form(...), host: str = Form(""), port: int = Form(0),
                       server_id: str = Form("")):
        if protocol not in protocols.FORMS or protocol in protocols.HIDDEN:
            raise core.PanelError("bad_protocol", "неизвестный протокол")
        if server_id.isdigit():
            res = extra.add_protocol(conn, a_op(a), int(server_id), name, protocol, port)
        else:
            if not host.strip():
                raise core.PanelError("bad_host", "укажите адрес сервера")
            spec = protocols.FORMS[protocol]
            res = core.save_node(conn, a_op(a), name=name.strip(), protocol=protocol, host=host.strip(),
                                 port=port or spec.get("port", 443), params=protocols.form_defaults(protocol), enabled=True)
        return RedirectResponse(f"/admin/nodes/{res['node_id']}", 303)

    @app.post("/admin/nodes/import-link")
    async def node_import_link(request: Request, a=Depends(admin)):
        form = await request.form()
        raw_links = str(form.get("links") or "").strip()
        fallback_name = str(form.get("name") or "").strip()
        lines = [ln.strip() for ln in raw_links.splitlines() if ln.strip() and not ln.strip().startswith("#")]
        if not lines:
            raise core.PanelError("bad_link", "вставьте хотя бы одну ссылку подключения")
        created: list[dict] = []
        errors_list: list[str] = []
        existing = {n["name"] for n in core.list_nodes(conn)}
        for idx, line in enumerate(lines, 1):
            try:
                parsed = protocols.parse_share_link(line, fallback_name=fallback_name if len(lines) == 1 else "")
                base_name = parsed["name"] or f"{parsed['protocol']}-{idx}"
                name = base_name
                suffix = 2
                while name in existing:
                    tail = f" #{suffix}"
                    name = (base_name[: max(1, 60 - len(tail))] + tail)
                    suffix += 1
                res = core.save_node(
                    conn, a_op(a),
                    name=name, protocol=parsed["protocol"], host=parsed["host"],
                    port=int(parsed["port"]), params=parsed["params"], enabled=True,
                )
                existing.add(name)
                created.append(res)
            except Exception as exc:
                errors_list.append(f"строка {idx}: {exc}")
        if not created:
            raise core.PanelError("bad_link", "Не удалось импортировать ссылки: " + "; ".join(errors_list))
        msg = f"Импортировано узлов: {len(created)}."
        if errors_list:
            msg += " Пропущено: " + "; ".join(errors_list[:3])
        request.session["flash_ok"] = msg
        if len(created) == 1:
            return RedirectResponse(f"/admin/nodes/{created[0]['node_id']}", 303)
        return RedirectResponse("/admin/nodes", 303)

    @app.post("/admin/nodes/{nid}/settings")
    async def node_settings(nid: int, request: Request, a=Depends(admin)):
        form = await request.form()
        node = next((n for n in core.list_nodes(conn) if n["id"] == nid), None)
        if not node:
            raise core.PanelError("not_found", "узел не найден", 404)
        raw = {k[2:]: v for k, v in form.items() if k.startswith("f_")}
        try:
            params = protocols.validate_form(node["protocol"], raw)
        except ValueError as exc:
            raise core.PanelError("bad_form", str(exc))
        keep = {k: v for k, v in node["params"].items() if k not in {f["key"] for f in protocols.FORMS[node["protocol"]]["fields"]}}
        name = str(form.get("name", "")).strip()[:60] or node["name"]
        if name != node["name"] and conn.execute("SELECT 1 FROM nodes WHERE name=?", (name,)).fetchone():
            raise core.PanelError("bad_name", f"название «{name}» уже занято")
        try:
            port_val = int(form.get("port", node["port"]))
        except (TypeError, ValueError):
            raise core.PanelError("bad_port", "порт должен быть числом от 1 до 65535")
        if not 1 <= port_val <= 65535:
            raise core.PanelError("bad_port", "порт должен быть от 1 до 65535")
        core.save_node(conn, a_op(a), node_id=nid, name=name, protocol=node["protocol"], host=str(form.get("host", node["host"])).strip(),
                       port=port_val, params={**keep, **params}, enabled=bool(form.get("enabled")))
        request.session["flash_ok"] = "Настройки сохранены новой версией. Агент применит их на узле сам."
        return RedirectResponse(f"/admin/nodes/{nid}", 303)

    @app.post("/admin/nodes/{nid}/command")
    async def node_cmd(nid: int, request: Request, a=Depends(admin), action: str = Form(...)):
        core.node_command(conn, a_op(a), nid, action)
        request.session["flash_ok"] = "Команда отправлена. Агент выполнит её при ближайшем обращении (до 15 секунд)."
        return RedirectResponse(f"/admin/nodes/{nid}", 303)

    @app.post("/admin/nodes/{nid}/token", response_class=HTMLResponse)
    async def node_token(nid: int, request: Request, a=Depends(admin)):
        token = core.create_agent_token(conn, a_op(a), nid)
        return page(request, "node.html", a=a, role=a["role"], **node_ctx(nid, token=token))

    @app.get("/admin/artifacts", response_class=HTMLResponse)
    async def artifacts(request: Request, a=Depends(admin)):
        nodes = [dict(r) for r in conn.execute(
            "SELECT n.id, n.name, n.protocol, n.params, n.install, n.service, n.desired, n.enabled, COALESCE(s.name, n.host) AS server_name "
            "FROM nodes n LEFT JOIN servers s ON s.id=n.server_id ORDER BY n.protocol, n.id") if protocols.is_deployed(r["protocol"], r["params"])]
        items = core.list_artifacts()
        have_names = {x["name"] for x in items}
        wanted = [(k, v["artifact"], v["net"]) for k, v in protocols.FORMS.items() if v.get("deploy")]
        matrix = [
            {
                "proto": k,
                "label": protocols.PROTOCOLS.get(k, (k,))[0],
                "artifact": art,
                "net": net,
                "amd64": f"{art}-linux-amd64.gz" in have_names,
                "arm64": f"{art}-linux-arm64.gz" in have_names,
            }
            for k, art, net in wanted
        ]
        return page(request, "artifacts.html", a=a, role=a["role"], items=items, nodes=nodes,
                    panel_version=artifacts_sync.panel_version(),
                    update_info=request.session.pop("panel_update_info", None),
                    update_cmd_release=panel_update.update_command("release"),
                    update_cmd_beta=panel_update.update_command("beta"),
                    matrix=matrix,
                    wanted=wanted)

    @app.post("/admin/artifacts/delete")
    async def artifact_delete(request: Request, a=Depends(admin), name: str = Form(...)):
        if a["role"] != "admin":
            raise core.PanelError("forbidden", "удалять файлы может только администратор", 403)
        deleted = core.delete_artifact(name.strip())
        if deleted:
            core._audit(conn, a_op(a), "delete_artifact", None, None, {"name": name.strip()})
            request.session["flash_ok"] = f"Файл {name.strip()} удалён."
        else:
            request.session["flash_ok"] = f"Файл {name.strip()} не найден."
        return RedirectResponse("/admin/artifacts", 303)

    @app.post("/admin/panel/check-update")
    async def panel_check_update(request: Request, a=Depends(admin)):
        if a["role"] != "admin":
            raise core.PanelError("forbidden", "проверять обновления может только администратор", 403)
        form = await request.form()
        channel = str(form.get("channel") or "release").strip().lower()
        info = panel_update.check_update(channel=channel)
        request.session["panel_update_info"] = info
        if info["has_update"]:
            request.session["flash_ok"] = f"Доступно обновление панели: v{info['current']} → {info['ref_label']}."
        else:
            request.session["flash_ok"] = f"Установлена актуальная версия панели ({info['ref_label']}, v{info['current']})."
        return RedirectResponse("/admin/artifacts", 303)

    @app.post("/admin/artifacts/sync-github")
    async def artifact_sync_github(request: Request, a=Depends(admin)):
        if a["role"] != "admin":
            raise core.PanelError("forbidden", "загружать файлы может только администратор", 403)
        form = await request.form()
        tag = str(form.get("tag") or "").strip()
        arch = str(form.get("arch") or "all").strip()
        rel_tag, saved = artifacts_sync.sync_from_github(conn, a_op(a), tag=tag, arch_filter=arch)
        request.session["flash_ok"] = f"Синхронизировано {len(saved)} серверных ядер из релиза {rel_tag}."
        return RedirectResponse("/admin/artifacts", 303)

    @app.post("/admin/artifacts")
    async def artifact_upload(request: Request, a=Depends(admin), file: UploadFile = File(...)):
        if a["role"] != "admin":
            raise core.PanelError("forbidden", "загружать файлы может только администратор", 403)
        data = await file.read()
        core.save_artifact(file.filename or "", data)
        core._audit(conn, a_op(a), "upload_artifact", None, None, {"name": file.filename, "size": len(data)})
        request.session["flash_ok"] = f"Файл {file.filename} загружен."
        return RedirectResponse("/admin/artifacts", 303)

    @app.post("/admin/groups/{code}/nodes")
    async def group_nodes(code: str, request: Request, a=Depends(admin)):
        form = await request.form()
        core.set_group_nodes(conn, a_op(a), code, [int(x) for x in form.getlist("node_id")])
        return RedirectResponse("/admin/groups", 303)

    @app.get("/admin/users", response_class=HTMLResponse)
    async def users(request: Request, q: str = "", status: str = "", group: str = "", sort: str = "created",
                    p: int = 1, a=Depends(admin)):
        res = extra.users_page(conn, q, status, group, sort, p)
        return page(request, "users.html", a=a, role=a["role"], users=res["items"], res=res, q=q, status=status, group=group,
                    sort=sort, groups=extra.group_rows(conn), strategies=STRATEGIES,
                    default_expiry=extra.local_date(core.iso(core.add_months(core.utcnow(), 1))),
                    node_names={n["id"]: n["name"] for n in core.list_nodes(conn)})

    def num(v, default=0.0):
        try:
            return float(str(v).replace(",", "."))
        except ValueError:
            return default

    @app.post("/admin/users")
    async def user_create(request: Request, a=Depends(admin)):
        f = await request.form()
        days = int(num(f.get("days"), 30))
        res = core.create_user(
            conn, a_op(a), telegram_id=extra.parse_telegram_id(f.get("telegram_id", "")), label=str(f.get("label", "")),
            groups=[str(x) for x in f.getlist("group")] or None, days=days,
            expires_at=extra.expiry_from_date(str(f.get("expires_date", ""))),
            traffic_limit_bytes=int(num(f.get("traffic_gb")) * GIB) if f.get("traffic_gb") is not None else None,
            reset_strategy=str(f.get("reset_strategy", "")) or None,
            device_limit=int(num(f.get("device_limit"), 3)) if f.get("device_limit") not in (None, "") else None,
            tags=str(f.get("tags", "")))
        return RedirectResponse(f"/admin/users/{res['user']['id']}", 303)

    @app.get("/admin/users/{uid}", response_class=HTMLResponse)
    async def user_page(uid: str, request: Request, a=Depends(admin)):
        u = core.get_user(conn, uid, with_token=True)
        raw = core._raw_user(conn, uid)
        xu = extra.user_row(conn, raw)
        return page(request, "user.html", a=a, role=a["role"], u=u, xu=xu, user_groups=extra.user_groups(conn, raw),
                    profiles=extra.profiles(conn), requests=extra.sub_requests(conn, uid), no_nodes=not core.user_nodes(conn, raw),
                    node_names={n["id"]: n["name"] for n in core.list_nodes(conn)},
                    sub_url=f"{base()}/sub/{u['sub_token']}", expiry_date=extra.local_date(u["expires_at"]),
                    page_url=f"{base()}/s/{u['sub_token']}", audit=core.audit_tail(conn, 30, uid),
                    groups=extra.group_rows(conn), strategies=STRATEGIES)

    @app.post("/admin/users/{uid}/{action}")
    async def user_action(uid: str, action: str, a=Depends(admin), days: int = Form(0), group: str = Form(""),
                    value: str = Form(""), hwid: str = Form("")):
        op = a_op(a)
        acts = {
            "extend": lambda: core.extend(conn, op, uid, days),
            "tariff": lambda: core.apply_tariff(conn, op, uid, group, days),
            "block": lambda: core.set_blocked(conn, op, uid, True),
            "unblock": lambda: core.set_blocked(conn, op, uid, False),
            "revoke": lambda: core.revoke(conn, op, uid),
            "reset-traffic": lambda: core.reset_traffic(conn, op, uid),
            "traffic-limit": lambda: core.set_traffic_limit(conn, op, uid, int(float(value) * GIB)),
            "device-limit": lambda: core.set_device_limit(conn, op, uid, int(value)),
            "device-delete": lambda: core.delete_device(conn, op, uid, hwid),
            "devices-reset": lambda: core.delete_device(conn, op, uid, None),
            "notice": lambda: core.set_notice(conn, op, uid, value),
        }
        if action not in acts:
            raise core.PanelError("bad_action", "неизвестное действие")
        acts[action]()
        return RedirectResponse(f"/admin/users/{uid}", 303)

    @app.get("/admin/profile", response_class=HTMLResponse)
    async def profile(request: Request, a=Depends(admin)):
        return page(request, "profile.html", a=a, role=a["role"])

    @app.post("/admin/profile/password")
    async def profile_password(request: Request, a=Depends(admin), current: str = Form(...),
                               new: str = Form(...), repeat: str = Form(...)):
        if limited(request, 10, 300):
            raise core.PanelError("rate", "слишком много попыток, подождите", 429)
        request.session["epoch"] = core.change_password(conn, a_op(a), a["login"], current, new, repeat)
        request.session["flash_ok"] = "Пароль изменён. Остальные сеансы завершены."
        return RedirectResponse("/admin/profile", 303)

    @app.post("/admin/profile/login")
    async def profile_login(request: Request, a=Depends(admin), current: str = Form(...), new_login: str = Form(...)):
        if limited(request, 10, 300):
            raise core.PanelError("rate", "слишком много попыток, подождите", 429)
        core.change_login(conn, a_op(a), a["login"], current, new_login.strip())
        request.session["admin"] = new_login.strip()
        request.session["flash_ok"] = "Логин изменён."
        return RedirectResponse("/admin/profile", 303)

    @app.get("/admin/audit", response_class=HTMLResponse)
    async def audit(request: Request, a=Depends(admin)):
        return page(request, "audit.html", a=a, role=a["role"], rows=core.audit_tail(conn, 300))

    app.state.conn = conn
    app.state.secret = secret
    return app


app = None


def get_app() -> FastAPI:
    global app
    if app is None:
        app = create_app()
        import asyncio

        async def _tick_loop():
            while True:
                await asyncio.sleep(30)
                try:
                    extra.tick(app.state.conn)
                except Exception as exc:  # noqa: BLE001 - проверки не должны ронять панель
                    print("tick failed:", exc, flush=True)

        @app.on_event("startup")
        async def _start():
            app.state.tick_task = asyncio.create_task(_tick_loop())
    return app
