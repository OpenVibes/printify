from __future__ import annotations

import glob
import logging
import os
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles
from starlette.routing import Route

from app import api
from app.auth import LoginThrottle
from app.config import Settings, get_settings
from app.db import make_engine, make_session_factory
from app.errors import AppError, register_exception_handlers
from app.mcp_server import create_mcp
from app.printer import make_printer
from app.service import Store, Worker

STATIC = os.path.join(os.path.dirname(__file__), "static")


def find_web_dir(cfg: Settings) -> str | None:
    """The web app: WEB_DIR, else web/ next to app/ (Docker), else the repo's web/ (running from source)."""
    here = os.path.dirname(__file__)
    for d in (cfg.web_dir, os.path.join(here, "..", "web"), os.path.join(here, "..", "..", "web")):
        if d and os.path.isfile(os.path.join(d, "index.html")):
            return os.path.normpath(d)
    return None


def create_app(cfg: Settings | None = None, start_worker: bool = True) -> FastAPI:
    cfg = cfg or get_settings()
    logging.basicConfig(level=cfg.log_level.upper(), format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)
    os.makedirs(cfg.data_dir, exist_ok=True)
    engine = make_engine(f"sqlite:///{os.path.join(cfg.data_dir, 'printify.db')}")
    sessions = make_session_factory(engine)
    printer = make_printer(cfg)
    worker = Worker(cfg, printer, sessions)
    holder: dict = {}

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        if start_worker:
            worker.start()
        async with holder["mcp"].session_manager.run():
            yield
        worker.stop()
        engine.dispose()

    app = FastAPI(title="Printify", version=cfg.app_version, lifespan=lifespan)
    app.state.settings = cfg
    app.state.sessions = sessions
    app.state.printer = printer
    app.state.worker = worker
    app.state.store = Store(cfg)
    app.state.store.color = lambda: printer.status.color
    app.state.throttle = LoginThrottle()
    app.add_middleware(CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"],
                       expose_headers=["X-Sheets"])
    register_exception_handlers(app)
    app.include_router(api.router)

    mcp, mcp_asgi = create_mcp(app)
    holder["mcp"] = mcp
    for path in ("/mcp", "/mcp/"):
        app.router.routes.append(Route(path, endpoint=mcp_asgi, methods=["GET", "POST", "DELETE"], include_in_schema=False))

    def apk_path() -> str | None:
        found = sorted(glob.glob(os.path.join(cfg.data_dir, "apk", "Printify-*.apk")), key=os.path.getmtime)
        return found[-1] if found else None

    @app.get("/", response_class=HTMLResponse, include_in_schema=False)
    def index():
        with open(os.path.join(STATIC, "index.html"), encoding="utf-8") as fh:
            html = fh.read()
        apk = apk_path()
        return html.replace("{{APK_NAME}}", os.path.basename(apk) if apk else "").replace(
            "{{VERSION}}", cfg.app_version)

    @app.get("/download/printify.apk", include_in_schema=False)
    def download_apk():
        apk = apk_path()
        if not apk:
            raise AppError(404, "not_found", "No APK has been uploaded to this server yet.")
        return FileResponse(apk, media_type="application/vnd.android.package-archive", filename=os.path.basename(apk))

    @app.get("/icon.png", include_in_schema=False)
    def icon():
        return FileResponse(os.path.join(STATIC, "icon.png"), media_type="image/png")

    # The web app (same origin as the API, so no CORS and the same sign-in works).
    web = find_web_dir(cfg)
    if web:
        @app.get("/app", include_in_schema=False)
        def app_redirect():
            return RedirectResponse("/app/")

        @app.middleware("http")
        async def revalidate_web(request, call_next):
            resp = await call_next(request)
            if request.url.path.startswith("/app/"):
                resp.headers["Cache-Control"] = "no-cache"  # always pick up a new version after deploys
            return resp

        app.mount("/app", StaticFiles(directory=web, html=True), name="web")

    return app


app = create_app() if os.environ.get("PRINTIFY_NO_APP") != "1" else None
