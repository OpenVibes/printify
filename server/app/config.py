from __future__ import annotations

from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    app_version: str = "0.4.0"
    host: str = "0.0.0.0"
    port: int = 8810
    data_dir: str = "/data"
    log_level: str = "info"

    # Printer: a CUPS queue on the same machine (the API runs with host networking).
    # Empty name = the CUPS default printer. Empty label = the name CUPS has for it.
    printer_name: str = ""
    printer_label: str = ""
    cups_url: str = "http://localhost:631"
    cups_user: str = "printify"
    # Colour printing: auto (ask CUPS), yes or no. Previews follow this too.
    print_color: str = "auto"
    # Optional PPD options for printers whose driver has them, e.g. captTonerSave and
    # captManualDuplex for the Canon CAPT driver. Toner save also asks for draft quality.
    toner_save_option: str = ""
    manual_duplex_option: str = ""
    # Optional USB vendor/product ids (from lsusb), to tell "unplugged or off" apart from
    # "idle" for USB printers whose CUPS queue can't. Empty = rely on CUPS alone.
    usb_vendor: str = ""
    usb_product: str = ""
    usb_sysfs: str = "/sys/bus/usb/devices"
    # "cups" talks to the real queue; "fake" pretends to print (tests, demos)
    printer_backend: str = "cups"
    poll_seconds: float = 2.0

    # "accounts": everyone signs in with email and password and sees only their own files.
    # "none": no sign-in at all, everybody who can reach the server shares one library
    # (the first account's, if there is one). Only for a server nobody else can reach.
    auth: str = "accounts"
    allow_registration: bool = True
    session_days: int = 180
    max_upload_mb: int = 100
    max_url_fetch_mb: int = 50
    print_dpi: int = 300
    preview_dpi: int = 110
    # Folder with the web app (index.html). Empty = find it next to the server code.
    web_dir: str = ""


@lru_cache
def get_settings() -> Settings:
    return Settings()
