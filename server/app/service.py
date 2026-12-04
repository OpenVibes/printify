"""Files, jobs and the background worker that feeds the printer."""

from __future__ import annotations

import collections
import hashlib
import json
import logging
import os
import re
import shutil
import tempfile
import threading
from typing import Any, Callable

import fitz
from sqlalchemy import select
from sqlalchemy.orm import Session, sessionmaker

from app import render
from app.config import Settings
from app.db import ACTIVE_STATUSES, File, Job, User, now
from app.errors import AppError
from app.ipp import IppError
from app.printer import Printer, friendly_message
from app.render import PrintSettings, RenderError

log = logging.getLogger("printify")


def safe_name(name: str, default: str = "document") -> str:
    name = os.path.basename((name or "").replace("\\", "/")).strip()
    name = re.sub(r"[\x00-\x1f]", "", name)[:200]
    return name or default


class Store:
    def __init__(self, cfg: Settings) -> None:
        self.cfg = cfg
        self.root = cfg.data_dir
        for d in ("files", "jobs", "thumbs", "tmp"):
            os.makedirs(os.path.join(self.root, d), exist_ok=True)
        self._preview_cache: collections.OrderedDict[str, tuple[bytes, int]] = collections.OrderedDict()
        self._cache_lock = threading.Lock()
        # Does the printer print colour? Set by the app to follow the live printer status.
        self.color: Callable[[], bool] = lambda: False

    # ------------------------------------------------------------ files

    def tmp_path(self, suffix: str = "") -> str:
        fd, p = tempfile.mkstemp(dir=os.path.join(self.root, "tmp"), suffix=suffix)
        os.close(fd)
        return p

    def add_file(self, db: Session, user: User, name: str, tmp_path: str, source: str = "app") -> File:
        """Adopt an uploaded temp file: probe it, move it under the user's folder, record it."""
        try:
            info = render.probe(tmp_path)
        except RenderError as exc:
            os.unlink(tmp_path)
            raise AppError(415, "unsupported_file", f"{exc} Printify takes PDFs and images (JPEG, PNG, HEIC, WebP...).")
        row = File(user_id=user.id, name=safe_name(name), source=source, size=os.path.getsize(tmp_path), path="", **info)
        ext = ".pdf" if info["kind"] == "pdf" else os.path.splitext(row.name)[1].lower()[:8] or ".img"
        folder = os.path.join(self.root, "files", user.id)
        os.makedirs(folder, exist_ok=True)
        db.add(row)
        db.flush()
        dest = os.path.join(folder, row.id + ext)
        shutil.move(tmp_path, dest)
        row.path = dest
        if info["kind"] == "pdf" and not row.name.lower().endswith(".pdf"):
            row.name += ".pdf"
        db.commit()
        return row

    def add_bytes(self, db: Session, user: User, name: str, data: bytes, source: str) -> File:
        p = self.tmp_path()
        with open(p, "wb") as fh:
            fh.write(data)
        return self.add_file(db, user, name, p, source)

    def get_file(self, db: Session, user: User, file_id: str) -> File:
        row = db.get(File, file_id)
        if row is None or row.user_id != user.id:
            raise AppError(404, "not_found", "File not found.")
        return row

    def delete_file(self, db: Session, row: File) -> None:
        for p in (row.path, self.thumb_path(row.id)):
            try:
                os.unlink(p)
            except OSError:
                pass
        db.delete(row)
        db.commit()

    def thumb_path(self, file_id: str) -> str:
        return os.path.join(self.root, "thumbs", file_id + ".png")

    def thumbnail(self, row: File) -> bytes:
        p = self.thumb_path(row.id)
        if os.path.exists(p):
            with open(p, "rb") as fh:
                return fh.read()
        data = render.render_page_png(row.path, row.kind, 0, 360)
        with open(p, "wb") as fh:
            fh.write(data)
        return data

    # ------------------------------------------------------------ preview

    def preview(self, row: File, s: PrintSettings, sheet: int, width: int) -> tuple[bytes, int]:
        color = self.color()
        key = hashlib.sha256(
            json.dumps([row.id, row.size, s.model_dump(), sheet, width, color], sort_keys=True).encode()
        ).hexdigest()
        with self._cache_lock:
            hit = self._preview_cache.get(key)
            if hit:
                self._preview_cache.move_to_end(key)
                return hit
        try:
            res = render.render(row.path, row.kind, s, dpi=self.cfg.preview_dpi, only_sheet=sheet, color=color)
        except RenderError as exc:
            raise AppError(422, "render_failed", str(exc))
        png = render.pdf_page_png(res.pdf, 0, width, gray=not color)
        out = (png, res.sheets)
        with self._cache_lock:
            self._preview_cache[key] = out
            while len(self._preview_cache) > 200:
                self._preview_cache.popitem(last=False)
        return out

    # ------------------------------------------------------------ export

    def export_pdf(self, row: File, s: PrintSettings) -> tuple[bytes, int]:
        """The edited document in colour, whatever the printer can do."""
        try:
            res = render.render(row.path, row.kind, s, dpi=self.cfg.print_dpi, color=True)
        except RenderError as exc:
            raise AppError(422, "render_failed", str(exc))
        return res.pdf, res.sheets

    def export_png(self, row: File, s: PrintSettings, sheet: int, dpi: int) -> tuple[bytes, int]:
        try:
            res = render.render(row.path, row.kind, s, dpi=dpi, only_sheet=sheet, color=True)
            # Width in pixels for the requested dpi, on whichever side the sheet came out.
            with fitz.open(stream=res.pdf, filetype="pdf") as d:
                width_pt = d[0].rect.width
            png = render.pdf_page_png(res.pdf, 0, round(width_pt / 72 * dpi))
        except RenderError as exc:
            raise AppError(422, "render_failed", str(exc))
        return png, res.sheets

    def save_edited(self, db: Session, user: User, row: File, s: PrintSettings, name: str) -> File:
        pdf, _ = self.export_pdf(row, s)
        stem = os.path.splitext(row.name)[0]
        title = (name.strip() or f"{stem} (edited)")[:180]
        if not title.lower().endswith(".pdf"):
            title += ".pdf"
        return self.add_bytes(db, user, title, pdf, "edited")

    def merge(self, db: Session, user: User, rows: list[File], name: str) -> File:
        try:
            pdf = render.merge_files([(r.path, r.kind) for r in rows])
        except RenderError as exc:
            raise AppError(422, "render_failed", str(exc))
        title = (name.strip() or f"Merged {len(rows)} files")[:180]
        if not title.lower().endswith(".pdf"):
            title += ".pdf"
        return self.add_bytes(db, user, title, pdf, "merged")

    # ------------------------------------------------------------ jobs

    def job_pdf_path(self, job: Job) -> str:
        folder = os.path.join(self.root, "jobs", job.user_id)
        os.makedirs(folder, exist_ok=True)
        return os.path.join(folder, job.id + ".pdf")

    def create_job(
        self,
        db: Session,
        user: User,
        file: File | None,
        s: PrintSettings,
        *,
        title: str = "",
        source: str = "app",
        saved: bool = False,
        from_job: Job | None = None,
    ) -> Job:
        if file is not None:
            try:
                res = render.render(file.path, file.kind, s, dpi=self.cfg.print_dpi, color=self.color())
            except RenderError as exc:
                raise AppError(422, "render_failed", str(exc))
            pdf, sheets = res.pdf, res.sheets
        elif from_job is not None and os.path.exists(from_job.output_path):
            with open(from_job.output_path, "rb") as fh:
                pdf = fh.read()
            sheets = from_job.sheets
        else:
            raise AppError(404, "not_found", "The original file is gone, so this job can't be printed again.")
        job = Job(
            user_id=user.id,
            file_id=file.id if file else None,
            title=(title or (file.name if file else from_job.title if from_job else "Printify job"))[:255],
            settings_json=json.dumps(s.model_dump()),
            status="queued",
            message="Waiting for the printer",
            sheets=sheets,
            copies=s.copies,
            source=source,
            saved=saved,
        )
        db.add(job)
        db.flush()
        job.output_path = self.job_pdf_path(job)
        with open(job.output_path, "wb") as fh:
            fh.write(pdf)
        db.commit()
        return job

    def get_job(self, db: Session, user: User, job_id: str) -> Job:
        job = db.get(Job, job_id)
        if job is None or job.user_id != user.id:
            raise AppError(404, "not_found", "Job not found.")
        return job

    def delete_job(self, db: Session, job: Job) -> None:
        if job.status in ACTIVE_STATUSES:
            raise AppError(409, "job_active", "Cancel the job before deleting it.")
        try:
            os.unlink(job.output_path)
        except OSError:
            pass
        db.delete(job)
        db.commit()


