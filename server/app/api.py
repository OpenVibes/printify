from __future__ import annotations

import ipaddress
import json
import os
import socket
from typing import Any, Iterator
from urllib.parse import quote, urlparse

import httpx
from fastapi import APIRouter, Depends, File as UploadField, Form, Query, Request, Response, UploadFile
from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app import render
from app.auth import (
    authenticate,
    check_password_rules,
    hash_password,
    issue_token,
    normalize_email,
    verify_password,
)
from app.db import ACTIVE_STATUSES, File, Job, Token, User
from app.errors import AppError
from app.render import PrintSettings

router = APIRouter(prefix="/api/v1")


# ---------------------------------------------------------------- deps


def get_db(request: Request) -> Iterator[Session]:
    with request.app.state.sessions() as db:
        yield db


def current(request: Request, db: Session = Depends(get_db)) -> tuple[User, Token]:
    return authenticate(db, request.headers.get("Authorization"), open_access=request.app.state.settings.auth == "none")


def current_user(auth: tuple[User, Token] = Depends(current)) -> User:
    return auth[0]


def store(request: Request):
    return request.app.state.store


# ---------------------------------------------------------------- serializers


def user_out(u: User) -> dict[str, Any]:
    return {"id": u.id, "email": u.email, "name": u.name, "is_admin": u.is_admin, "created_at": u.created_at}


def file_out(f: File) -> dict[str, Any]:
    return {
        "id": f.id, "name": f.name, "kind": f.kind, "mime": f.mime, "size": f.size,
        "page_count": f.page_count, "width": f.width, "height": f.height,
        "source": f.source, "created_at": f.created_at,
    }


def job_out(j: Job) -> dict[str, Any]:
    return {
        "id": j.id, "file_id": j.file_id, "title": j.title, "status": j.status, "message": j.message,
        "settings": j.settings, "summary": render.summarize_settings(PrintSettings.model_validate(j.settings)),
        "sheets": j.sheets, "copies": j.copies, "sheets_done": j.sheets_done, "source": j.source,
        "saved": j.saved, "created_at": j.created_at, "submitted_at": j.submitted_at,
        "finished_at": j.finished_at, "cups_job_id": j.cups_job_id,
    }


def key_out(t: Token) -> dict[str, Any]:
    return {"id": t.id, "name": t.name, "prefix": t.prefix, "created_at": t.created_at, "last_used_at": t.last_used_at}


# ---------------------------------------------------------------- health / printer


@router.get("/health")
def health(request: Request):
    st = request.app.state.printer.status
    return {"ok": True, "version": request.app.state.settings.app_version, "printer": st.state}


@router.get("/printer")
def printer_status(request: Request, user: User = Depends(current_user)):
    st = request.app.state.printer.status.to_dict()
    with request.app.state.sessions() as db:
        st["my_active_jobs"] = db.scalar(
            select(func.count()).select_from(Job).where(Job.user_id == user.id, Job.status.in_(ACTIVE_STATUSES))
        )
    return st


# ---------------------------------------------------------------- auth


class RegisterIn(BaseModel):
    email: str
    password: str
    name: str = ""
    device: str = Field("", max_length=120)


class LoginIn(BaseModel):
    email: str
    password: str
    device: str = Field("", max_length=120)


@router.get("/auth/config")
def auth_config(request: Request, db: Session = Depends(get_db)):
    cfg = request.app.state.settings
    users = db.scalar(select(func.count()).select_from(User))
    return {"auth": "none" if cfg.auth == "none" else "accounts",
            "registration_open": cfg.allow_registration or users == 0, "has_users": users > 0,
            "version": cfg.app_version}


@router.post("/auth/register")
def register(body: RegisterIn, request: Request, db: Session = Depends(get_db)):
    cfg = request.app.state.settings
    users = db.scalar(select(func.count()).select_from(User))
    if not cfg.allow_registration and users > 0:
        raise AppError(403, "registration_closed", "Registration is closed on this server.")
    email = normalize_email(body.email)
    check_password_rules(body.password)
    if db.scalar(select(User).where(User.email == email)):
        raise AppError(409, "email_taken", "An account with this email already exists. Sign in instead.")
    user = User(email=email, name=body.name.strip()[:120] or email.split("@")[0],
                password_hash=hash_password(body.password), is_admin=users == 0)
    db.add(user)
    db.flush()
    raw, _ = issue_token(db, user, "session", body.device or "app", cfg.session_days)
    db.commit()
    return {"token": raw, "user": user_out(user)}


