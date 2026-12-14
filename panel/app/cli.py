"""Служебные команды: python -m app.cli create-admin LOGIN [role] | create-client NAME [bot|node] [node_id]"""
import getpass
import os
import secrets
import sys

from . import core
from .core import hash_password


def main(argv):
    db = core.connect(os.environ.get("PANEL_DB", "/data/panel.db"))
    cmd = argv[1] if len(argv) > 1 else ""
    if cmd == "create-admin":
        login, role = argv[2], (argv[3] if len(argv) > 3 else "admin")
        password = os.environ.get("PANEL_ADMIN_PASSWORD") or getpass.getpass("Пароль: ")
        db.execute("INSERT INTO admins(login,pass_hash,role) VALUES(?,?,?) ON CONFLICT(login) DO UPDATE SET "
                   "pass_hash=excluded.pass_hash, role=excluded.role, session_epoch=session_epoch+1",
                   (login, hash_password(password), role))
        print("ok")
    elif cmd == "create-client":
        name, scope = argv[2], (argv[3] if len(argv) > 3 else "bot")
        token = secrets.token_urlsafe(32)
        db.execute("INSERT INTO api_clients(name,token_hash,scope,node_id,created_at) VALUES(?,?,?,?,?)",
                   (name, core.sha(token), scope, int(argv[4]) if len(argv) > 4 else None, core.iso(core.utcnow())))
        print(token)
    else:
        print(__doc__)


if __name__ == "__main__":
    main(sys.argv)
