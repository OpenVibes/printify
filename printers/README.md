# Connecting a printer to the server

The Printify server prints through CUPS, the print system on Linux. Any printer with a working CUPS
queue on the server computer works: USB or network, laser or inkjet, colour or black and white.
Get a test page out of CUPS first, then start Printify.

If you only want to print from a phone or computer to a Wi-Fi printer, you don't need a server at
all: choose "This device's printers" in the app.

## 1. Add the printer to CUPS

Most printers made in the last ten years speak IPP Everywhere (also called AirPrint or Mopria) and
need no driver. With the printer on and connected:

```bash
sudo apt install cups                      # if CUPS isn't installed
lpinfo -v                                  # lists the printers CUPS can see, with their URIs
sudo lpadmin -p Office -E -v 'ipp://192.168.1.30/ipp/print' -m everywhere
lpadmin -d Office                          # make it the default printer
lp -d Office /usr/share/cups/data/testprint
```

Replace the URI with the one `lpinfo -v` shows (`ipp://`, `ipps://` or `usb://...`), and `Office`
with any name you like.

Older printers need their driver:

- HP: `sudo apt install hplip`, then `hp-setup`.
- Brother, Epson, Canon, Samsung and others: the maker's Linux driver, or the packages
  `printer-driver-gutenprint`, `printer-driver-foo2zjs` and friends. The
  [OpenPrinting database](https://www.openprinting.org/printers) says which one your model needs.
- Then add the queue with `lpadmin -m <driver>` or in the CUPS web page at `http://localhost:631`
  (Administration, Add Printer).

Some printers need more work; this folder has scripts for those:

| Printer | Folder |
|---|---|
| Canon LBP2900 / LBP3000 (CAPT) | [`canon-lbp2900/`](canon-lbp2900/) |

## 2. Tell Printify about it

With no settings, Printify prints to the CUPS default printer and calls it by the name CUPS has for
it. Settings go in `server/.env`, and all are optional:

| Variable | Default | |
|---|---|---|
| `PRINTER_NAME` | empty | CUPS queue to print to. Empty = the CUPS default printer |
| `PRINTER_LABEL` | empty | Name shown in the apps. Empty = the name from CUPS |
| `PRINT_COLOR` | `auto` | `auto` asks CUPS whether the printer does colour; `yes` or `no` to override. Previews follow it |
| `TONER_SAVE_OPTION` | empty | PPD option to turn on for Draft quality, if the driver has one (Draft also asks for IPP draft quality) |
| `MANUAL_DUPLEX_OPTION` | empty | PPD option for manual two-sided printing, for printers that can't turn the paper themselves |
| `USB_VENDOR`, `USB_PRODUCT` | empty | USB ids from `lsusb`, for USB printers whose queue can't tell "off" from "idle" |

Two-sided printing: if CUPS says the printer can print on both sides, the apps offer "Two-sided"
and Printify asks for long-edge duplex. If not, and `MANUAL_DUPLEX_OPTION` is set, they offer
"Two-sided (manual)". Otherwise there is no two-sided switch.

After changing `.env`, restart the server: `cd server && docker compose up -d`.

## Contributing a printer

If your printer needed something special to work, a folder here with the scripts and a short README
helps the next person. Keep personal details (serial numbers, addresses) out of them.