@router.post("/auth/login")
def login(body: LoginIn, request: Request, db: Session = Depends(get_db)):
    cfg = request.app.state.settings
    throttle = request.app.state.throttle
    email = (body.email or "").strip().lower()
    throttle.check(email)
    user = db.scalar(select(User).where(User.email == email))
    if user is None or not verify_password(user.password_hash, body.password):
        throttle.fail(email)
        raise AppError(401, "bad_credentials", "Wrong email or password.")
    throttle.reset(email)
    raw, _ = issue_token(db, user, "session", body.device or "app", cfg.session_days)
    db.commit()
    return {"token": raw, "user": user_out(user)}


@router.post("/auth/logout")
def logout(auth=Depends(current), db: Session = Depends(get_db)):
    _user, tok = auth
    row = db.get(Token, tok.id)
    if row is not None and row.kind == "session":
        db.delete(row)
        db.commit()
    return {"ok": True}


@router.get("/auth/me")
def me(user: User = Depends(current_user)):
    return user_out(user)


class PasswordIn(BaseModel):
    current_password: str
    new_password: str


@router.post("/auth/password")
def change_password(body: PasswordIn, auth=Depends(current), db: Session = Depends(get_db)):
    user, tok = auth
    if tok.kind == "open":
        raise AppError(400, "no_accounts", "This server has no sign-in, so there's no password to change.")
    user = db.get(User, user.id)
    if not verify_password(user.password_hash, body.current_password):
        raise AppError(401, "bad_credentials", "Current password is wrong.")
    check_password_rules(body.new_password)
    user.password_hash = hash_password(body.new_password)
    # Sign out every other session.
    for t in db.scalars(select(Token).where(Token.user_id == user.id, Token.kind == "session", Token.id != tok.id)):
        db.delete(t)
    db.commit()
    return {"ok": True}


# ---------------------------------------------------------------- API keys (AI / MCP)


class KeyIn(BaseModel):
    name: str = Field("AI assistant", max_length=120)


@router.get("/keys")
def list_keys(user: User = Depends(current_user), db: Session = Depends(get_db)):
    rows = db.scalars(select(Token).where(Token.user_id == user.id, Token.kind == "api").order_by(Token.created_at.desc()))
    return {"keys": [key_out(t) for t in rows]}


@router.post("/keys")
def create_key(body: KeyIn, user: User = Depends(current_user), db: Session = Depends(get_db)):
    raw, row = issue_token(db, user, "api", body.name.strip() or "AI assistant")
    db.commit()
    return {"key": raw, **key_out(row)}


