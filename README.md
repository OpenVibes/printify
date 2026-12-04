# Printify

Your own print server and Android app. Plug a printer into a Linux computer, run the Printify
server on it, and print photos and PDFs from your phone, from anywhere your phone can reach that
computer. The app also merges PDFs and photos, saves your edits as PDF or PNG, and has a
whiteboard to draw on. AI assistants can print through MCP.

Built for the Canon LBP2900, a black-and-white USB laser printer that only speaks Canon's CAPT
protocol, with the open-source [captdriver](https://github.com/mounaiban/captdriver).

**Website:** https://openvibes.github.io/printify/ · **Android app:** [latest release](https://github.com/OpenVibes/printify/releases/latest)

<p>
  <img src="site/assets/home.webp" width="200" alt="Home screen">
  <img src="site/assets/editor.webp" width="200" alt="Editor with the Document filter">
  <img src="site/assets/merge.webp" width="200" alt="Merge screen">
  <img src="site/assets/draw.webp" width="200" alt="Whiteboard">
</p>

```
phone (Printify app) ──┐
AI assistant (MCP) ────┼──▶ Printify server :8810 ── IPP ──▶ CUPS queue ── captdriver ──▶ USB printer
browser ───────────────┘    (FastAPI, SQLite, Docker)
```

## What it does

- **Edit before printing.** Crop by dragging corners or edges, rotate, choose paper (A4, A5, B5,
  Letter, Legal), orientation, fit / fill / actual size, margins and 1, 2 or 4 pages per sheet.
  Filters: Document (turns a phone photo of paper into a clean white page), Black and white, Photo,
  plus brightness, contrast, sharpen and invert. The preview comes from the same code that prints.
- **Choose pages.** A thumbnail strip under the preview to skip pages of a PDF or photos of a set,
  and a grid with All / None / Odd / Even.
- **Merge.** Put PDFs and photos from the library or the phone in order and join them into one PDF.
  Each photo becomes a page of its own size.
- **Save and share.** Save anything you edited to the phone as a colour PDF (Downloads/Printify)
  or one PNG per page (Pictures/Printify), share it to another app, or keep an edited copy in your
  library. Download the original of any file, or the exact PDF of any past print job.
- **Whiteboard.** Pen, marker, eraser, line, box and circle; four ink shades and widths; blank,
  lined, grid or dot paper; undo and redo. Print it at 300 dpi or save it as a PNG.
- **Scan and text.** Take a photo with the camera and it opens with the Document filter on. Write or
  paste text (with `#` headings and `-` lists) and it becomes a PDF.
- **Jobs.** The app shows whether the printer is ready, printing or off. Jobs sent while it is off
  wait and print when it is back. Star jobs to keep them, print again, or edit and reprint.
- **Share to Printify** from any app: images, PDFs and text.
- **Accounts.** Email and password; everyone sees only their own files and jobs. The first account
  is the admin.
- **MCP for AI assistants**, with API keys created in the app.

## Set up

You need a Linux computer with Docker and CUPS, the printer on USB, and an Android phone (Android
10 or newer) that can reach the computer. [Tailscale](https://tailscale.com) works well for reaching
it from anywhere.

### 1. Printer driver (LBP2900)

```bash
driver/build-captdriver.sh                         # builds captdriver in a Docker container
sudo ~/.local/src/captdriver/install-lbp2900.sh    # installs it and adds the CUPS queue "LBP2900"
lp -d LBP2900 /usr/share/cups/data/testprint       # test page
```

`build-captdriver.sh` clones captdriver at a tested commit and builds it in a container that matches
your Ubuntu or Debian release. `install-lbp2900.sh` finds the printer with `lpinfo`, installs the
filter and PPD, and adds the queue with the `abort-job` error policy.

**Other printers.** Any printer with a working CUPS queue should work (not tested). Set
`PRINTER_NAME` to the queue name and `PRINTER_LABEL` to what the app should call it. Set
`USB_VENDOR` and `USB_PRODUCT` to its USB ids (from `lsusb`) so the app can tell when it is
unplugged, or leave `USB_VENDOR` empty to rely on the CUPS queue state alone.

### 2. Server

```bash
cd server
docker compose up -d --build
curl http://localhost:8810/api/v1/health
```

The container uses host networking so it can reach CUPS on `localhost:631`, and keeps its data
(SQLite database, files, rendered jobs) in the `printify_data` volume. Port 8810 has no TLS: keep it
off the public internet, for example by allowing it only on your Tailscale interface.

Settings go in `server/.env` (all optional):

| Variable | Default | |
|---|---|---|
| `PRINTER_NAME` | `LBP2900` | CUPS queue to print to |
| `PRINTER_LABEL` | `Canon LBP2900` | Name shown in the app |
| `CUPS_URL` | `http://localhost:631` | CUPS server |
| `USB_VENDOR`, `USB_PRODUCT` | `04a9`, `2676` | USB ids used to detect the printer; empty vendor = skip |
| `ALLOW_REGISTRATION` | `true` | Let new people sign up (the first account is always allowed) |
| `SESSION_DAYS` | `180` | How long the app stays signed in |
| `MAX_UPLOAD_MB` | `100` | Largest upload |
| `PRINT_DPI`, `PREVIEW_DPI` | `300`, `110` | Resolution for prints and previews |

The server's own page at `http://<server>:8810/` shows the printer status, the MCP command and an
APK download (put an APK in `/data/apk/` inside the container, for example with
`android/publish-apk.sh`).

Tests: `docker run --rm -e PRINTIFY_NO_APP=1 printify-api python -m pytest -q` (they use a simulated
printer).

### 3. Android app

Install the APK from the [releases](https://github.com/OpenVibes/printify/releases/latest), open it,
enter your server address (for example `http://100.x.y.z:8810`) and create an account.

To build it yourself on macOS or Linux (JDK 21 and the Android SDK, platform 35):

```bash
cd android
./make-key.sh               # once: makes the signing key in keystore/ (keep it, and keep it private)
./build.sh test             # unit tests
./build.sh release          # dist/Printify-<version>.apk
```

Put `printify.server=http://100.x.y.z:8810` in `android/local.properties` (or set `PRINTIFY_SERVER`)
to have your build start with your server's address.

### 4. AI assistants (MCP)

In the app, open Settings, then AI access, and create a key. Then, for Claude Code:

```bash
claude mcp add --transport http printify http://<server>:8810/mcp --header "Authorization: Bearer pfk_..."
```

The endpoint uses Streamable HTTP. Tools: `printer_status`, `list_files`, `upload_file` (base64),
`upload_from_url` (public http/https only), `create_text_document`, `merge_files`, `preview_print`
(returns an image), `print_file`, `list_jobs`, `get_job`, `cancel_job`, `reprint_job`.

## How it works

Every job is rendered to a print-ready PDF at the chosen paper size before it goes to CUPS
(`server/app/render.py`): page ranges, crop (fractions of the original page), clockwise rotation,
layout, margins and pages per sheet. PDF pages stay vector unless an effect needs pixels; then they
are rasterised at 300 dpi. Prints and previews are grayscale, because the printer is; saving and
exporting keep colour. With Auto orientation and one page per sheet, each sheet turns to suit its
own page.

The server talks to CUPS over IPP with a small built-in client (`server/app/ipp.py`) and tracks each
job until CUPS reports it done. Printer status combines USB presence (from `/sys/bus/usb/devices`)
with the CUPS queue state. Job states: `queued`, `sent`, `printing`, then `done`, `failed` or
`cancelled`.

### API

All under `/api/v1`, with `Authorization: Bearer <token>` (`pfs_` session tokens from sign-in,
`pfk_` API keys).

| | |
|---|---|
| `POST /auth/register`, `/auth/login`, `/auth/logout`, `GET /auth/me`, `POST /auth/password` | accounts |
| `GET/POST/DELETE /keys` | API keys |
| `GET /printer` | state, message, queue |
| `POST /files` (multipart, `combine`), `POST /files/text`, `POST /files/url`, `POST /files/merge` | add files |
| `GET/PATCH/DELETE /files/{id}`, `GET /files/{id}/download` | library |
| `GET /files/{id}/thumb.png`, `/page.png?page=`, `/preview.png?settings=&sheet=` | images (`X-Sheets` header) |
| `GET /files/{id}/export.pdf?settings=`, `/export.png?settings=&sheet=&dpi=`, `POST /files/{id}/save-edited` | edited copies, in colour |
| `POST /jobs`, `GET /jobs`, `GET /jobs/{id}`, `/output.pdf`, `POST /jobs/{id}/cancel`, `/reprint`, `PATCH`, `DELETE` | jobs |

## Project layout

```
server/    FastAPI server, Dockerfile, compose file, tests
android/   Kotlin + Jetpack Compose app (package com.openvibes.printify)
driver/    scripts to build and install captdriver for the LBP2900
site/      the website (GitHub Pages)
```

## License

MIT, see [LICENSE](LICENSE). captdriver is a separate project under the GPL-3; the driver scripts
download and build it, and none of its code is included here.
