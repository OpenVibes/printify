"""A server without sign-in (AUTH=none): everything works without a token."""
import fitz
import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.main import create_app


@pytest.fixture()
def open_app(tmp_path):
    cfg = Settings(data_dir=str(tmp_path), printer_backend="fake", poll_seconds=0.1, auth="none")
    with TestClient(create_app(cfg)) as c:
        yield c


def test_no_sign_in_needed(open_app):
    c = open_app
    assert c.get("/api/v1/auth/config").json()["auth"] == "none"
    me = c.get("/api/v1/auth/me").json()
    assert me["is_admin"] is True
    d = fitz.open()
    d.new_page()
    r = c.post("/api/v1/files", files=[("files", ("a.pdf", d.tobytes(), "application/pdf"))])
    assert r.status_code == 200, r.text
    fid = r.json()["files"][0]["id"]
    assert c.post("/api/v1/jobs", json={"file_id": fid}).status_code == 200
    assert len(c.get("/api/v1/jobs").json()["jobs"]) == 1
    # A bad token is ignored rather than refused, and there's no password to change.
    assert c.get("/api/v1/files", headers={"Authorization": "Bearer nope"}).status_code == 200
    assert c.post("/api/v1/auth/password", json={"current_password": "x", "new_password": "y" * 8}).status_code == 400


def test_open_server_uses_the_first_accounts_library(tmp_path):
    # Start with accounts, add a file, then switch the same data to no sign-in.
    with TestClient(create_app(Settings(data_dir=str(tmp_path), printer_backend="fake"))) as c:
        tok = c.post("/api/v1/auth/register", json={"email": "a@example.com", "password": "password123"}).json()["token"]
        d = fitz.open()
        d.new_page()
        c.post("/api/v1/files", headers={"Authorization": "Bearer " + tok},
               files=[("files", ("mine.pdf", d.tobytes(), "application/pdf"))])
        assert c.get("/api/v1/files").status_code == 401
    with TestClient(create_app(Settings(data_dir=str(tmp_path), printer_backend="fake", auth="none"))) as c:
        assert [f["name"] for f in c.get("/api/v1/files").json()["files"]] == ["mine.pdf"]
