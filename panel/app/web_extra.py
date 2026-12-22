"""Административные страницы расширения (см. extra.py). Подключаются из web.create_app
до прежних маршрутов, поэтому более узкие пути вроде /admin/users/bulk не перекрываются."""
from __future__ import annotations

import asyncio
import csv
import io

from fastapi import Depends, Form, Request
from fastapi.responses import HTMLResponse, JSONResponse, PlainTextResponse, RedirectResponse

from . import core, errors, extra, protocols


def register(app, conn, page, admin, a_op, public_url):
    def need_admin(a):
        if a["role"] != "admin":
            raise core.PanelError("forbidden", "это действие доступно только администратору", 403)

    def ok(request, text):
        request.session["flash_ok"] = text

    def back(path):
        return RedirectResponse(path, 303)

    def num(v, default=0.0):
        try:
            return float(str(v).replace(",", "."))
        except ValueError:
            return default

    # ------------------------------------------------------------ пользователи
    @app.post("/admin/users/bulk")
    async def users_bulk(request: Request, a=Depends(admin)):
        form = await request.form()
        action = str(form.get("action", ""))
        if action == "delete":
            need_admin(a)
        ids = [str(x) for x in form.getlist("id")]
        if not ids:
            raise core.PanelError("empty", "отметьте хотя бы одного пользователя")
        res = extra.bulk(conn, a_op(a), ids, action, int(num(form.get("days"))), str(form.get("group", "")))
        ok(request, f"Готово: {res['done']}, с ошибкой: {res['failed']}.")
        return back(str(form.get("back") or "/admin/users"))

    @app.post("/admin/users/{uid}/save")
    async def user_save(uid: str, request: Request, a=Depends(admin)):
        """Одна кнопка «Сохранить»: все правки пользователя применяются одной операцией."""
        f = await request.form()
        raw = core._raw_user(conn, uid)
        if not raw:
            raise core.PanelError("not_found", "пользователь не найден", 404)
        gb = f.get("traffic_gb")
        extra.save_user(
            conn, a_op(a), uid, label=str(f.get("label", "")), email=str(f.get("email", "")),
            telegram_id=extra.parse_telegram_id(f.get("telegram_id", "")), notes=str(f.get("notes", "")), tags=str(f.get("tags", "")),
            groups=[str(x) for x in f.getlist("group")],
            profile_id=int(f["profile_id"]) if str(f.get("profile_id", "")).isdigit() else None,
            expires_at=extra.expiry_from_date(str(f.get("expires_date", "")), raw["expires_at"]),
            traffic_limit_bytes=int(num(gb) * core.GIB) if gb is not None else None,
            reset_strategy=str(f.get("reset_strategy", "")) or None,
            device_limit=int(num(f.get("device_limit"), raw["device_limit"])) if f.get("device_limit") not in (None, "") else None,
            error_notice=str(f.get("error_notice", "")))
        ok(request, "Сохранено.")
        return back(f"/admin/users/{uid}")

    @app.post("/admin/users/{uid}/edit")
    async def user_edit(uid: str, request: Request, a=Depends(admin)):
        f = await request.form()
        tg = extra.parse_telegram_id(f.get("telegram_id", ""))
        extra.edit_user(conn, a_op(a), uid, label=str(f.get("label", "")), email=str(f.get("email", "")),
                        notes=str(f.get("notes", "")), tags=str(f.get("tags", "")), group=str(f.get("group", "")) or None,
                        profile_id=int(f["profile_id"]) if str(f.get("profile_id", "")).isdigit() else None,
                        telegram_id=tg)
        ok(request, "Данные пользователя сохранены.")
        return back(f"/admin/users/{uid}")

    @app.post("/admin/users/{uid}/squads")
    async def user_squads(uid: str, request: Request, a=Depends(admin)):
        f = await request.form()
        extra.set_squads(conn, a_op(a), uid, [str(x) for x in f.getlist("squad")])
        ok(request, "Дополнительные группы сохранены.")
        return back(f"/admin/users/{uid}")

    @app.post("/admin/users/{uid}/delete")
    async def user_delete(uid: str, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.delete_user(conn, a_op(a), uid)
        ok(request, "Пользователь удалён.")
        return back("/admin/users")

    @app.get("/admin/export/users.csv")
    async def users_csv(a=Depends(admin)):
        out = io.StringIO()
        w = csv.writer(out)
        w.writerow(["id", "telegram_id", "label", "email", "group", "status", "expires_at", "used_bytes", "limit_bytes", "devices", "tags"])
        for r in conn.execute("SELECT * FROM users ORDER BY created_at"):
            v = extra.user_row(conn, dict(r))
            w.writerow([v["id"], v["telegram_id"] or "", v["label"], v["email"], v["group_code"], v["full_status"], v["expires_at"],
                        v["traffic_used_bytes"], v["traffic_limit_bytes"], v["devices_used"], v["tags"]])
        return PlainTextResponse(out.getvalue(), headers={"Content-Disposition": "attachment; filename=users.csv"},
                                 media_type="text/csv; charset=utf-8")

    # ------------------------------------------------------------ группы
    @app.get("/admin/groups", response_class=HTMLResponse)
    async def groups(request: Request, a=Depends(admin)):
        return page(request, "groups.html", a=a, role=a["role"], groups=extra.group_rows(conn),
                    inbounds=[{"id": n["id"], "name": n["name"], "label": protocols.PROTOCOLS[n["protocol"]][0]} for n in core.list_nodes(conn)
                              if n["protocol"] in protocols.PROTOCOLS])

    @app.post("/admin/groups")
    async def group_create(request: Request, a=Depends(admin), code: str = Form(...), title: str = Form("")):
        need_admin(a)
        f = await request.form()
        extra.group_apply(conn, a_op(a), code.strip(), title, [int(x) for x in f.getlist("node_id")], True)
        ok(request, "Группа создана.")
        return back("/admin/groups")

    @app.post("/admin/groups/{code}/save")
    async def group_update(code: str, request: Request, a=Depends(admin), title: str = Form("")):
        need_admin(a)
        f = await request.form()
        extra.group_apply(conn, a_op(a), code, title, [int(x) for x in f.getlist("node_id")], False)
        ok(request, "Группа сохранена.")
        return back("/admin/groups")

    @app.post("/admin/groups/{code}/delete")
    async def group_remove(code: str, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.group_delete(conn, a_op(a), code)
        ok(request, "Группа удалена.")
        return back("/admin/groups")

    # ------------------------------------------------------------ каскады
    @app.get("/admin/cascades", response_class=HTMLResponse)
    async def cascades(request: Request, a=Depends(admin)):
        exits = [dict(r) for r in conn.execute(
            "SELECT n.id, n.name, n.protocol, n.server_id, n.params, COALESCE(s.name, n.host) AS server_name FROM nodes n LEFT JOIN servers s ON s.id=n.server_id "
            f"WHERE n.protocol IN {extra.CASC_ALL} AND n.server_id IS NOT NULL ORDER BY n.id")
            if not extra._exit_of(r["params"]) and protocols.is_deployed(r["protocol"], r["params"])]
        return page(request, "cascades.html", a=a, role=a["role"], cascades=extra.cascade_list(conn) + extra.tt_cascades(conn), exits=exits,
                    servers=conn.execute("SELECT id, name, host FROM servers ORDER BY sort, id").fetchall())

    @app.post("/admin/cascades")
    async def cascade_new(request: Request, a=Depends(admin), entry_server: int = Form(...), exit_node: int = Form(...), protocol: str = Form("amneziawg"),
                          hostname: str = Form("")):
        need_admin(a)
        if protocol not in (*core.CASCADE_PROTOCOLS, "snolc"):
            raise core.PanelError("bad_protocol", "каскады поддерживаются для AmneziaWG, TrustTunnel и SNOLC")
        res = extra.cascade_create(conn, a_op(a), entry_server, exit_node, hostname=hostname)
        if res["protocol"] != protocol:
            raise core.PanelError("bad_exit", "выбранный выход не подходит под протокол каскада")
        core.node_command(conn, a_op(a), res["node_id"], "install")  # служба на сервере входа ставится сразу
        ok(request, "Каскад создан, служба на сервере входа ставится.")
        return back("/admin/cascades")

    @app.post("/admin/cascades/{nid}/adopt")
    async def cascade_adopt(nid: int, request: Request, a=Depends(admin), exit_port: int = Form(4443)):
        need_admin(a)
        res = extra.cascade_adopt(conn, a_op(a), nid, exit_port)
        ok(request, "Каскад передан панели: на входе и выходе ставятся службы, через минуту он появится как управляемый.")
        return back("/admin/cascades")

    @app.post("/admin/cascades/{nid}/remove")
    async def cascade_del(nid: int, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.cascade_remove(conn, a_op(a), nid)
        ok(request, "Каскад убран.")
        return back("/admin/cascades")

    # ------------------------------------------------------------ хосты
    @app.get("/admin/hosts", response_class=HTMLResponse)
    async def hosts(request: Request, a=Depends(admin)):
        return page(request, "hosts.html", a=a, role=a["role"], hosts=extra.host_list(conn), nodes=core.list_nodes(conn),
                    protocols=protocols.PROTOCOLS, servers=conn.execute("SELECT id, name, host FROM servers ORDER BY sort, id").fetchall())

    @app.post("/admin/hosts")
    async def host_save(request: Request, a=Depends(admin)):
        f = await request.form()
        extra.host_save(conn, a_op(a), int(f["host_id"]) if str(f.get("host_id", "")).isdigit() else None,
                        int(f.get("node_id", 0)), str(f.get("remark", "")), str(f.get("address", "")), int(num(f.get("port"))),
                        str(f.get("override", "")), str(f.get("tags", "")), str(f.get("description", "")),
                        bool(f.get("hidden")), bool(f.get("disabled")))
        ok(request, "Хост сохранён.")
        return back("/admin/hosts")

    @app.post("/admin/hosts/reorder")
    async def host_reorder(request: Request, a=Depends(admin)):
        ids = [int(x) for x in (await request.form()).getlist("id") if str(x).isdigit()]
        extra.host_reorder(conn, a_op(a), ids)
        return JSONResponse({"ok": True})

    @app.post("/admin/hosts/{hid}/delete")
    async def host_remove(hid: int, request: Request, a=Depends(admin)):
        extra.host_delete(conn, a_op(a), hid)
        ok(request, "Хост удалён.")
        return back("/admin/hosts")

    # ------------------------------------------------------------ подписка: общие настройки и профили
    @app.get("/admin/subscription", response_class=HTMLResponse)
    async def subscription(request: Request, a=Depends(admin)):
        st = extra.get_settings(conn)
        return page(request, "subscription.html", a=a, role=a["role"], st=st, profiles=extra.profiles(conn),
                    remna_hosts=[])

    @app.post("/admin/subscription/settings")
    async def subscription_settings(request: Request, a=Depends(admin)):
        need_admin(a)
        f = await request.form()
        vals = {k: str(f.get(k, "")) for k in ("sub_title", "sub_interval", "sub_public_url", "sub_support_url", "sub_announce", "sub_web_url", "sub_logo_url",
                                              "sub_routing_mode", "sub_routing_name", "sub_routing_direct_sites", "sub_routing_direct_ip",
                                              "sub_routing_block_sites", "sub_routing_block_ip", "sub_routing_raw",
                                              "remark_expired", "remark_limited", "remark_disabled", "remark_devices")}
        vals["hwid_enabled"] = "1" if f.get("hwid_enabled") else "0"
        vals["sub_encrypt"] = "1" if f.get("sub_encrypt") else "0"
        vals["sub_merge_remnawave"] = "1" if f.get("sub_merge_remnawave") else "0"
        extra.save_settings(conn, a_op(a), vals)
        ok(request, "Настройки подписки сохранены.")
        return back("/admin/subscription")

    @app.post("/admin/subscription/profiles")
    async def profile_save(request: Request, a=Depends(admin)):
        need_admin(a)
        f = await request.form()
        extra.profile_save(conn, a_op(a), int(f["profile_id"]) if str(f.get("profile_id", "")).isdigit() else None,
                           str(f.get("name", "")), str(f.get("title", "")), int(num(f.get("interval_h"))),
                           str(f.get("support_url", "")), str(f.get("announce", "")), str(f.get("headers", "")))
        ok(request, "Профиль подписки сохранён.")
        return back("/admin/subscription")

    @app.post("/admin/subscription/profiles/{pid}/delete")
    async def profile_remove(pid: int, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.profile_delete(conn, a_op(a), pid)
        ok(request, "Профиль удалён, у пользователей он сброшен.")
        return back("/admin/subscription")

    # ------------------------------------------------------------ биллинг
    @app.get("/admin/billing", response_class=HTMLResponse)
    async def billing(request: Request, a=Depends(admin)):
        return page(request, "billing.html", a=a, role=a["role"], b=extra.billing(conn), servers=extra.server_cards(conn))

    @app.post("/admin/billing/providers")
    async def provider_save(request: Request, a=Depends(admin), name: str = Form(...), login_url: str = Form(""), provider_id: str = Form("")):
        extra.provider_save(conn, a_op(a), int(provider_id) if provider_id.isdigit() else None, name, login_url)
        ok(request, "Провайдер сохранён.")
        return back("/admin/billing")

    @app.post("/admin/billing/providers/{pid}/delete")
    async def provider_remove(pid: int, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.provider_delete(conn, a_op(a), pid)
        ok(request, "Провайдер удалён.")
        return back("/admin/billing")

    @app.post("/admin/billing/bills")
    async def bill_save(request: Request, a=Depends(admin), provider_id: int = Form(...), server_id: str = Form(""),
                        name: str = Form(""), amount: str = Form("0"), months: int = Form(1), next_at: str = Form(...)):
        extra.bill_save(conn, a_op(a), provider_id, int(server_id) if server_id.isdigit() else None, name, num(amount), months, next_at)
        ok(request, "Платёж добавлен.")
        return back("/admin/billing")

    @app.post("/admin/billing/bills/{bid}/paid")
    async def bill_paid(bid: int, request: Request, a=Depends(admin)):
        extra.bill_paid(conn, a_op(a), bid)
        ok(request, "Оплата записана в историю, следующая дата сдвинута.")
        return back("/admin/billing")

    @app.post("/admin/billing/bills/{bid}/delete")
    async def bill_remove(bid: int, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.bill_delete(conn, a_op(a), bid)
        ok(request, "Платёж удалён.")
        return back("/admin/billing")

    # ------------------------------------------------------------ API-токены
    @app.get("/admin/tokens", response_class=HTMLResponse)
    async def tokens(request: Request, a=Depends(admin)):
        need_admin(a)
        return page(request, "tokens.html", a=a, role=a["role"], items=extra.tokens(conn), public_url=public_url)

    @app.post("/admin/tokens", response_class=HTMLResponse)
    async def token_create(request: Request, a=Depends(admin), name: str = Form(...)):
        need_admin(a)
        token = extra.token_create(conn, a_op(a), name.strip())
        return page(request, "tokens.html", a=a, role=a["role"], items=extra.tokens(conn), public_url=public_url, token=token)

    @app.post("/admin/tokens/{tid}/revoke")
    async def token_revoke(tid: int, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.token_revoke(conn, a_op(a), tid)
        ok(request, "Токен отозван.")
        return back("/admin/tokens")

    # ------------------------------------------------------------ администраторы
    @app.get("/admin/admins", response_class=HTMLResponse)
    async def admins(request: Request, a=Depends(admin)):
        need_admin(a)
        return page(request, "admins.html", a=a, role=a["role"], items=extra.admins(conn))

    @app.post("/admin/admins")
    async def admin_create(request: Request, a=Depends(admin), login: str = Form(...), password: str = Form(...), role: str = Form("operator")):
        need_admin(a)
        extra.admin_create(conn, a_op(a), login.strip(), password, role)
        ok(request, "Администратор добавлен.")
        return back("/admin/admins")

    @app.post("/admin/admins/{login}/update")
    async def admin_update(login: str, request: Request, a=Depends(admin), role: str = Form(""), password: str = Form("")):
        need_admin(a)
        extra.admin_update(conn, a_op(a), login, a["login"], role, password)
        ok(request, "Данные администратора обновлены.")
        return back("/admin/admins")

    @app.post("/admin/admins/{login}/delete")
    async def admin_remove(login: str, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.admin_delete(conn, a_op(a), login, a["login"])
        ok(request, "Администратор удалён.")
        return back("/admin/admins")

    # ------------------------------------------------------------ уведомления и вебхуки
    @app.get("/admin/notifications", response_class=HTMLResponse)
    async def notifications(request: Request, a=Depends(admin)):
        need_admin(a)
        return page(request, "notifications.html", a=a, role=a["role"], st=extra.get_settings(conn),
                    hooks=[dict(r) for r in conn.execute("SELECT * FROM webhooks ORDER BY id")])

    @app.post("/admin/notifications/settings")
    async def notif_settings(request: Request, a=Depends(admin)):
        need_admin(a)
        f = await request.form()
        extra.save_settings(conn, a_op(a), {k: str(f.get(k, "")) for k in ("tg_token", "tg_chat", "expiry_warn_days", "usage_keep_days", "brand", "tz")})
        ok(request, "Настройки уведомлений сохранены.")
        return back("/admin/notifications")

    @app.post("/admin/notifications/hooks")
    async def hook_save(request: Request, a=Depends(admin)):
        need_admin(a)
        f = await request.form()
        extra.webhook_save(conn, a_op(a), str(f.get("url", "")).strip(), str(f.get("secret", "")), str(f.get("events", "*")),
                           bool(f.get("enabled")), int(f["hook_id"]) if str(f.get("hook_id", "")).isdigit() else None)
        ok(request, "Вебхук сохранён.")
        return back("/admin/notifications")

    @app.post("/admin/notifications/hooks/{wid}/delete")
    async def hook_remove(wid: int, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.webhook_delete(conn, a_op(a), wid)
        ok(request, "Вебхук удалён.")
        return back("/admin/notifications")

    @app.post("/admin/notifications/test")
    async def notif_test(request: Request, a=Depends(admin)):
        need_admin(a)
        extra.emit(conn, "test.ping", {"by": a["login"]}, "Проверка уведомлений из панели")
        ok(request, "Тестовое событие отправлено; результат появится в списке вебхуков.")
        return back("/admin/notifications")

    # ------------------------------------------------------------ серверы (в Remnawave - узлы) и их протоколы
    def server_ctx(sid: int, **more) -> dict:
        row = conn.execute("SELECT * FROM servers WHERE id=?", (sid,)).fetchone()
        if not row:
            raise core.PanelError("not_found", "сервер не найден", 404)
        return dict(srv=extra.server_view(conn, row), series=extra.usage_series(conn, 14, server_id=sid),
                    providers=[dict(r) for r in conn.execute("SELECT * FROM providers ORDER BY name")],
                    protocols=protocols.PROTOCOLS, forms=protocols.FORMS, panel_url=public_url, **more)

    @app.get("/admin/servers", response_class=HTMLResponse)
    async def servers(request: Request, a=Depends(admin)):
        return page(request, "servers.html", a=a, role=a["role"], servers=extra.server_cards(conn), protocols=protocols.PROTOCOLS)

    @app.post("/admin/servers/wizard")
    async def server_wizard(request: Request, a=Depends(admin), name: str = Form(...), host: str = Form(...), country: str = Form("")):
        """Всплывающее окно «Добавить сервер»: создаёт сервер и сразу выдаёт команду установки агента (токен виден один раз)."""
        try:
            res = extra.server_create(conn, a_op(a), name, host, country)
            token = extra.server_token(conn, a_op(a), res["server_id"])
        except core.PanelError as exc:
            return JSONResponse({"ok": False, "message": exc.message, "hint": errors.hint_for(exc.code)}, 400)
        return {"ok": True, "server_id": res["server_id"], "name": name.strip(), "host": host.strip(),
                "command": extra.install_command(public_url, token)}

    @app.get("/admin/servers/{sid}/status")
    async def server_status(sid: int, a=Depends(admin)):
        return extra.server_status(conn, sid)

    @app.post("/admin/servers")
    async def server_create(request: Request, a=Depends(admin), name: str = Form(...), host: str = Form(...), country: str = Form("")):
        res = extra.server_create(conn, a_op(a), name, host, country)
        ok(request, "Сервер создан. Теперь добавьте на него протоколы.")
        return back(f"/admin/servers/{res['server_id']}")

    @app.get("/admin/servers/{sid}", response_class=HTMLResponse)
    async def server_page(sid: int, request: Request, a=Depends(admin)):
        return page(request, "server.html", a=a, role=a["role"], **server_ctx(sid))

    @app.post("/admin/servers/{sid}/meta")
    async def server_meta(sid: int, request: Request, a=Depends(admin)):
        f = await request.form()
        extra.server_meta_save(conn, a_op(a), sid, name=str(f.get("name", "")), host=str(f.get("host", "")), enabled=bool(f.get("enabled")),
                               country=str(f.get("country", "")), provider_id=int(f["provider_id"]) if str(f.get("provider_id", "")).isdigit() else None,
                               tags=str(f.get("tags", "")), note=str(f.get("note", "")), limit_gb=num(f.get("limit_gb")),
                               reset_day=int(num(f.get("reset_day"), 1)), multiplier=num(f.get("multiplier"), 1.0),
                               notify=int(num(f.get("notify"))), sort=int(num(f.get("sort"))))
        ok(request, "Данные сервера сохранены.")
        return back(f"/admin/servers/{sid}")

    @app.post("/admin/servers/reorder")
    async def servers_reorder(request: Request, a=Depends(admin)):
        """Перетаскивание строк в списке серверов: тело - список номеров в новом порядке."""
        need_admin(a)
        body = await request.json()
        ids = [int(x) for x in body.get("ids", []) if str(x).isdigit()]
        return JSONResponse({"ok": True, **extra.server_order_save(conn, a_op(a), ids)})

    @app.post("/admin/servers/{sid}/move")
    async def server_move(sid: int, request: Request, a=Depends(admin), dir: str = Form(...)):
        need_admin(a)
        if dir not in ("up", "down"):
            raise core.PanelError("bad_dir", "направление: up или down")
        extra.server_move(conn, a_op(a), sid, dir)
        return back("/admin/servers")

    @app.post("/admin/servers/{sid}/delete")
    async def server_remove(sid: int, request: Request, a=Depends(admin)):
        need_admin(a)
        extra.server_delete(conn, a_op(a), sid)
        ok(request, "Сервер удалён из панели. Сам сервер не затронут.")
        return back("/admin/servers")

    @app.post("/admin/servers/{sid}/reset-traffic")
    async def server_reset(sid: int, request: Request, a=Depends(admin)):
        extra.reset_server_traffic(conn, a_op(a), sid)
        ok(request, "Счётчик трафика сервера обнулён.")
        return back(f"/admin/servers/{sid}")

    @app.post("/admin/servers/{sid}/token", response_class=HTMLResponse)
    async def server_token(sid: int, request: Request, a=Depends(admin)):
        token = extra.server_token(conn, a_op(a), sid)
        return page(request, "server.html", a=a, role=a["role"], **server_ctx(sid, token=token))

    @app.post("/admin/servers/{sid}/protocols")
    async def server_add_protocol(sid: int, request: Request, a=Depends(admin), name: str = Form(...), protocol: str = Form(...), port: str = Form("")):
        res = extra.add_protocol(conn, a_op(a), sid, name, protocol, int(port) if port.isdigit() else 0)
        ok(request, "Протокол добавлен. Настройте его и установите службу.")
        return back(f"/admin/nodes/{res['node_id']}")

    @app.post("/admin/nodes/{nid}/uninstall")
    async def node_uninstall(nid: int, request: Request, a=Depends(admin), confirm: str = Form(""), unit: str = Form("")):
        """Удалить протокол с сервера: агент снимет службу и файлы, после его подтверждения протокол исчезнет и из панели."""
        need_admin(a)
        n = conn.execute("SELECT * FROM nodes WHERE id=?", (nid,)).fetchone()
        if not n:
            raise core.PanelError("not_found", "протокол не найден", 404)
        if confirm.strip() != n["name"]:
            raise core.PanelError("bad_confirm", "Название введено неверно, протокол не удалён.")
        server = extra.server_of_node(conn, nid)
        if not (server and server["online"]):
            raise core.PanelError("agent_offline", "Сервер не на связи: агент не может удалить службу.")
        by_panel = n["install"] != "none" and protocols.is_deployed(n["protocol"], n["params"])
        if by_panel:
            core.node_command(conn, a_op(a), nid, "uninstall")
        else:  # службу поставили не через панель: агент удалит ту, имя которой указал администратор
            core.node_command(conn, a_op(a), nid, "uninstall_unit", extra.check_unit(unit))
        ok(request, "Служба удаляется с сервера. Когда агент подтвердит, протокол пропадёт и из панели.")
        return back(f"/admin/nodes/{nid}")

    @app.post("/admin/servers/{sid}/connect")
    async def server_connect(sid: int, request: Request, a=Depends(admin), port: str = Form("22"), user: str = Form("root"),
                             password: str = Form(""), key: str = Form("")):
        """Подключить агент само: вход по SSH один раз, пароль и ключ нигде не сохраняются."""
        need_admin(a)
        ctx = extra.connect_prepare(conn, sid, public_url, int(port) if port.isdigit() else 0, user, password, key)
        try:  # SSH в отдельном потоке: пока он идёт, панель должна отвечать (установщик на сервере скачивает скрипт с неё же)
            res = await asyncio.to_thread(extra._ssh_run, ctx["host"], ctx["port"], ctx["user"], password, key, ctx["cmd"], ctx["fp"])
        except core.PanelError:
            conn.execute("UPDATE api_clients SET revoked=1 WHERE id=?", (ctx["new_id"],))  # прежний агент остаётся рабочим
            raise
        extra.connect_finish(conn, a_op(a), ctx, res)
        ok(request, "Агент установлен. Сервер появится на связи через несколько секунд.")
        return back(f"/admin/servers/{sid}")

    @app.post("/admin/nodes/{nid}/cancel-command")
    async def node_cancel_command(nid: int, request: Request, a=Depends(admin)):
        """Снять зависшую команду, которую агент не подтверждает."""
        need_admin(a)
        conn.execute("UPDATE nodes SET cmd='', cmd_arg='', cmd_seq=done_seq WHERE id=?", (nid,))
        core._audit(conn, a_op(a), "cancel_node_command", None, None, {"node_id": nid})
        ok(request, "Команда отменена.")
        return back(f"/admin/nodes/{nid}")

    @app.post("/admin/servers/{sid}/update-agent")
    async def server_update_agent(sid: int, request: Request, a=Depends(admin)):
        first = conn.execute("SELECT id FROM nodes WHERE server_id=? ORDER BY id LIMIT 1", (sid,)).fetchone()
        if not first:
            raise core.PanelError("empty", "на сервере нет протоколов, агенту нечего выполнять")
        core.node_command(conn, a_op(a), first["id"], "update_agent")
        ok(request, "Команда отправлена. Агент версии 4 и новее обновится и перезапустится сам.")
        return back("/admin/servers" if (await request.form()).get("next") == "list" else f"/admin/servers/{sid}")

    @app.post("/admin/agents/update")
    async def agents_update(request: Request, a=Depends(admin)):
        need_admin(a)
        n = extra.agents_update(conn, a_op(a))
        ok(request, f"Обновление отправлено агентам: {n}." if n else "Все агенты на связи уже последней версии.")
        return back("/admin/servers")

    @app.post("/admin/parts/update")
    async def parts_update(request: Request, a=Depends(admin)):
        need_admin(a)
        f = await request.form()
        nid = str(f.get("node_id", ""))
        done, skipped = extra.parts_update(conn, a_op(a), [int(nid)] if nid.isdigit() else None, str(f.get("protocol", "")) or None)
        ok(request, (f"Серверная часть обновляется на узлах: {done}." if done else "Обновлять нечего.")
           + (f" Пропущены остановленные: {', '.join(skipped)}." if skipped else ""))
        return back("/admin/artifacts")
