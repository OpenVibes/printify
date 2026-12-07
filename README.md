# Printify

Edit photos and PDFs, merge them, draw on a whiteboard, and print, from an Android app or a web app
that runs on any phone, tablet or computer. Works with any printer, in the setup you choose:

- **On the device.** Print to a Wi-Fi, network, Bluetooth or USB printer your phone or computer
  already knows, through its own print dialog. No server and no account; files stay on the device.
- **Through a Printify server.** Plug a printer into a Linux computer and run the server on it.
  Print from anywhere that can reach it, queue jobs while the printer is off, keep a shared library,
  and let AI assistants print over MCP. Sign-in is optional: turn accounts off for a server only you
  can reach.

**Website:** https://openvibes.github.io/printify/ · **Web app:** https://openvibes.github.io/printify/web/ · **Android app:** [latest release](https://github.com/OpenVibes/printify/releases/latest)

[![Printify in one minute: watch the film](site/assets/film-thumb.jpg)](https://openvibes.github.io/printify/#film)

*Printify in one minute ([watch on the website](https://openvibes.github.io/printify/#film), or [download the MP4](site/assets/film.mp4)).*

<p>
  <img src="site/assets/home.webp" width="200" alt="Home screen">
  <img src="site/assets/editor.webp" width="200" alt="Editor with the Document filter">
  <img src="site/assets/merge.webp" width="200" alt="Merge screen">
  <img src="site/assets/draw.webp" width="200" alt="Whiteboard">
</p>

```
On the device        Printify app / web app ──▶ system print dialog ──▶ any printer the device knows

With a server        Android app ──┐
                     web app ──────┼──▶ Printify server :8810 ── IPP ──▶ CUPS ──▶ any CUPS printer
                     AI (MCP) ─────┘    (FastAPI, SQLite, Docker)
```

## What it does

- **Edit before printing.** Crop by dragging corners or edges, rotate, choose paper (A4, A5, B5,
  Letter, Legal), orientation, fit / fill / actual size, margins and 1, 2 or 4 pages per sheet.
  Filters: Document (turns a phone photo of paper into a clean white page), Black and white, Photo,
  plus brightness, contrast, sharpen and invert. The preview comes from the same code that prints.
- **Choose pages.** A thumbnail strip under the preview to skip pages of a PDF or photos of a set,
  and a grid with All / None / Odd / Even.
- **Merge.** Put PDFs and photos in order and join them into one PDF. Each photo becomes a page of
  its own size.
- **Save and share.** Save anything you edited as a colour PDF or one PNG per page, share it to
  another app, or keep an edited copy in your library.
- **Whiteboard.** Pen, marker, eraser, line, box and circle; four ink shades and widths; blank,
  lined, grid or dot paper; undo and redo. Print it at 300 dpi or save it as a PNG.
- **Scan and text.** Take a photo and it opens with the Document filter on. Write or paste text
  (with `#` headings and `-` lists) and it becomes a PDF.
- **Share to Printify** from any Android app: images, PDFs and text.
- **With a server, also:** live printer status, jobs that wait while the printer is off, starred
  jobs and reprints, two-sided and draft printing when the printer has them, optional accounts
  where everyone sees only their own files, and MCP for AI assistants.

## Set up

### On the device only

- **Android** (10 or newer): install the APK from the
  [releases](https://github.com/OpenVibes/printify/releases/latest) and choose "This phone's
  printers". Printing goes through Android's print dialog, which lists the printers your phone has
  a print service for (most Wi-Fi printers work with the built-in Default Print Service or Mopria).
- **iPhone, iPad, Mac, Windows, Linux, Chromebook:** open the
  [web app](https://openvibes.github.io/printify/web/) and choose "This device's printers". To keep
  it on your home screen, use Add to Home Screen (Safari) or Install (Chrome, Edge). Printing opens
  the browser's print dialog: AirPrint on Apple devices, and the system printers elsewhere.

### With a server

You need a Linux computer with Docker and CUPS, and the printer connected to it (USB or network).

**1. Get the printer working in CUPS.** Most printers need no driver at all; see
[`printers/`](printers/) for the commands, for older printers, and for printers with their own
scripts (such as the Canon LBP2900). Print a CUPS test page before going on.

**2. Start the server.**

```bash
cd server
docker compose up -d --build
curl http://localhost:8810/api/v1/health
```

The container uses host networking so it can reach CUPS on `localhost:631`, and keeps its data
(SQLite database, files, rendered jobs) in the `printify_data` volume. Port 8810 has no TLS: keep it
off the public internet. To reach it from outside your home network, use a VPN such as
[Tailscale](https://tailscale.com) or WireGuard.

**3. Connect.** Open `http://<server>:8810/app/` in any browser for the web app, or install the
Android app and choose "A Printify server". Enter the server's address (for example
`http://192.168.1.20:8810`); neither app has an address built in. With accounts on, the first account
you create becomes the admin.

The web app on GitHub Pages is served over HTTPS, so browsers won't let it talk to a plain-HTTP
server. Use the copy the server hosts at `/app/`, or put the server behind HTTPS (for example with
`tailscale serve` or a reverse proxy).

Settings go in `server/.env`, and all are optional. The printer ones are explained in
[`printers/`](printers/README.md#2-tell-printify-about-it).

| Variable | Default | |
|---|---|---|
| `AUTH` | `accounts` | `accounts`: email and password, everyone has their own files. `none`: no sign-in, one shared library; only for a server nobody else can reach |
| `ALLOW_REGISTRATION` | `true` | Let new people sign up (the first account is always allowed) |
| `PRINTER_NAME` | empty | CUPS queue to print to. Empty = the CUPS default printer |
| `PRINTER_LABEL` | empty | Name shown in the apps. Empty = the name from CUPS |
| `PRINT_COLOR` | `auto` | `auto` asks CUPS; `yes` or `no` to override |
| `TONER_SAVE_OPTION`, `MANUAL_DUPLEX_OPTION` | empty | PPD options for Draft quality and manual two-sided printing |
| `USB_VENDOR`, `USB_PRODUCT` | empty | USB ids, for USB printers whose CUPS queue can't tell "off" from "idle" |
| `CUPS_URL` | `http://localhost:631` | CUPS server |
| `SESSION_DAYS` | `180` | How long the apps stay signed in |
| `MAX_UPLOAD_MB` | `100` | Largest upload |
| `PRINT_DPI`, `PREVIEW_DPI` | `300`, `110` | Resolution for prints and previews |

After changing `.env`, run `docker compose up -d` again.

The server's own page at `http://<server>:8810/` shows the printer status, a link to the web app,
the MCP command and an APK download (put an APK in `/data/apk/` inside the container, for example
with `android/publish-apk.sh`).

Tests: `docker run --rm -e PRINTIFY_NO_APP=1 printify-api python -m pytest -q` (they use a simulated
printer). `server/deploy.sh` copies the repo over SSH to `$PRINTIFY_HOST` (in
`~/Desktop/printify`), runs the tests in the new image and only restarts the server if they pass.

### AI assistants (MCP)

With accounts on, open Settings, then AI access, in either app and create a key. Then, for Claude
Code:

```bash
claude mcp add --transport http printify http://<server>:8810/mcp --header "Authorization: Bearer pfk_..."
```

With `AUTH=none`, leave out the `--header`. The endpoint uses Streamable HTTP. Tools:
`printer_status`, `list_files`, `upload_file` (base64), `upload_from_url` (public http/https only),
`create_text_document`, `merge_files`, `preview_print` (returns an image), `print_file`,
`list_jobs`, `get_job`, `cancel_job`, `reprint_job`.

## Build it yourself

**Android** (macOS or Linux, JDK 21 and the Android SDK, platform 35):

```bash
cd android
./make-key.sh               # once: makes the signing key in keystore/ (keep it, and keep it private)
./build.sh test             # unit tests
./build.sh release          # dist/Printify-<version>.apk
```

**Web app:** plain HTML, CSS and JavaScript modules in `web/`, with no build step. Serve the folder
with any static web server, or let the Printify server host it at `/app/`. pdf.js and pdf-lib are
included in `web/vendor/`.

## How it works

Every print is rendered to a print-ready PDF at the chosen paper size: page ranges, crop (fractions
of the original page), clockwise rotation, layout, margins and pages per sheet. PDF pages stay
vector unless an effect needs pixels; then they are rasterised at 300 dpi. With Auto orientation and
one page per sheet, each sheet turns to suit its own page. Previews and prints are grayscale on a
black-and-white printer; saving and exporting always keep colour.

The same rendering is written three times, kept in step: in Python on the server
(`server/app/render.py`), in JavaScript for the web app on the device (`web/js/local/`) and in Kotlin
for the Android app on the device (`android/.../local/Render.kt`).

On the device, files are kept in the browser's IndexedDB or in the Android app's private storage.
The web app prints by laying the rendered pages out for the browser's print dialog; the Android app
hands the PDF to Android's print framework.

The server talks to CUPS over IPP with a small built-in client (`server/app/ipp.py`) and tracks each
job until CUPS reports it done. It asks CUPS whether the printer does colour and two-sided, and
combines the queue state with USB presence when USB ids are set. Job states: `queued`, `sent`,
`printing`, then `done`, `failed` or `cancelled`.

### API

All under `/api/v1`, with `Authorization: Bearer <token>` (`pfs_` session tokens from sign-in,
`pfk_` API keys; none needed with `AUTH=none`).

| | |
|---|---|
| `GET /auth/config` | `auth` (`accounts` or `none`), whether sign-up is open, version |
| `POST /auth/register`, `/auth/login`, `/auth/logout`, `GET /auth/me`, `POST /auth/password` | accounts |
| `GET/POST/DELETE /keys` | API keys |
| `GET /printer` | state, message, queue, `color`, `duplex` |
| `POST /files` (multipart, `combine`), `POST /files/text`, `POST /files/url`, `POST /files/merge` | add files |
| `GET/PATCH/DELETE /files/{id}`, `GET /files/{id}/download` | library |
| `GET /files/{id}/thumb.png`, `/page.png?page=`, `/preview.png?settings=&sheet=` | images (`X-Sheets` header) |
| `GET /files/{id}/export.pdf?settings=`, `/export.png?settings=&sheet=&dpi=`, `POST /files/{id}/save-edited` | edited copies, in colour |
| `POST /jobs`, `GET /jobs`, `GET /jobs/{id}`, `/output.pdf`, `POST /jobs/{id}/cancel`, `/reprint`, `PATCH`, `DELETE` | jobs |

## Project layout

```
server/    FastAPI server, Dockerfile, compose file, tests
web/       web app (works on its own, or hosted by the server at /app/)
android/   Kotlin + Jetpack Compose app (package com.openvibes.printify)
printers/  connecting a printer to CUPS, and scripts for printers that need more work
site/      the website (GitHub Pages)
```

## License

MIT, see [LICENSE](LICENSE). pdf.js (Apache-2.0) and pdf-lib (MIT) are included in `web/vendor/`
under their own licenses. Driver scripts in `printers/` may download and build other projects, such
as captdriver (GPL-3); none of their code is included here.
