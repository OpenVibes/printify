"""MCP endpoint (/mcp, Streamable HTTP, stateless). Auth: Bearer pfk_ API key (or a session token)."""

from __future__ import annotations

import base64
import contextvars
import binascii
from typing import Any, Literal

import anyio
from fastapi import FastAPI
from mcp.server.fastmcp import FastMCP
from mcp.types import ImageContent, TextContent
from mcp.server.fastmcp.exceptions import ToolError
from mcp.server.transport_security import TransportSecuritySettings
from sqlalchemy import select
from starlette.types import ASGIApp, Receive, Scope, Send

from app import render
from app.api import file_out, job_out, fetch_url_to_file
from app.auth import authenticate
from app.db import ACTIVE_STATUSES, File, Job, User
from app.errors import AppError, error_response
from app.render import Crop, PrintSettings

INSTRUCTIONS = """Printify: the user's own print server, in front of a printer they own (A4 by default).

Typical flow:
1. `printer_status` to see if the printer is online. Jobs sent while it's offline wait and print automatically when it's back.
2. Get a document into the user's library: `upload_file` (base64), `upload_from_url` (public http/https link) or `create_text_document` (plain text / simple Markdown). Or reuse one from `list_files`.
3. Optional: `preview_print` shows an image of exactly what will print (check orientation/cropping).
4. `print_file` sends the job. Confirm with the user before printing many pages or copies.
5. `list_jobs` / `get_job` to follow it; `cancel_job` to stop it; `reprint_job` to print a past job again.

`printer_status` also says what the printer can do: `color` (false = prints in shades of grey) and `duplex`
(auto = prints both sides by itself, manual = the user turns the stack over, none = one side only).
Filters: "document" (clean scanned-paper look), "bw" (hard black/white), "photo" (auto contrast).
Paper sizes: A4, A5, B5, Letter, Legal.
"""

_user: contextvars.ContextVar[User | None] = contextvars.ContextVar("printify_mcp_user", default=None)


class McpAuth:
    def __init__(self, app: FastAPI, mcp_app: ASGIApp) -> None:
        self.app = app
        self.mcp_app = mcp_app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.mcp_app(scope, receive, send)
            return
        headers = dict(scope.get("headers") or [])
        raw = headers.get(b"authorization")
        header = raw.decode("latin1") if raw else None

        def _auth():
            with self.app.state.sessions() as db:
                user, _tok = authenticate(db, header, open_access=self.app.state.settings.auth == "none")
                db.expunge(user)
                return user

        try:
            user = await anyio.to_thread.run_sync(_auth)
        except AppError as exc:
            await error_response(exc.status_code, exc.code, exc.message)(scope, receive, send)
            return
        child = dict(scope)
        child["path"] = "/"
        child["raw_path"] = b"/"
        child["root_path"] = ""
        tok = _user.set(user)
        try:
            await self.mcp_app(child, receive, send)
        finally:
            _user.reset(tok)


