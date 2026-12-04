import io
import json
import time

import fitz
import pytest
from fastapi.testclient import TestClient
from PIL import Image

from app.config import Settings
from app.main import create_app
from app import render
from app.render import PrintSettings


@pytest.fixture()
def app(tmp_path):
    cfg = Settings(data_dir=str(tmp_path), printer_backend="fake", poll_seconds=0.1, allow_registration=True)
    application = create_app(cfg)
    with TestClient(application) as c:
        c.app_ = application
        yield c


def register(c, email="a@example.com", pw="password123"):
    r = c.post("/api/v1/auth/register", json={"email": email, "password": pw, "name": "A"})
    assert r.status_code == 200, r.text
    return {"Authorization": "Bearer " + r.json()["token"]}


def make_pdf(pages=3, landscape=False) -> bytes:
    d = fitz.open()
    for i in range(pages):
        w, h = (842, 595) if landscape else (595, 842)
        p = d.new_page(width=w, height=h)
        p.insert_text((72, 100), f"Page {i + 1}", fontsize=40)
        p.draw_rect(fitz.Rect(0, 0, 100, 100), fill=(0, 0, 0))  # black square top-left
    return d.tobytes()


def make_jpeg(w=1200, h=800) -> bytes:
    img = Image.new("RGB", (w, h), (200, 180, 160))
    for x in range(0, w, 50):
        for y in range(h):
            img.putpixel((x, y), (0, 0, 0))
    buf = io.BytesIO()
    img.save(buf, format="JPEG")
    return buf.getvalue()


def upload(c, h, name, data, mime):
    r = c.post("/api/v1/files", headers=h, files=[("files", (name, data, mime))])
    assert r.status_code == 200, r.text
    return r.json()["files"][0]


def wait_status(c, h, job_id, want, timeout=5):
    t = time.time()
    while time.time() - t < timeout:
        j = c.get(f"/api/v1/jobs/{job_id}", headers=h).json()
        if j["status"] == want:
            return j
        time.sleep(0.1)
    raise AssertionError(f"job stuck at {j['status']}: {j['message']}")


def test_auth_flow(app):
    h = register(app)
    assert app.get("/api/v1/auth/me", headers=h).json()["is_admin"] is True
    assert app.post("/api/v1/auth/register", json={"email": "A@example.com", "password": "password123"}).status_code == 409
    assert app.post("/api/v1/auth/login", json={"email": "a@example.com", "password": "nope"}).status_code == 401
    r = app.post("/api/v1/auth/login", json={"email": "A@Example.com ", "password": "password123"})
    assert r.status_code == 200
    assert app.get("/api/v1/printer").status_code == 401
    assert app.post("/api/v1/auth/logout", headers=h).status_code == 200
    assert app.get("/api/v1/auth/me", headers=h).status_code == 401


def test_users_are_isolated(app):
    ha = register(app, "a@example.com")
    hb = register(app, "b@example.com")
    f = upload(app, ha, "doc.pdf", make_pdf(), "application/pdf")
    assert app.get(f"/api/v1/files/{f['id']}", headers=hb).status_code == 404
    assert app.get("/api/v1/files", headers=hb).json()["files"] == []
    j = app.post("/api/v1/jobs", headers=ha, json={"file_id": f["id"]}).json()
    assert app.get(f"/api/v1/jobs/{j['id']}", headers=hb).status_code == 404
    assert app.post("/api/v1/jobs", headers=hb, json={"file_id": f["id"]}).status_code == 404


def test_pdf_job_prints(app):
    h = register(app)
    f = upload(app, h, "doc.pdf", make_pdf(5), "application/pdf")
    assert f["kind"] == "pdf" and f["page_count"] == 5
    r = app.post("/api/v1/jobs", headers=h, json={"file_id": f["id"], "settings": {"pages": "1-3", "nup": 2, "copies": 2}})
    assert r.status_code == 200, r.text
    j = r.json()
    assert j["sheets"] == 2 and j["copies"] == 2
    done = wait_status(app, h, j["id"], "done")
    assert done["finished_at"]
    printer = app.app_.state.printer
    assert printer.jobs[done["cups_job_id"]]["copies"] == 2