@router.delete("/keys/{key_id}")
def delete_key(key_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    row = db.get(Token, key_id)
    if row is None or row.user_id != user.id or row.kind != "api":
        raise AppError(404, "not_found", "Key not found.")
    db.delete(row)
    db.commit()
    return {"ok": True}


# ---------------------------------------------------------------- files


async def _save_upload(request: Request, up: UploadFile) -> str:
    st = request.app.state.store
    limit = request.app.state.settings.max_upload_mb * 1024 * 1024
    p = st.tmp_path()
    total = 0
    with open(p, "wb") as fh:
        while chunk := await up.read(1024 * 1024):
            total += len(chunk)
            if total > limit:
                fh.close()
                os.unlink(p)
                raise AppError(413, "too_large", f"Files can be at most {limit // (1024 * 1024)} MB.")
            fh.write(chunk)
    if total == 0:
        os.unlink(p)
        raise AppError(400, "empty_file", "The file is empty.")
    return p


@router.post("/files")
async def upload_files(
    request: Request,
    files: list[UploadFile] = UploadField(...),
    combine: bool = Form(False),
    name: str = Form(""),
    source: str = Form("app"),
    auth=Depends(current),
):
    """Upload one or more files. With combine=true, several photos become one PDF."""
    user = auth[0]
    st = request.app.state.store
    paths = []
    try:
        for up in files:
            paths.append((await _save_upload(request, up), up.filename or "upload"))
        with request.app.state.sessions() as db:
            if combine and len(paths) > 1:
                try:
                    pdf = render.images_to_pdf([p for p, _ in paths])
                except render.RenderError as exc:
                    raise AppError(415, "unsupported_file", str(exc))
                title = name.strip() or f"{len(paths)} photos"
                row = st.add_bytes(db, user, title if title.lower().endswith(".pdf") else title + ".pdf", pdf, "photos")
                out = [file_out(row)]
            else:
                out = []
                single = len(paths) == 1
                pending = list(paths)
                for p, fname in pending:
                    title = (name.strip() or fname) if single else fname
                    paths = [x for x in paths if x[0] != p]  # add_file owns (moves or deletes) it now
                    out.append(file_out(st.add_file(db, user, title, p, source[:16])))
            return {"files": out}
    finally:
        for p, _ in paths:
            if os.path.exists(p):
                os.unlink(p)


class TextIn(BaseModel):
    title: str = Field("", max_length=200)
    text: str = Field(..., max_length=500_000)
    font_size: float = 11
    paper: str = "A4"


@router.post("/files/text")
def create_text(body: TextIn, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    if not body.text.strip() and not body.title.strip():
        raise AppError(400, "empty", "Write something to print.")
    pdf = render.text_to_pdf(body.title, body.text, body.font_size, body.paper)
    name = (body.title.strip() or "Note")[:180] + ".pdf"
    return file_out(request.app.state.store.add_bytes(db, user, name, pdf, "text"))


class UrlIn(BaseModel):
    url: str
    name: str = ""


def check_public_url(url: str) -> None:
    """Server-side fetches may only reach public internet hosts."""
    u = urlparse(url)
    if u.scheme not in ("http", "https") or not u.hostname:
        raise AppError(400, "bad_url", "Only http(s) links can be fetched.")
    try:
        infos = socket.getaddrinfo(u.hostname, None)
    except socket.gaierror:
        raise AppError(400, "bad_url", "That host doesn't resolve.")
    for info in infos:
        ip = ipaddress.ip_address(info[4][0])
        if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved or ip.is_multicast or ip in ipaddress.ip_network("100.64.0.0/10"):
            raise AppError(400, "bad_url", "Links to private or local addresses can't be fetched.")


def fetch_url_to_file(request: Request, db: Session, user: User, url: str, name: str, source: str) -> File:
    check_public_url(url)
    st = request.app.state.store
    limit = request.app.state.settings.max_url_fetch_mb * 1024 * 1024
    p = st.tmp_path()
    try:
        with httpx.stream("GET", url, follow_redirects=False, timeout=30,
                          headers={"User-Agent": "Printify/0.1"}) as r:
            if r.status_code in (301, 302, 303, 307, 308):
                raise AppError(400, "bad_url", "The link redirects; pass the final URL.")
            if r.status_code != 200:
                raise AppError(400, "fetch_failed", f"The link returned HTTP {r.status_code}.")
            total = 0
            with open(p, "wb") as fh:
                for chunk in r.iter_bytes():
                    total += len(chunk)
                    if total > limit:
                        raise AppError(413, "too_large", "That file is too big.")
                    fh.write(chunk)
    except httpx.HTTPError as exc:
        os.unlink(p)
        raise AppError(400, "fetch_failed", f"Couldn't download: {exc}")
    except AppError:
        if os.path.exists(p):
            os.unlink(p)
        raise
    fname = name.strip() or os.path.basename(urlparse(url).path) or "download"
    return st.add_file(db, user, fname, p, source)


@router.post("/files/url")
def upload_url(body: UrlIn, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    return file_out(fetch_url_to_file(request, db, user, body.url, body.name, "api"))


@router.get("/files")
def list_files(
    user: User = Depends(current_user),
    db: Session = Depends(get_db),
    q: str = "",
    limit: int = Query(100, ge=1, le=500),
    offset: int = Query(0, ge=0),
):
    stmt = select(File).where(File.user_id == user.id)
    if q.strip():
        stmt = stmt.where(File.name.ilike(f"%{q.strip()}%"))
    rows = db.scalars(stmt.order_by(File.created_at.desc()).limit(limit).offset(offset)).all()
    return {"files": [file_out(f) for f in rows]}


@router.get("/files/{file_id}")
def get_file(file_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    return file_out(store(request).get_file(db, user, file_id))


class RenameIn(BaseModel):
    name: str = Field(..., min_length=1, max_length=200)


@router.patch("/files/{file_id}")
def rename_file(file_id: str, body: RenameIn, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    row = store(request).get_file(db, user, file_id)
    row.name = body.name.strip()
    db.commit()
    return file_out(row)


@router.delete("/files/{file_id}")
def delete_file(file_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    st = store(request)
    st.delete_file(db, st.get_file(db, user, file_id))
    return {"ok": True}


def attachment(name: str) -> dict[str, str]:
    """Content-Disposition that survives non-ASCII names (RFC 6266 / 5987)."""
    ascii_name = "".join(c if 32 <= ord(c) < 127 and c not in '"\\' else "_" for c in name) or "file"
    return {"Content-Disposition": f"attachment; filename=\"{ascii_name}\"; filename*=UTF-8''{quote(name)}",
            "Access-Control-Expose-Headers": "Content-Disposition, X-Sheets"}


def with_ext(name: str, ext: str) -> str:
    stem = os.path.splitext(name)[0] if "." in name[-6:] else name
    return f"{stem}{ext}"


@router.get("/files/{file_id}/download")
def download_file(file_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    row = store(request).get_file(db, user, file_id)
    with open(row.path, "rb") as fh:
        data = fh.read()
    return Response(data, media_type=row.mime, headers=attachment(row.name))


@router.get("/files/{file_id}/thumb.png")
def thumb(file_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    st = store(request)
    return Response(st.thumbnail(st.get_file(db, user, file_id)), media_type="image/png",
                    headers={"Cache-Control": "private, max-age=86400"})


@router.get("/files/{file_id}/page.png")
def page_png(
    file_id: str, request: Request, page: int = Query(1, ge=1), w: int = Query(1080, ge=32, le=2400),
    user: User = Depends(current_user), db: Session = Depends(get_db),
):
    row = store(request).get_file(db, user, file_id)
    if page > row.page_count:
        raise AppError(404, "not_found", "No such page.")
    try:
        data = render.render_page_png(row.path, row.kind, page - 1, w)
    except render.RenderError as exc:
        raise AppError(422, "render_failed", str(exc))
    return Response(data, media_type="image/png", headers={"Cache-Control": "private, max-age=86400"})


def parse_settings(raw: str | None) -> PrintSettings:
    try:
        return PrintSettings.model_validate(json.loads(raw) if raw else {})
    except ValueError as exc:
        raise AppError(422, "invalid_settings", f"Invalid print settings: {exc}")


@router.get("/files/{file_id}/preview.png")
def preview(
    file_id: str, request: Request, settings: str = "", sheet: int = Query(1, ge=1), w: int = Query(900, ge=64, le=2000),
    user: User = Depends(current_user), db: Session = Depends(get_db),
):
    """Exactly what will print: sheet N of the output for these settings."""
    st = store(request)
    row = st.get_file(db, user, file_id)
    s = parse_settings(settings)
    png, sheets = st.preview(row, s, sheet - 1, w)
    return Response(png, media_type="image/png", headers={"X-Sheets": str(sheets), "Access-Control-Expose-Headers": "X-Sheets"})


# ---------------------------------------------------------------- export, save, merge


@router.get("/files/{file_id}/export.pdf")
def export_pdf(
    file_id: str, request: Request, settings: str = "",
    user: User = Depends(current_user), db: Session = Depends(get_db),
):
    """The file with these edits applied, as a colour PDF (crop, rotate, pages, layout, filters)."""
    st = store(request)
    row = st.get_file(db, user, file_id)
    pdf, sheets = st.export_pdf(row, parse_settings(settings))
    h = attachment(with_ext(row.name, ".pdf"))
    h["X-Sheets"] = str(sheets)
    return Response(pdf, media_type="application/pdf", headers=h)


@router.get("/files/{file_id}/export.png")
def export_png(
    file_id: str, request: Request, settings: str = "", sheet: int = Query(1, ge=1), dpi: int = Query(200, ge=50, le=300),
    user: User = Depends(current_user), db: Session = Depends(get_db),
):
    """Sheet N of the edited file as a colour PNG. X-Sheets says how many there are."""
    st = store(request)
    row = st.get_file(db, user, file_id)
    png, sheets = st.export_png(row, parse_settings(settings), sheet - 1, dpi)
    n = min(sheet, sheets)
    stem = os.path.splitext(row.name)[0]
    h = attachment(f"{stem}.png" if sheets == 1 else f"{stem} {n}.png")
    h["X-Sheets"] = str(sheets)
    return Response(png, media_type="image/png", headers=h)


class SaveEditedIn(BaseModel):
    settings: PrintSettings = Field(default_factory=PrintSettings)
    name: str = Field("", max_length=200)


@router.post("/files/{file_id}/save-edited")
def save_edited(file_id: str, body: SaveEditedIn, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    """Keep the edited version as a new PDF in the library. The original stays as it is."""
    st = store(request)
    row = st.get_file(db, user, file_id)
    return file_out(st.save_edited(db, user, row, body.settings, body.name))


class MergeIn(BaseModel):
    file_ids: list[str] = Field(..., min_length=1, max_length=100)
    name: str = Field("", max_length=200)


@router.post("/files/merge")
def merge_files(body: MergeIn, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    """Join PDFs and photos, in the given order, into one new PDF. A file may appear more than once."""
    st = store(request)
    rows = [st.get_file(db, user, fid) for fid in body.file_ids]
    return file_out(st.merge(db, user, rows, body.name))


# ---------------------------------------------------------------- jobs


class JobIn(BaseModel):
    file_id: str
    settings: PrintSettings = Field(default_factory=PrintSettings)
    title: str = ""
    save: bool = False


@router.post("/jobs")
def create_job(body: JobIn, request: Request, auth=Depends(current), db: Session = Depends(get_db)):
    user, tok = auth
    st = store(request)
    f = st.get_file(db, user, body.file_id)
    job = st.create_job(db, user, f, body.settings, title=body.title, saved=body.save,
                        source="api" if tok.kind == "api" else "app")
    request.app.state.worker.wake.set()
    return job_out(job)


@router.get("/jobs")
def list_jobs(
    user: User = Depends(current_user), db: Session = Depends(get_db),
    status: str = "", saved: bool | None = None,
    limit: int = Query(50, ge=1, le=500), offset: int = Query(0, ge=0),
):
    stmt = select(Job).where(Job.user_id == user.id)
    if status == "active":
        stmt = stmt.where(Job.status.in_(ACTIVE_STATUSES))
    elif status:
        stmt = stmt.where(Job.status == status)
    if saved is not None:
        stmt = stmt.where(Job.saved == saved)
    rows = db.scalars(stmt.order_by(Job.created_at.desc()).limit(limit).offset(offset)).all()
    return {"jobs": [job_out(j) for j in rows]}


@router.get("/jobs/{job_id}")
def get_job(job_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    return job_out(store(request).get_job(db, user, job_id))


@router.post("/jobs/{job_id}/cancel")
def cancel_job(job_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    job = store(request).get_job(db, user, job_id)
    request.app.state.worker.cancel(db, job)
    return job_out(job)


class ReprintIn(BaseModel):
    copies: int | None = Field(None, ge=1, le=99)


@router.post("/jobs/{job_id}/reprint")
def reprint(job_id: str, request: Request, body: ReprintIn | None = None, auth=Depends(current), db: Session = Depends(get_db)):
    user, tok = auth
    st = store(request)
    old = st.get_job(db, user, job_id)
    s = PrintSettings.model_validate(old.settings)
    if body and body.copies:
        s.copies = body.copies
    f = db.get(File, old.file_id) if old.file_id else None
    job = st.create_job(db, user, f, s, title=old.title, from_job=old,
                        source="api" if tok.kind == "api" else "app")
    request.app.state.worker.wake.set()
    return job_out(job)


class JobPatch(BaseModel):
    saved: bool | None = None
    title: str | None = Field(None, max_length=255)


@router.patch("/jobs/{job_id}")
def patch_job(job_id: str, body: JobPatch, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    job = store(request).get_job(db, user, job_id)
    if body.saved is not None:
        job.saved = body.saved
    if body.title:
        job.title = body.title.strip()
    db.commit()
    return job_out(job)


@router.delete("/jobs/{job_id}")
def delete_job(job_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    st = store(request)
    st.delete_job(db, st.get_job(db, user, job_id))
    return {"ok": True}


@router.get("/jobs/{job_id}/output.pdf")
def job_pdf(job_id: str, request: Request, user: User = Depends(current_user), db: Session = Depends(get_db)):
    job = store(request).get_job(db, user, job_id)
    if not os.path.exists(job.output_path):
        raise AppError(404, "not_found", "The print file is gone.")
    with open(job.output_path, "rb") as fh:
        return Response(fh.read(), media_type="application/pdf", headers=attachment(with_ext(job.title or "Printify job", ".pdf")))
