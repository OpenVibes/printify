from __future__ import annotations

from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    app_version: str = "0.3.0"
    host: str = "0.0.0.0"
    port: int = 8810
    data_dir: str = "/data"
    log_level: str = "info"

    # Printer (CUPS queue on the same machine; the API runs with host networking)
    printer_name: str = "LBP2900"
    printer_label: str = "Canon LBP2900"
    cups_url: str = "http://localhost:631"
    cups_user: str = "printify"
    # USB vendor/product of the printer, used to tell "unplugged/off" apart from "idle"
    usb_vendor: str = "04a9"
    usb_product: str = "2676"
    usb_sysfs: str = "/sys/bus/usb/devices"
    # "cups" talks to the real queue; "fake" pretends to print (tests, demos)
    printer_backend: str = "cups"
    poll_seconds: float = 2.0

    allow_registration: bool = True
    session_days: int = 180
    max_upload_mb: int = 100
    max_url_fetch_mb: int = 50
    print_dpi: int = 300
    preview_dpi: int = 110


@lru_cache
def get_settings() -> Settings:
    return Settings()