def test_offline_queue_then_prints(app):
    h = register(app)
    printer = app.app_.state.printer
    printer.online = False
    f = upload(app, h, "p.jpg", make_jpeg(), "image/jpeg")
    j = app.post("/api/v1/jobs", headers=h, json={"file_id": f["id"]}).json()
    time.sleep(0.4)
    j = app.get(f"/api/v1/jobs/{j['id']}", headers=h).json()
    assert j["status"] == "queued" and "Waiting" in j["message"]
    assert app.get("/api/v1/printer", headers=h).json()["state"] == "offline"
    printer.online = True
    wait_status(app, h, j["id"], "done")


def test_cancel_and_reprint_and_save(app):
    h = register(app)
    app.app_.state.printer.online = False
    f = upload(app, h, "doc.pdf", make_pdf(1), "application/pdf")
    j = app.post("/api/v1/jobs", headers=h, json={"file_id": f["id"], "save": True}).json()
    assert app.post(f"/api/v1/jobs/{j['id']}/cancel", headers=h).json()["status"] == "cancelled"
    assert app.get("/api/v1/jobs?saved=true", headers=h).json()["jobs"][0]["id"] == j["id"]
    app.app_.state.printer.online = True
    r = app.post(f"/api/v1/jobs/{j['id']}/reprint", headers=h, json={"copies": 3}).json()
    assert r["copies"] == 3
    wait_status(app, h, r["id"], "done")
    # Reprint still works after the source file is deleted (uses the stored print file).
    assert app.delete(f"/api/v1/files/{f['id']}", headers=h).status_code == 200
    r2 = app.post(f"/api/v1/jobs/{r['id']}/reprint", headers=h).json()
    wait_status(app, h, r2["id"], "done")


def test_preview_and_pages(app):
    h = register(app)
    f = upload(app, h, "doc.pdf", make_pdf(4), "application/pdf")
    s = json.dumps({"nup": 4, "filter": "document", "rotate": 90, "crop": {"left": 0.1, "top": 0.1}})
    r = app.get(f"/api/v1/files/{f['id']}/preview.png", headers=h, params={"settings": s, "w": 400})
    assert r.status_code == 200 and r.headers["x-sheets"] == "1"
    assert Image.open(io.BytesIO(r.content)).width == 400
    assert app.get(f"/api/v1/files/{f['id']}/thumb.png", headers=h).status_code == 200
    assert app.get(f"/api/v1/files/{f['id']}/page.png?page=4", headers=h).status_code == 200
    assert app.get(f"/api/v1/files/{f['id']}/page.png?page=5", headers=h).status_code == 404
    bad = app.get(f"/api/v1/files/{f['id']}/preview.png", headers=h, params={"settings": json.dumps({"pages": "9"})})
    assert bad.status_code == 422


def test_combine_photos_and_text(app):
    h = register(app)
    r = app.post("/api/v1/files", headers=h, data={"combine": "true", "name": "Trip"},
                 files=[("files", ("a.jpg", make_jpeg(), "image/jpeg")), ("files", ("b.jpg", make_jpeg(800, 1200), "image/jpeg"))])
    assert r.status_code == 200, r.text
    f = r.json()["files"][0]
    assert f["kind"] == "pdf" and f["page_count"] == 2 and f["name"] == "Trip.pdf"
    t = app.post("/api/v1/files/text", headers=h, json={"title": "List", "text": "# Shop\n- milk\n- eggs\n" + "word " * 3000})
    assert t.status_code == 200 and t.json()["page_count"] >= 2
    bad = app.post("/api/v1/files", headers=h, files=[("files", ("x.txt", b"hello", "text/plain"))])
    assert bad.status_code == 415