def create_mcp(app: FastAPI) -> tuple[FastMCP, ASGIApp]:
    mcp = FastMCP(
        name="Printify",
        instructions=INSTRUCTIONS,
        stateless_http=True,
        streamable_http_path="/",
        transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
    )

    def need_user() -> User:
        u = _user.get()
        if u is None:
            raise ToolError("Not authenticated.")
        return u

    async def run(fn, *args):
        """Run blocking DB/render work in a thread; turn AppErrors into tool errors."""
        def wrapped():
            try:
                return fn(*args)
            except AppError as exc:
                raise ToolError(exc.message) from exc
        return await anyio.to_thread.run_sync(wrapped)

    def settings_from(**kw) -> PrintSettings:
        crop = kw.pop("crop", None)
        data = {k: v for k, v in kw.items() if v is not None}
        if crop:
            data["crop"] = Crop.model_validate(crop)
        try:
            return PrintSettings.model_validate(data)
        except ValueError as exc:
            raise ToolError(f"Invalid print settings: {exc}") from exc

    @mcp.tool()
    async def printer_status() -> dict[str, Any]:
        """Is the printer online? Also shows its message (e.g. out of paper) and how many of the user's jobs are waiting."""
        user = need_user()

        def go():
            st = app.state.printer.status.to_dict()
            with app.state.sessions() as db:
                st["my_active_jobs"] = len(db.scalars(
                    select(Job.id).where(Job.user_id == user.id, Job.status.in_(ACTIVE_STATUSES))).all())
            return {k: st[k] for k in ("state", "online", "message", "label", "model", "color", "duplex",
                                       "queued_jobs", "my_active_jobs")}
        return await run(go)

    @mcp.tool()
    async def list_files(query: str = "", limit: int = 20) -> dict[str, Any]:
        """The user's document library, newest first. `query` filters by name."""
        user = need_user()

        def go():
            with app.state.sessions() as db:
                stmt = select(File).where(File.user_id == user.id)
                if query.strip():
                    stmt = stmt.where(File.name.ilike(f"%{query.strip()}%"))
                rows = db.scalars(stmt.order_by(File.created_at.desc()).limit(max(1, min(limit, 100)))).all()
                return {"files": [file_out(f) for f in rows]}
        return await run(go)

    @mcp.tool()
    async def upload_file(filename: str, content_base64: str) -> dict[str, Any]:
        """Add a PDF or image (JPEG/PNG/HEIC/WebP) to the user's library from base64 data. Returns the file (use its id with print_file)."""
        user = need_user()
        try:
            data = base64.b64decode(content_base64, validate=False)
        except (binascii.Error, ValueError) as exc:
            raise ToolError(f"content_base64 is not valid base64: {exc}") from exc
        if not data:
            raise ToolError("The file is empty.")
        if len(data) > app.state.settings.max_upload_mb * 1024 * 1024:
            raise ToolError("File too large.")

        def go():
            with app.state.sessions() as db:
                return file_out(app.state.store.add_bytes(db, db.get(User, user.id), filename, data, "mcp"))
        return await run(go)

    @mcp.tool()
    async def upload_from_url(url: str, filename: str = "") -> dict[str, Any]:
        """Download a PDF or image from a public http(s) link into the user's library."""
        user = need_user()

        class _Req:  # fetch_url_to_file only needs request.app
            pass
        req = _Req()
        req.app = app  # type: ignore[attr-defined]

        def go():
            with app.state.sessions() as db:
                return file_out(fetch_url_to_file(req, db, db.get(User, user.id), url, filename, "mcp"))
        return await run(go)

    @mcp.tool()
    async def create_text_document(title: str, text: str, font_size: float = 11, paper: Literal["A4", "A5", "B5", "Letter", "Legal"] = "A4") -> dict[str, Any]:
        """Make a printable PDF from text. Supports simple Markdown: '# ' headings and '- ' / '1. ' lists. Returns the file."""
        user = need_user()

        def go():
            pdf = render.text_to_pdf(title, text, font_size, paper)
            with app.state.sessions() as db:
                return file_out(app.state.store.add_bytes(db, db.get(User, user.id), (title.strip() or "Note")[:180] + ".pdf", pdf, "mcp"))
        return await run(go)

    def _file(db, user: User, file_id: str) -> File:
        return app.state.store.get_file(db, user, file_id.strip())

    @mcp.tool()
    async def merge_files(file_ids: list[str], name: str = "") -> dict[str, Any]:
        """Join PDFs and photos from the library, in this order, into one new PDF (colour kept).
        Returns the new file, which can then be printed or downloaded in the app."""
        user = need_user()

        def go():
            with app.state.sessions() as db:
                u = db.get(User, user.id)
                rows = [_file(db, u, fid) for fid in file_ids[:100]]
                if not rows:
                    raise ValueError("Give at least one file id")
                return file_out(app.state.store.merge(db, u, rows, name))
        return await run(go)

    @mcp.tool(structured_output=False)
    async def preview_print(
        file_id: str,
        sheet: int = 1,
        pages: str | None = None,
        paper: Literal["A4", "A5", "B5", "Letter", "Legal"] = "A4",
        orientation: Literal["auto", "portrait", "landscape"] = "auto",
        fit: Literal["fit", "fill", "actual"] = "fit",
        nup: Literal[1, 2, 4] = 1,
        rotate: Literal[0, 90, 180, 270] = 0,
        filter: Literal["none", "document", "bw", "photo"] = "none",
        brightness: int = 0,
        contrast: int = 0,
        margin_mm: float = 5,
        crop: dict[str, float] | None = None,
    ) -> list:
        """Image of sheet `sheet` (1-based) exactly as it would print with these settings, plus the total sheet count."""
        user = need_user()
        s = settings_from(pages=pages, paper=paper, orientation=orientation, fit=fit, nup=nup, rotate=rotate,
                          filter=filter, brightness=brightness, contrast=contrast, margin_mm=margin_mm, crop=crop)

        def go():
            with app.state.sessions() as db:
                f = _file(db, user, file_id)
                return app.state.store.preview(f, s, max(sheet, 1) - 1, 700)
        png, sheets = await run(go)
        return [
            TextContent(type="text", text=f"Sheet {min(max(sheet, 1), sheets)} of {sheets}."),
            ImageContent(type="image", data=base64.b64encode(png).decode(), mimeType="image/png"),
        ]

    @mcp.tool()
    async def print_file(
        file_id: str,
        copies: int = 1,
        pages: str | None = None,
        paper: Literal["A4", "A5", "B5", "Letter", "Legal"] = "A4",
        orientation: Literal["auto", "portrait", "landscape"] = "auto",
        fit: Literal["fit", "fill", "actual"] = "fit",
        nup: Literal[1, 2, 4] = 1,
        rotate: Literal[0, 90, 180, 270] = 0,
        filter: Literal["none", "document", "bw", "photo"] = "none",
        brightness: int = 0,
        contrast: int = 0,
        margin_mm: float = 5,
        crop: dict[str, float] | None = None,
        toner_save: bool = False,
        manual_duplex: bool = False,
        title: str = "",
        save: bool = False,
    ) -> dict[str, Any]:
        """Print a file from the library. pages: '1-3,5' (empty = all). nup: pages per sheet.
        crop: fractions cut from each edge, e.g. {"left":0.1,"top":0,"right":0.1,"bottom":0}.
        manual_duplex: print on both sides (see duplex in printer_status; ignored when it's none).
        toner_save: lighter, draft-quality print. save: pin the job to the user's Saved list.
        If the printer is offline the job waits and prints when it comes back."""
        user = need_user()
        s = settings_from(copies=copies, pages=pages, paper=paper, orientation=orientation, fit=fit, nup=nup,
                          rotate=rotate, filter=filter, brightness=brightness, contrast=contrast,
                          margin_mm=margin_mm, crop=crop, toner_save=toner_save, manual_duplex=manual_duplex)

        def go():
            with app.state.sessions() as db:
                u = db.get(User, user.id)
                f = _file(db, u, file_id)
                job = app.state.store.create_job(db, u, f, s, title=title, source="mcp", saved=save)
                app.state.worker.wake.set()
                out = job_out(job)
                out["printer"] = app.state.printer.status.state
                return out
        return await run(go)

    @mcp.tool()
    async def list_jobs(status: Literal["", "active", "queued", "sent", "printing", "done", "failed", "cancelled"] = "", saved_only: bool = False, limit: int = 20) -> dict[str, Any]:
        """The user's print jobs, newest first. status 'active' = waiting or printing."""
        user = need_user()

        def go():
            with app.state.sessions() as db:
                stmt = select(Job).where(Job.user_id == user.id)
                if status == "active":
                    stmt = stmt.where(Job.status.in_(ACTIVE_STATUSES))
                elif status:
                    stmt = stmt.where(Job.status == status)
                if saved_only:
                    stmt = stmt.where(Job.saved.is_(True))
                rows = db.scalars(stmt.order_by(Job.created_at.desc()).limit(max(1, min(limit, 100)))).all()
                return {"jobs": [job_out(j) for j in rows]}
        return await run(go)

    @mcp.tool()
    async def get_job(job_id: str) -> dict[str, Any]:
        """One job's status: queued (waiting for printer), sent, printing, done, failed or cancelled."""
        user = need_user()

        def go():
            with app.state.sessions() as db:
                return job_out(app.state.store.get_job(db, user, job_id.strip()))
        return await run(go)

    @mcp.tool()
    async def cancel_job(job_id: str) -> dict[str, Any]:
        """Cancel a job that is waiting or printing."""
        user = need_user()

        def go():
            with app.state.sessions() as db:
                job = app.state.store.get_job(db, user, job_id.strip())
                app.state.worker.cancel(db, job)
                return job_out(job)
        return await run(go)

    @mcp.tool()
    async def reprint_job(job_id: str, copies: int | None = None) -> dict[str, Any]:
        """Print a past job again with the same settings (optionally a different number of copies)."""
        user = need_user()

        def go():
            with app.state.sessions() as db:
                u = db.get(User, user.id)
                old = app.state.store.get_job(db, u, job_id.strip())
                s = PrintSettings.model_validate(old.settings)
                if copies:
                    s.copies = max(1, min(int(copies), 99))
                f = db.get(File, old.file_id) if old.file_id else None
                job = app.state.store.create_job(db, u, f, s, title=old.title, source="mcp", from_job=old)
                app.state.worker.wake.set()
                return job_out(job)
        return await run(go)

    return mcp, McpAuth(app, mcp.streamable_http_app())
