# Canon LBP2900 / LBP3000

A black-and-white USB laser printer that only speaks Canon's CAPT protocol, so IPP Everywhere and
the usual Linux drivers don't work. These scripts build and install the open-source
[captdriver](https://github.com/mounaiban/captdriver).

```bash
printers/canon-lbp2900/build-captdriver.sh         # builds captdriver in a Docker container
sudo ~/.local/src/captdriver/install-lbp2900.sh    # installs it and adds the CUPS queue "LBP2900"
lp -d LBP2900 /usr/share/cups/data/testprint       # test page
```

`build-captdriver.sh` clones captdriver at a tested commit and builds it in a container that matches
your Ubuntu or Debian release, so nothing but Docker is needed on the computer. `install-lbp2900.sh`
finds the printer with `lpinfo`, installs the filter and PPD, adds the queue with the `abort-job`
error policy and makes it the default printer.

Then, in `server/.env`:

```bash
PRINTER_NAME=LBP2900
PRINTER_LABEL=Canon LBP2900
USB_VENDOR=04a9
USB_PRODUCT=2676
TONER_SAVE_OPTION=captTonerSave
MANUAL_DUPLEX_OPTION=captManualDuplex
```

The USB ids let the app show "Printer offline" when it is switched off (its CUPS queue looks idle
either way). The two options give the apps "Draft quality" and "Two-sided (manual)": the printer
prints one side, then you put the stack back in for the other.

captdriver is a separate project under the GPL-3. These scripts download and build it; none of its
code is included here.
