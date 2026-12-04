"""Minimal IPP/1.1 client for CUPS (RFC 8010 encoding), enough for:
Print-Job, Cancel-Job, Get-Job-Attributes, Get-Printer-Attributes, CUPS-Get-Default."""

from __future__ import annotations

import itertools
import struct
from typing import Any

import httpx

OP_PRINT_JOB = 0x0002
OP_CANCEL_JOB = 0x0008
OP_GET_JOB_ATTRIBUTES = 0x0009
OP_GET_PRINTER_ATTRIBUTES = 0x000B
OP_CUPS_GET_DEFAULT = 0x4001

TAG_OPERATION = 0x01
TAG_JOB = 0x02
TAG_END = 0x03
TAG_PRINTER = 0x04

INTEGER, BOOLEAN, ENUM = 0x21, 0x22, 0x23
TEXT, NAME, KEYWORD, URI, CHARSET, LANGUAGE, MIME = 0x41, 0x42, 0x44, 0x45, 0x47, 0x48, 0x49

JOB_STATES = {3: "pending", 4: "held", 5: "processing", 6: "stopped", 7: "canceled", 8: "aborted", 9: "completed"}
PRINTER_STATES = {3: "idle", 4: "processing", 5: "stopped"}

_req_ids = itertools.count(1)


class IppError(Exception):
    def __init__(self, message: str, status: int | None = None) -> None:
        super().__init__(message)
        self.status = status


def _attr(tag: int, name: str, value: Any) -> bytes:
    values = value if isinstance(value, (list, tuple)) else [value]
    out = b""
    for n, v in enumerate(values):
        if tag in (INTEGER, ENUM):
            data = struct.pack(">i", int(v))
        elif tag == BOOLEAN:
            data = b"\x01" if v else b"\x00"
        else:
            data = str(v).encode("utf-8")
        nm = name.encode() if n == 0 else b""
        out += struct.pack(">BH", tag, len(nm)) + nm + struct.pack(">H", len(data)) + data
    return out


def encode(op: int, operation_attrs: list[tuple[int, str, Any]], job_attrs: list[tuple[int, str, Any]] | None = None) -> bytes:
    body = struct.pack(">BBHI", 1, 1, op, next(_req_ids))
    body += bytes([TAG_OPERATION])
    body += _attr(CHARSET, "attributes-charset", "utf-8")
    body += _attr(LANGUAGE, "attributes-natural-language", "en")
    for tag, name, val in operation_attrs:
        body += _attr(tag, name, val)
    if job_attrs:
        body += bytes([TAG_JOB])
        for tag, name, val in job_attrs:
            body += _attr(tag, name, val)
    body += bytes([TAG_END])
    return body


def decode(data: bytes) -> tuple[int, dict[str, list[dict[str, Any]]]]:
    """Returns (status-code, {group-name: [ {attr: value-or-list}, ... ]})."""
    if len(data) < 9:
        raise IppError("Short IPP response")
    _maj, _min, status, _rid = struct.unpack(">BBHI", data[:8])
    pos = 8
    groups: dict[str, list[dict[str, Any]]] = {}
    group_names = {TAG_OPERATION: "operation", TAG_JOB: "job", TAG_PRINTER: "printer", 0x05: "unsupported"}
    current: dict[str, Any] | None = None
    last_name = ""
    while pos < len(data):
        tag = data[pos]
        pos += 1
        if tag == TAG_END:
            break
        if tag < 0x10:  # delimiter: new group
            current = {}
            groups.setdefault(group_names.get(tag, f"group{tag}"), []).append(current)
            continue
        if pos + 2 > len(data):
            break
        (nlen,) = struct.unpack(">H", data[pos:pos + 2]); pos += 2
        name = data[pos:pos + nlen].decode("utf-8", "replace"); pos += nlen
        (vlen,) = struct.unpack(">H", data[pos:pos + 2]); pos += 2
        raw = data[pos:pos + vlen]; pos += vlen
        if tag in (INTEGER, ENUM) and vlen == 4:
            val: Any = struct.unpack(">i", raw)[0]
        elif tag == BOOLEAN and vlen == 1:
            val = raw != b"\x00"
        elif 0x40 <= tag <= 0x4F or tag in (0x35, 0x36):
            val = raw.decode("utf-8", "replace")
        else:
            val = raw
        if current is None:
            current = {}
            groups.setdefault("operation", []).append(current)
        if nlen == 0 and last_name:  # additional value
            prev = current.get(last_name)
            current[last_name] = (prev if isinstance(prev, list) else [prev]) + [val]
        elif name:
            last_name = name
            current[name] = val
    return status, groups