class Worker:
    """Polls the printer, sends queued jobs when it's online and tracks CUPS job state."""

    def __init__(self, cfg: Settings, printer: Printer, sessions: sessionmaker) -> None:
        self.cfg = cfg
        self.printer = printer
        self.sessions = sessions
        self.wake = threading.Event()
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.listeners: list[Any] = []

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="printify-worker", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        self.wake.set()
        if self._thread:
            self._thread.join(timeout=5)

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                self.tick()
            except Exception:  # keep the loop alive
                log.exception("worker tick failed")
            self.wake.wait(self.cfg.poll_seconds)
            self.wake.clear()

    def tick(self) -> None:
        st = self.printer.refresh()
        printable = st.usb_connected and st.accepting and st.queue_state != "stopped" and st.state != "not_installed"
        with self.sessions() as db:
            active = db.scalars(
                select(Job).where(Job.status.in_(ACTIVE_STATUSES)).order_by(Job.created_at)
            ).all()
            for job in active:
                if job.status == "queued":
                    if not printable:
                        msg = "Waiting for the printer: " + st.message if st.state != "online" else "Waiting for the printer"
                        if job.message != msg:
                            job.message = msg
                        continue
                    self._submit(db, job)
                else:
                    self._track(db, job)
            db.commit()

    def _submit(self, db: Session, job: Job) -> None:
        try:
            with open(job.output_path, "rb") as fh:
                pdf = fh.read()
        except OSError:
            job.status, job.message, job.finished_at = "failed", "The print file is missing.", now()
            return
        s = PrintSettings.model_validate(job.settings)
        try:
            job.cups_job_id = self.printer.submit(pdf, job.title, s.copies, s.toner_save, s.manual_duplex, s.paper)
        except IppError as exc:
            job.message = f"Printer refused the job, retrying: {exc}"
            log.warning("submit %s failed: %s", job.id, exc)
            return
        job.status, job.message, job.submitted_at = "sent", "Sent to the printer", now()
        log.info("job %s -> cups %s", job.id, job.cups_job_id)

    def _track(self, db: Session, job: Job) -> None:
        if job.cups_job_id is None:
            job.status = "queued"
            return
        try:
            js = self.printer.job_state(job.cups_job_id)
        except IppError as exc:
            if exc.status == 0x0406:  # CUPS forgot it: assume it finished
                job.status, job.message, job.finished_at = "done", "Printed", now()
            return
        state = js["state"]
        if js["sheets"]:
            job.sheets_done = js["sheets"]
        if state in ("pending", "held"):
            job.status, job.message = "sent", "In the printer queue"
        elif state in ("processing", "stopped"):
            job.status = "printing"
            job.message = friendly_message(js["message"])
        elif state == "completed":
            job.status, job.message, job.finished_at = "done", "Printed", now()
            job.sheets_done = max(job.sheets_done, job.sheets * job.copies)
        elif state == "canceled":
            job.status, job.message, job.finished_at = "cancelled", "Cancelled", now()
        elif state == "aborted":
            job.status, job.finished_at = "failed", now()
            job.message = js["message"] or "The printer driver stopped the job."

    def cancel(self, db: Session, job: Job) -> None:
        if job.status not in ACTIVE_STATUSES:
            raise AppError(409, "not_active", "This job isn't waiting or printing.")
        if job.cups_job_id is not None:
            try:
                self.printer.cancel(job.cups_job_id)
            except IppError as exc:
                if exc.status != 0x0406:
                    raise AppError(502, "cancel_failed", f"Printer didn't cancel: {exc}")
        job.status, job.message, job.finished_at = "cancelled", "Cancelled", now()
        db.commit()