def test_api_keys_and_mcp(app):
    h = register(app)
    k = app.post("/api/v1/keys", headers=h, json={"name": "Claude"}).json()
    assert k["key"].startswith("pfk_")
    kh = {"Authorization": "Bearer " + k["key"]}
    assert app.get("/api/v1/printer", headers=kh).status_code == 200
    mh = {**kh, "Accept": "application/json, text/event-stream", "Content-Type": "application/json"}
    r = app.post("/mcp", headers=mh, json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
    assert r.status_code == 200, r.text
    names = {t["name"] for t in _rpc(r)["result"]["tools"]}
    assert {"printer_status", "print_file", "upload_file", "create_text_document", "preview_print", "cancel_job"} <= names
    r = app.post("/mcp", headers=mh, json={"jsonrpc": "2.0", "id": 2, "method": "tools/call",
                 "params": {"name": "create_text_document", "arguments": {"title": "Hi", "text": "hello"}}})
    res = _rpc(r)["result"]
    assert not res.get("isError"), res
    fid = res["structuredContent"]["id"]
    r = app.post("/mcp", headers=mh, json={"jsonrpc": "2.0", "id": 3, "method": "tools/call",
                 "params": {"name": "print_file", "arguments": {"file_id": fid, "copies": 2}}})
    res = _rpc(r)["result"]
    assert not res.get("isError"), res
    wait_status(app, h, res["structuredContent"]["id"], "done")
    assert app.get("/api/v1/jobs", headers=h).json()["jobs"][0]["source"] == "mcp"
    r = app.post("/mcp", headers=mh, json={"jsonrpc": "2.0", "id": 4, "method": "tools/call",
                 "params": {"name": "preview_print", "arguments": {"file_id": fid}}})
    res = _rpc(r)["result"]
    kinds = [c["type"] for c in res["content"]]
    assert "image" in kinds
    assert app.post("/mcp", headers={**mh, "Authorization": "Bearer pfk_wrong"}, json={}).status_code == 401
    assert app.delete(f"/api/v1/keys/{k['id']}", headers=h).status_code == 200
    assert app.get("/api/v1/printer", headers=kh).status_code == 401


def _rpc(r):
    if r.headers.get("content-type", "").startswith("text/event-stream"):
        for line in r.text.splitlines():
            if line.startswith("data:"):
                return json.loads(line[5:])
    return r.json()


def test_url_fetch_blocks_private(app):
    h = register(app)
    for url in ("http://127.0.0.1:8810/", "http://100.101.102.103/x.pdf", "file:///etc/passwd", "http://localhost/"):
        assert app.post("/api/v1/files/url", headers=h, json={"url": url}).status_code == 400


# ------------------------------------------------------------ render unit tests


def _dark_quadrant(pdf: bytes) -> str:
    doc = fitz.open(stream=pdf, filetype="pdf")
    pix = doc[0].get_pixmap(dpi=30, colorspace=fitz.csGRAY)
    img = Image.frombytes("L", (pix.width, pix.height), pix.samples)
    w, h = img.size
    q = {"tl": (0, 0, w // 2, h // 2), "tr": (w // 2, 0, w, h // 2), "bl": (0, h // 2, w // 2, h), "br": (w // 2, h // 2, w, h)}
    return min(q, key=lambda k: sum(img.crop(q[k]).getdata()) / max(1, (q[k][2] - q[k][0]) * (q[k][3] - q[k][1])))


@pytest.mark.parametrize("rot,raster,want", [
    (0, False, "tl"), (90, False, "tr"), (180, False, "br"), (270, False, "bl"),
    (0, True, "tl"), (90, True, "tr"), (180, True, "br"), (270, True, "bl"),
])
def test_rotation_is_clockwise_vector_and_raster(tmp_path, rot, raster, want):
    # A page with a big black square in the top-left corner, nothing else.
    d = fitz.open()
    p = d.new_page(width=600, height=600)
    p.draw_rect(fitz.Rect(0, 0, 250, 250), fill=(0, 0, 0), color=None)
    path = tmp_path / "sq.pdf"
    d.save(path)
    s = PrintSettings(rotate=rot, margin_mm=0, paper="A4", orientation="portrait", fit="fill",
                      brightness=1 if raster else 0)
    res = render.render(str(path), "pdf", s, dpi=60)
    assert _dark_quadrant(res.pdf) == want


def test_crop_keeps_selected_region(tmp_path):
    d = fitz.open()
    p = d.new_page(width=600, height=600)
    p.draw_rect(fitz.Rect(300, 300, 600, 600), fill=(0, 0, 0), color=None)  # black bottom-right
    path = tmp_path / "c.pdf"
    d.save(path)
    for raster in (False, True):
        s = PrintSettings(crop={"left": 0.5, "top": 0.5}, margin_mm=0, fit="fill", orientation="portrait",
                          brightness=1 if raster else 0)
        res = render.render(str(path), "pdf", s, dpi=60)
        doc = fitz.open(stream=res.pdf, filetype="pdf")
        pix = doc[0].get_pixmap(dpi=20, colorspace=fitz.csGRAY)
        mean = sum(pix.samples) / len(pix.samples)
        assert mean < 30, (raster, mean)  # the whole sheet is the black quarter


def test_parse_pages():
    assert render.parse_pages("1-3,5", 6) == [0, 1, 2, 4]
    assert render.parse_pages("4-", 6) == [3, 4, 5]
    assert render.parse_pages("", 2) == [0, 1]
    for bad in ("0", "7", "3-2", "a", "-"):
        with pytest.raises(render.RenderError):
            render.parse_pages(bad, 6)


def test_layout_orientation():
    portrait = render.sheet_layout(PrintSettings(), 0.7)
    assert portrait.width < portrait.height
    land = render.sheet_layout(PrintSettings(), 1.5)
    assert land.width > land.height
    two = render.sheet_layout(PrintSettings(nup=2), 0.7)
    assert two.width > two.height and len(two.cells) == 2


def test_friendly_messages():
    from app.printer import friendly_message
    assert friendly_message("cfFilterGhostscript: Rendering completed") == "Printing"
    assert "Is it on" in friendly_message("Waiting for printer to become available.")
    assert friendly_message("") == "Printing"


def test_export_save_edited_and_merge(app):
    h = register(app)
    pdf = upload(app, h, "doc.pdf", make_pdf(3), "application/pdf")
    photo = upload(app, h, "café.jpg", make_jpeg(), "image/jpeg")
    # Export keeps colour, applies page choice, and names the download.
    s = json.dumps({"pages": "1,3"})
    r = app.get(f"/api/v1/files/{pdf['id']}/export.pdf", headers=h, params={"settings": s})
    assert r.status_code == 200 and r.headers["x-sheets"] == "2"
    assert 'filename="doc.pdf"' in r.headers["content-disposition"]
    assert fitz.open(stream=r.content, filetype="pdf").page_count == 2
    r = app.get(f"/api/v1/files/{photo['id']}/export.png", headers=h, params={"dpi": 100})
    assert r.status_code == 200 and r.headers["x-sheets"] == "1"
    assert "filename*=UTF-8''caf%C3%A9.png" in r.headers["content-disposition"]
    img = Image.open(io.BytesIO(r.content))
    assert img.mode == "RGB" and abs(img.width - 1169) <= 2 and abs(img.height - 827) <= 2  # landscape A4, 100 dpi
    # Photo colour survives export (the background is (200,180,160)); print preview is grey.
    px = img.convert("RGB").getpixel((img.width // 2 + 25, img.height // 2))
    assert px[0] - px[2] > 20, px
    # Black-and-white filter on export stays black and white.
    bw = app.get(f"/api/v1/files/{photo['id']}/export.png", headers=h,
                 params={"dpi": 60, "settings": json.dumps({"filter": "bw"})})
    bimg = Image.open(io.BytesIO(bw.content)).convert("RGB")
    r_, g_, b_ = bimg.getpixel((bimg.width // 2 + 10, bimg.height // 2))
    assert r_ == g_ == b_
    # Save an edited copy: new file, original untouched.
    r = app.post(f"/api/v1/files/{pdf['id']}/save-edited", headers=h, json={"settings": {"pages": "2"}})
    assert r.status_code == 200, r.text
    ed = r.json()
    assert ed["name"] == "doc (edited).pdf" and ed["page_count"] == 1 and ed["source"] == "edited"
    assert app.get(f"/api/v1/files/{pdf['id']}", headers=h).json()["page_count"] == 3
    # Merge: PDF pages + photo, in order, repeated file allowed.
    r = app.post("/api/v1/files/merge", headers=h, json={"file_ids": [photo["id"], pdf["id"], photo["id"]], "name": "Bundle"})
    assert r.status_code == 200, r.text
    m = r.json()
    assert m["name"] == "Bundle.pdf" and m["page_count"] == 5 and m["source"] == "merged"
    d = fitz.open(stream=app.get(f"/api/v1/files/{m['id']}/download", headers=h).content, filetype="pdf")
    assert "Page 1" in d[1].get_text() and d[0].get_text().strip() == ""
    # Other users can't merge or export my files.
    h2 = register(app, "b@example.com")
    assert app.post("/api/v1/files/merge", headers=h2, json={"file_ids": [pdf["id"]]}).status_code == 404
    assert app.get(f"/api/v1/files/{pdf['id']}/export.pdf", headers=h2).status_code == 404
    assert app.post("/api/v1/files/merge", headers=h, json={"file_ids": []}).status_code == 422
    # A printed job's PDF downloads with its title as the name.
    j = app.post("/api/v1/jobs", headers=h, json={"file_id": pdf["id"], "title": "Report"}).json()
    r = app.get(f"/api/v1/jobs/{j['id']}/output.pdf", headers=h)
    assert r.status_code == 200 and 'filename="Report.pdf"' in r.headers["content-disposition"]


def test_mcp_merge(app):
    h = register(app)
    k = app.post("/api/v1/keys", headers=h, json={"name": "AI"}).json()
    mh = {"Authorization": "Bearer " + k["key"], "Accept": "application/json, text/event-stream", "Content-Type": "application/json"}
    a = upload(app, h, "a.pdf", make_pdf(2), "application/pdf")
    b = upload(app, h, "b.jpg", make_jpeg(), "image/jpeg")
    r = app.post("/mcp", headers=mh, json={"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                 "params": {"name": "merge_files", "arguments": {"file_ids": [a["id"], b["id"]], "name": "Both"}}})
    res = _rpc(r)["result"]
    assert not res.get("isError"), res
    assert res["structuredContent"]["page_count"] == 3


def test_auto_orientation_per_sheet(tmp_path):
    d = fitz.open()
    d.new_page(width=842, height=595)  # landscape
    d.new_page(width=595, height=842)  # portrait
    p = tmp_path / "mix.pdf"
    d.save(str(p))
    out = fitz.open(stream=render.render(str(p), "pdf", PrintSettings()).pdf, filetype="pdf")
    assert [(round(x.rect.width), round(x.rect.height)) for x in out] == [(842, 595), (595, 842)]
    # Fixed orientation or 2-up keeps every sheet the same.
    out = fitz.open(stream=render.render(str(p), "pdf", PrintSettings(orientation="portrait")).pdf, filetype="pdf")
    assert all(round(x.rect.width) == 595 for x in out)


def test_usb_presence(tmp_path):
    from app.printer import usb_present
    dev = tmp_path / "1-2"
    dev.mkdir()
    (dev / "idVendor").write_text("04a9\n")
    (dev / "idProduct").write_text("2676\n")
    assert usb_present(str(tmp_path), "04a9", "2676")
    assert not usb_present(str(tmp_path), "04a9", "9999")
    assert usb_present(str(tmp_path), "", "")  # no ids configured: CUPS decides


def test_web_app_is_served(app):
    from app.main import find_web_dir
    if not find_web_dir(app.app_.state.settings):
        pytest.skip("web app not present")
    r = app.get("/app", follow_redirects=False)
    assert r.status_code in (301, 302, 307) and r.headers["location"] == "/app/"
    r = app.get("/app/")
    assert r.status_code == 200 and "<title>Printify</title>" in r.text
    assert r.headers["cache-control"] == "no-cache"
    assert app.get("/app/js/main.js").status_code == 200
