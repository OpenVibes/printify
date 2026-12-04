"""Printer handling that has to work for any CUPS printer: default queue, names, colour,
two-sided printing and offline detection. CUPS itself is replaced by a stub."""
import io

import fitz
from PIL import Image

from app.config import Settings
from app.ipp import ENUM, KEYWORD, NAME, decode, encode
from app.printer import Printer
from app.render import PrintSettings
from app.service import Store


class StubCups:
    def __init__(self, attrs=None, default="Office"):
        self.attrs = attrs or {}
        self.default = default
        self.printer = ""
        self.jobs = []

    def set_printer(self, name):
        self.printer = name

    def default_printer(self):
        return self.default

    def printer_attributes(self):
        return {"printer-state": 3, "printer-state-reasons": "none", "printer-is-accepting-jobs": True, **self.attrs}

    def print_job(self, pdf, title, options, copies):
        self.jobs.append(options)
        return 7


def printer(attrs=None, default="Office", **cfg):
    p = Printer(Settings(**cfg))
    p.cups = StubCups(attrs, default)
    p.cups.printer = cfg.get("printer_name", "")
    return p


def test_follows_the_cups_default_printer_and_its_name():
    p = printer({"printer-info": "Office laser", "printer-make-and-model": "Acme 100"})
    st = p.refresh()
    assert st.state == "online" and st.name == "Office" and st.label == "Office laser"
    # A label from the settings wins; without printer-info the model is used.
    assert printer({"printer-make-and-model": "Acme 100"}, printer_label="Hall").refresh().label == "Hall"
    assert printer({"printer-make-and-model": "Acme 100"}).refresh().label == "Acme 100"


def test_no_printer_set_up():
    st = printer(default=None).refresh()
    assert st.state == "not_installed" and "PRINTER_NAME" in st.message


def test_colour_and_two_sided_come_from_cups():
    st = printer({"color-supported": True, "sides-supported": ["one-sided", "two-sided-long-edge"]}).refresh()
    assert st.color is True and st.duplex == "auto"
    st = printer({"color-supported": False, "sides-supported": "one-sided"}).refresh()
    assert st.color is False and st.duplex == "none"
    # Drivers with a manual two-sided option, and a forced colour setting.
    st = printer({"color-supported": True}, manual_duplex_option="captManualDuplex", print_color="no").refresh()
    assert st.color is False and st.duplex == "manual"


def test_offline_without_usb_ids():
    st = printer({"printer-state": 5, "printer-state-message": "Unplugged or turned off"}).refresh()
    assert st.state == "offline" and not st.online
    st = printer({"printer-state-reasons": ["offline-report"]}).refresh()
    assert st.state == "offline"
    st = printer({"printer-state": 5, "printer-state-message": "Filter failed"}).refresh()
    assert st.state == "error"


def test_job_options():
    p = printer({"sides-supported": ["one-sided", "two-sided-long-edge"]})
    p.refresh()
    p.submit(b"%PDF", "t", 1, toner_save=True, two_sided=True, paper="A4")
    o = p.cups.jobs[-1]
    assert o["print-quality"] == (ENUM, 3) and o["sides"] == (KEYWORD, "two-sided-long-edge")
    p = printer({}, toner_save_option="captTonerSave", manual_duplex_option="captManualDuplex")
    p.refresh()
    p.submit(b"%PDF", "t", 1, toner_save=True, two_sided=True, paper="Letter")
    o = p.cups.jobs[-1]
    assert o["captTonerSave"] == "True" and o["captManualDuplex"] == "True" and "sides" not in o
    p = printer({})
    p.refresh()
    p.submit(b"%PDF", "t", 1, toner_save=False, two_sided=True, paper="A4")
    assert set(p.cups.jobs[-1]) == {"PageSize"}  # one-sided only: nothing to ask for


def test_typed_ipp_attributes_encode():
    body = encode(0x0002, [], [(ENUM, "print-quality", 3), (KEYWORD, "sides", "two-sided-long-edge"), (NAME, "PageSize", "A4")])
    _status, groups = decode(body)  # same encoding both ways
    job = groups["job"][0]
    assert job["print-quality"] == 3 and job["sides"] == "two-sided-long-edge" and job["PageSize"] == "A4"


def test_preview_is_grey_only_for_black_and_white_printers(tmp_path):
    d = fitz.open()
    p = d.new_page(width=595, height=842)
    p.draw_rect(fitz.Rect(50, 50, 300, 300), fill=(1, 0, 0))
    src = tmp_path / "red.pdf"
    d.save(str(src))
    store = Store(Settings(data_dir=str(tmp_path / "data")))

    class Row:
        id, size, path, kind = "x", 1, str(src), "pdf"

    for color, want in ((False, False), (True, True)):
        store.color = lambda c=color: c
        png, _ = store.preview(Row, PrintSettings(), 0, 300)
        img = Image.open(io.BytesIO(png)).convert("RGB")
        r, g, b = img.getpixel((60, 60))
        assert (r > g + 50) is want, (color, (r, g, b))
