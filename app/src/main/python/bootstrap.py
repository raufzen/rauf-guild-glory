# -*- coding: utf-8 -*-
"""
RAUF GUILD GLORY — on-device bootstrap.
Starts the aiohttp panel on 127.0.0.1 with writable storage in the app's files dir.
Called from MainActivity via Chaquopy.
"""
import json
import os
import sys
import threading
import time
import traceback

DEFAULT_FILES = {
    "accounts.json": [],
    "devices.json": {},
    "token_cache.json": {},
    "glory.json": {},
    "clan_history.json": {},
    "clan_state.json": [],
    "users.json": {},
    "coupons.json": {},
    "notices.json": [],
}

_LOCK = threading.Lock()
_STATE = {"started": False, "port": 0, "error": ""}
_HERE = os.path.dirname(os.path.abspath(__file__))


def _log(base_dir, msg):
    try:
        with open(os.path.join(base_dir, "panel.log"), "a", encoding="utf-8") as f:
            f.write(str(msg) + "\n")
    except Exception:
        pass


def seed(base_dir):
    for name, default in DEFAULT_FILES.items():
        path = os.path.join(base_dir, name)
        if os.path.exists(path):
            continue
        try:
            src = os.path.join(_HERE, name)
            if os.path.exists(src):
                with open(src, "rb") as fi, open(path, "wb") as fo:
                    fo.write(fi.read())
            else:
                with open(path, "w", encoding="utf-8") as f:
                    json.dump(default, f)
        except Exception:
            pass
    for d in ("teams", "assets", "templates"):
        try:
            os.makedirs(os.path.join(base_dir, d), exist_ok=True)
        except Exception:
            pass
    # Templates/assets shipped inside the APK must be copied to writable storage.
    # Always overwrite bundled templates/assets so app updates take effect
    # (older versions copied them once and then left stale UI behind).
    for d in ("templates", "assets"):
        src_dir = os.path.join(_HERE, d)
        dst_dir = os.path.join(base_dir, d)
        if not os.path.isdir(src_dir):
            continue
        for root, _dirs, files in os.walk(src_dir):
            rel = os.path.relpath(root, src_dir)
            target_root = dst_dir if rel == "." else os.path.join(dst_dir, rel)
            try:
                os.makedirs(target_root, exist_ok=True)
            except Exception:
                continue
            for fname in files:
                src = os.path.join(root, fname)
                dst = os.path.join(target_root, fname)
                try:
                    with open(src, "rb") as fi:
                        data = fi.read()
                    # write if missing or different
                    write = True
                    if os.path.exists(dst):
                        try:
                            with open(dst, "rb") as fo:
                                write = fo.read() != data
                        except Exception:
                            write = True
                    if write:
                        with open(dst, "wb") as fo:
                            fo.write(data)
                except Exception:
                    pass


def start(base_dir, preferred_port=20000):
    """Start the panel in a background thread. Returns immediately."""
    with _LOCK:
        if _STATE["started"]:
            return "already"
        _STATE["started"] = True
        _STATE["port"] = 0
        _STATE["error"] = ""
    seed(base_dir)
    # Remove any stale port from a previous process so the WebView never
    # connects to a panel that is not actually listening.
    try:
        p = os.path.join(base_dir, "port.txt")
        if os.path.exists(p):
            os.remove(p)
    except Exception:
        pass
    os.environ["GG_DATA_DIR"] = base_dir
    os.environ.setdefault("ADMIN_PASSWORD", "RAUFZEN")
    _log(base_dir, "=== panel starting ===")
    t = threading.Thread(target=_run, args=(base_dir, int(preferred_port)), name="gg-panel", daemon=True)
    t.start()
    return "starting"


def restart(base_dir, preferred_port=20000):
    """Retry after a failed start (only if no port is active)."""
    with _LOCK:
        if _STATE.get("port"):
            return "running"
        _STATE["started"] = False
        _STATE["error"] = ""
    return start(base_dir, preferred_port)


def get_port(base_dir):
    try:
        with open(os.path.join(base_dir, "port.txt"), "r", encoding="utf-8") as f:
            return int(f.read().strip() or 0)
    except Exception:
        return int(_STATE.get("port") or 0)


def get_error(base_dir):
    if _STATE.get("error"):
        return _STATE["error"]
    try:
        with open(os.path.join(base_dir, "panel.log"), "r", encoding="utf-8", errors="replace") as f:
            text = f.read()
        return text[-1200:]
    except Exception:
        return "panel.log not found"


def _run(base_dir, preferred_port):
    try:
        os.chdir(base_dir)
        if _HERE not in sys.path:
            sys.path.insert(0, _HERE)
        import asyncio
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        loop.run_until_complete(_serve(base_dir, preferred_port))
    except Exception:
        _STATE["error"] = traceback.format_exc()
        _log(base_dir, "FATAL:\n" + traceback.format_exc())


async def _serve(base_dir, preferred_port):
    import aiohttp.web

    _log(base_dir, "importing app module...")
    import app as gg

    _log(base_dir, "app imported, building web app...")
    webapp = gg.create_web_app()
    runner = aiohttp.web.AppRunner(webapp, access_log=None)
    await runner.setup()

    port = 0
    for candidate in (preferred_port, 0):
        try:
            site = aiohttp.web.TCPSite(runner, "127.0.0.1", candidate)
            await site.start()
            port = site._server.sockets[0].getsockname()[1]
            break
        except OSError:
            _log(base_dir, "port %s busy, trying next" % candidate)

    _STATE["port"] = port
    try:
        with open(os.path.join(base_dir, "port.txt"), "w", encoding="utf-8") as f:
            f.write(str(port))
    except Exception:
        pass
    _log(base_dir, "PANEL_READY port=%s" % port)

    try:
        count = await gg._load_and_start_existing_bots()
        _log(base_dir, "autoload bots=%s" % count)
    except Exception:
        _log(base_dir, "autoload failed:\n" + traceback.format_exc())

    while True:
        await __import__("asyncio").sleep(3600)
