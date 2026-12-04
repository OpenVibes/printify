"""Printer status (CUPS queue state, plus USB presence when USB ids are set) and job submission.
Works with any printer that has a CUPS queue on the server."""

from __future__ import annotations

import glob
import os
import re
import threading
import time
from dataclasses import asdict, dataclass, field
from typing import Any

from app.config import Settings
from app.ipp import ENUM, JOB_STATES, KEYWORD, PRINTER_STATES, CupsClient, IppError

# CUPS reasons worth showing to a person (suffixes -error/-warning/-report are stripped).
REASON_TEXT = {
    "media-empty": "Out of paper",
    "media-needed": "Load paper",
    "media-jam": "Paper jam",
    "cover-open": "Cover is open",
    "door-open": "Door is open",
    "toner-low": "Toner is low",
    "toner-empty": "Out of toner",
    "marker-supply-low": "Ink or toner is low",
    "marker-supply-empty": "Out of ink or toner",
    "marker-waste-almost-full": "Waste ink container is almost full",
    "marker-waste-full": "Waste ink container is full",
    "offline": "Printer is offline",
    "connecting-to-device": "Connecting to printer",
    "paused": "Queue is paused",
    "other": "Printer reported an error",
}


@dataclass
class PrinterStatus:
    state: str  # online | printing | offline | error | not_installed
    online: bool
    message: str
    usb_connected: bool
    queue_state: str = ""
    reasons: list[str] = field(default_factory=list)
    accepting: bool = False
    queued_jobs: int = 0
    name: str = ""
    label: str = ""
    model: str = ""
    color: bool = False  # can print in colour (previews are grey when it can't)
    duplex: str = "none"  # two-sided printing: auto (the printer turns the page), manual (you do), none
    checked_at: float = 0.0

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def usb_present(sysfs: str, vendor: str, product: str) -> bool:
    """Is the printer plugged in? With no USB ids configured (the usual case, and always for
    network printers) there's nothing to check, so the CUPS queue state decides alone."""
    vendor, product = vendor.strip().lower(), product.strip().lower()
    if not vendor:
        return True
    for dev in glob.glob(os.path.join(sysfs, "*")):
        try:
            with open(os.path.join(dev, "idVendor")) as fv, open(os.path.join(dev, "idProduct")) as fp:
                if fv.read().strip().lower() == vendor and (not product or fp.read().strip().lower() == product):
                    return True
        except OSError:
            continue
    return False


def friendly_message(msg: str) -> str:
    """CUPS filter chatter ("cfFilterGhostscript: Rendering completed") -> words for people."""
    m = (msg or "").strip()
    low = m.lower()
    if not m:
        return "Printing"
    if "waiting for printer" in low or "printer not connected" in low or "waiting for device" in low:
        return "Waiting for the printer to respond. Is it on?"
    if "paper" in low and ("out" in low or "empty" in low or "load" in low):
        return "Out of paper. Load paper to continue."
    if "jam" in low:
        return "Paper jam"
    if "cover" in low or "door" in low:
        return "Close the printer cover"
    return "Printing"


def _reasons(raw: Any) -> list[str]:
    vals = raw if isinstance(raw, list) else [raw] if raw else []
    out = []
    for v in vals:
        v = str(v)
        if v == "none":
            continue
        for suf in ("-error", "-warning", "-report"):
            if v.endswith(suf):
                v = v[: -len(suf)]
        out.append(v)
    return out


OFFLINE_HINTS = re.compile(r"unplugged|turned off|not connected|offline|unreachable|not responding|waiting for printer", re.I)


def setting_on(v: str) -> bool | None:
    v = (v or "").strip().lower()
    return True if v in ("1", "yes", "true", "on", "color", "colour") else False if v in ("0", "no", "false", "off", "mono") else None