class CupsClient:
    def __init__(self, base_url: str, printer: str, user: str, timeout: float = 20.0) -> None:
        self.base = base_url.rstrip("/")
        self.user = user
        self.timeout = timeout
        self.set_printer(printer)

    def set_printer(self, printer: str) -> None:
        self.printer = printer
        self.printer_uri = f"ipp://localhost/printers/{printer}"

    def default_printer(self) -> str | None:
        """Name of the CUPS default destination, or None if there isn't one."""
        body = encode(OP_CUPS_GET_DEFAULT, [(KEYWORD, "requested-attributes", ["printer-name"])])
        try:
            groups = self._post("/", body, timeout=5)
        except IppError as exc:
            if exc.status == 0x0406:  # client-error-not-found: no default set
                return None
            raise
        name = (groups.get("printer") or [{}])[0].get("printer-name")
        return str(name) if name else None

    def _post(self, path: str, body: bytes, timeout: float | None = None) -> dict[str, list[dict[str, Any]]]:
        try:
            r = httpx.post(
                self.base + path,
                content=body,
                headers={"Content-Type": "application/ipp"},
                timeout=timeout or self.timeout,
            )
        except httpx.HTTPError as exc:
            raise IppError(f"CUPS unreachable: {exc}") from exc
        if r.status_code != 200:
            raise IppError(f"CUPS HTTP {r.status_code}")
        status, groups = decode(r.content)
        if status >= 0x0400:
            msg = ""
            for g in groups.get("operation", []):
                msg = g.get("status-message", msg)
            raise IppError(msg or f"IPP status 0x{status:04x}", status)
        return groups

    def printer_attributes(self) -> dict[str, Any]:
        body = encode(OP_GET_PRINTER_ATTRIBUTES, [
            (URI, "printer-uri", self.printer_uri),
            (KEYWORD, "requested-attributes", [
                "printer-state", "printer-state-reasons", "printer-state-message",
                "printer-is-accepting-jobs", "queued-job-count", "printer-make-and-model",
                "device-uri", "printer-info", "color-supported", "sides-supported",
            ]),
        ])
        groups = self._post(f"/printers/{self.printer}", body, timeout=5)
        return (groups.get("printer") or [{}])[0]

    def print_job(self, pdf: bytes, title: str, options: dict[str, Any], copies: int) -> int:
        job_attrs: list[tuple[int, str, Any]] = [(INTEGER, "copies", copies)]
        if copies > 1:
            job_attrs.append((KEYWORD, "multiple-document-handling", "separate-documents-collated-copies"))
        for k, v in options.items():
            # (tag, value) for typed IPP attributes; plain strings are driver (PPD) options.
            job_attrs.append((v[0], k, v[1]) if isinstance(v, tuple) else (NAME, k, v))
        body = encode(OP_PRINT_JOB, [
            (URI, "printer-uri", self.printer_uri),
            (NAME, "requesting-user-name", self.user),
            (NAME, "job-name", title[:200] or "Printify job"),
            (MIME, "document-format", "application/pdf"),
        ], job_attrs) + pdf
        groups = self._post(f"/printers/{self.printer}", body, timeout=120)
        job = (groups.get("job") or [{}])[0]
        job_id = job.get("job-id")
        if not isinstance(job_id, int):
            raise IppError("CUPS did not return a job id")
        return job_id

    def job_attributes(self, job_id: int) -> dict[str, Any]:
        body = encode(OP_GET_JOB_ATTRIBUTES, [
            (URI, "printer-uri", self.printer_uri),
            (INTEGER, "job-id", job_id),
            (NAME, "requesting-user-name", self.user),
            (KEYWORD, "requested-attributes", [
                "job-state", "job-state-reasons", "job-state-message",
                "job-impressions-completed", "job-media-sheets-completed",
            ]),
        ])
        groups = self._post("/jobs", body, timeout=5)
        return (groups.get("job") or [{}])[0]

    def cancel_job(self, job_id: int) -> None:
        body = encode(OP_CANCEL_JOB, [
            (URI, "printer-uri", self.printer_uri),
            (INTEGER, "job-id", job_id),
            (NAME, "requesting-user-name", self.user),
        ])
        self._post("/jobs", body, timeout=10)