class Printer:
    """Real printer through CUPS."""

    def __init__(self, cfg: Settings) -> None:
        self.cfg = cfg
        self.cups = CupsClient(cfg.cups_url, cfg.printer_name.strip(), cfg.cups_user)
        self._lock = threading.Lock()
        self._status: PrinterStatus | None = None

    def _resolve_queue(self) -> bool:
        """With no PRINTER_NAME, follow the CUPS default printer (it may change)."""
        if self.cfg.printer_name.strip():
            return True
        name = self.cups.default_printer()
        if name:
            self.cups.set_printer(name)
        return bool(name)

    def refresh(self) -> PrinterStatus:
        cfg = self.cfg
        usb = usb_present(cfg.usb_sysfs, cfg.usb_vendor, cfg.usb_product)
        base = dict(name=self.cups.printer, label=cfg.printer_label or self.cups.printer or "Printer",
                    usb_connected=usb, checked_at=time.time())
        try:
            if not self._resolve_queue():
                return self._set(PrinterStatus(state="not_installed", online=False, message=(
                    "No printer is set up on the server yet. Add one to CUPS and make it the default, "
                    "or set PRINTER_NAME."), **base))
            base["name"] = self.cups.printer
            a = self.cups.printer_attributes()
        except IppError as exc:
            if exc.status == 0x0406:  # client-error-not-found
                st = PrinterStatus(state="not_installed", online=False,
                                   message=f"There's no printer called {self.cups.printer} in CUPS on the server.", **base)
            else:
                st = PrinterStatus(state="error", online=False, message=f"Print service unavailable: {exc}", **base)
            return self._set(st)
        qstate = PRINTER_STATES.get(a.get("printer-state"), "unknown")
        reasons = _reasons(a.get("printer-state-reasons"))
        accepting = bool(a.get("printer-is-accepting-jobs", True))
        queued = int(a.get("queued-job-count") or 0)
        model = str(a.get("printer-make-and-model") or "")
        info = str(a.get("printer-info") or "").strip()
        base["label"] = cfg.printer_label or info or model or self.cups.printer
        forced = setting_on(cfg.print_color)
        color = forced if forced is not None else bool(a.get("color-supported", False))
        sides = a.get("sides-supported") or []
        sides = sides if isinstance(sides, list) else [sides]
        duplex = "auto" if any(str(x).startswith("two-sided") for x in sides) else "manual" if cfg.manual_duplex_option else "none"
        problems = [REASON_TEXT.get(r, r.replace("-", " ").capitalize()) for r in reasons
                    if r not in ("offline", "connecting-to-device", "cups-waiting-for-job-completed")]
        cups_msg = str(a.get("printer-state-message") or "").strip()
        common = dict(queue_state=qstate, reasons=reasons, accepting=accepting, queued_jobs=queued, model=model,
                      color=color, duplex=duplex, **base)
        unplugged = not usb or "offline" in reasons or (qstate == "stopped" and bool(OFFLINE_HINTS.search(cups_msg)))
        if unplugged:
            st = PrinterStatus(state="offline", online=False,
                               message="Printer is off or unplugged. Jobs wait until it's back.", **common)
        elif qstate == "stopped" or not accepting:
            st = PrinterStatus(state="error", online=False,
                               message=cups_msg or "The print queue is stopped.", **common)
        elif problems:
            st = PrinterStatus(state="error", online=True, message=", ".join(problems), **common)
        elif qstate == "processing":
            st = PrinterStatus(state="printing", online=True, message=friendly_message(cups_msg), **common)
        else:
            st = PrinterStatus(state="online", online=True, message="Ready", **common)
        return self._set(st)

    def _set(self, st: PrinterStatus) -> PrinterStatus:
        with self._lock:
            self._status = st
        return st

    @property
    def status(self) -> PrinterStatus:
        with self._lock:
            st = self._status
        if st is None or time.time() - st.checked_at > 10:
            st = self.refresh()
        return st

    def submit(self, pdf: bytes, title: str, copies: int, toner_save: bool, two_sided: bool, paper: str) -> int:
        opts: dict[str, Any] = {"PageSize": paper}
        if toner_save:
            opts["print-quality"] = (ENUM, 3)  # draft
            if self.cfg.toner_save_option:
                opts[self.cfg.toner_save_option] = "True"
        if two_sided:
            mode = self.status.duplex
            if mode == "auto":
                opts["sides"] = (KEYWORD, "two-sided-long-edge")
            elif mode == "manual":
                opts[self.cfg.manual_duplex_option] = "True"
        return self.cups.print_job(pdf, title, opts, copies)

    def job_state(self, cups_job_id: int) -> dict[str, Any]:
        a = self.cups.job_attributes(cups_job_id)
        return {
            "state": JOB_STATES.get(a.get("job-state"), "unknown"),
            "message": str(a.get("job-state-message") or ""),
            "reasons": _reasons(a.get("job-state-reasons")),
            "sheets": int(a.get("job-media-sheets-completed") or a.get("job-impressions-completed") or 0),
        }

    def cancel(self, cups_job_id: int) -> None:
        self.cups.cancel_job(cups_job_id)


class FakePrinter(Printer):
    """Prints nothing; jobs complete after a moment. Used by tests and demos."""

    def __init__(self, cfg: Settings) -> None:
        self.cfg = cfg
        self._lock = threading.Lock()
        self._status = None
        self.online = True
        self.jobs: dict[int, dict[str, Any]] = {}
        self._next = 1

    def refresh(self) -> PrinterStatus:
        busy = any(j["state"] == "processing" for j in self.jobs.values())
        st = PrinterStatus(
            state=("printing" if busy else "online") if self.online else "offline",
            online=self.online,
            message=("Printing" if busy else "Ready") if self.online else "Printer is off or unplugged. Jobs wait until it's back.",
            usb_connected=self.online, queue_state="idle", accepting=True,
            color=setting_on(self.cfg.print_color) is True, duplex="auto",
            name=self.cfg.printer_name or "Simulated", label=(self.cfg.printer_label or "Printer") + " (simulated)",
            checked_at=time.time(),
        )
        return self._set(st)

    def submit(self, pdf, title, copies, toner_save, manual_duplex, paper) -> int:
        jid = self._next
        self._next += 1
        self.jobs[jid] = {"state": "processing", "t": time.time(), "title": title, "bytes": len(pdf), "copies": copies}
        return jid

    def job_state(self, cups_job_id: int) -> dict[str, Any]:
        j = self.jobs.get(cups_job_id)
        if j is None:
            raise IppError("not found", 0x0406)
        if j["state"] == "processing" and time.time() - j["t"] > 1.0:
            j["state"] = "completed"
        return {"state": j["state"], "message": "", "reasons": [], "sheets": 0}

    def cancel(self, cups_job_id: int) -> None:
        if cups_job_id in self.jobs:
            self.jobs[cups_job_id]["state"] = "canceled"


def make_printer(cfg: Settings) -> Printer:
    return FakePrinter(cfg) if cfg.printer_backend == "fake" else Printer(cfg)
