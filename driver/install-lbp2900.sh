#!/bin/sh
# Install the captdriver filter + PPD (built by build-captdriver.sh) and add a CUPS queue
# for a USB Canon LBP2900. Run it with sudo from the captdriver folder:
#
#   sudo ./install-lbp2900.sh [device-uri] [queue-name]
#
# Without a device URI it asks CUPS for the printer (it must be plugged in and switched on).
set -e
cd "$(dirname "$0")"
QUEUE="${2:-LBP2900}"
URI="${1:-$(lpinfo -v 2>/dev/null | awk '/usb:\/\/Canon\/LBP2900/ {print $2; exit}')}"
if [ -z "$URI" ]; then
  echo "Can't find the LBP2900 on USB. Is it plugged in and on? (lpinfo -v lists what CUPS sees)" >&2
  exit 1
fi
[ -x src/rastertocapt ] || { echo "src/rastertocapt is missing: run build-captdriver.sh first" >&2; exit 1; }

install -o root -g root -m 0755 src/rastertocapt /usr/lib/cups/filter/rastertocapt
install -d /usr/share/ppd/captdriver
install -o root -g root -m 0644 ppd/CanonLBP-2900-3000.ppd /usr/share/ppd/captdriver/
# abort-job: a job the printer chokes on fails cleanly instead of stopping the queue.
lpadmin -p "$QUEUE" -D "Canon LBP2900" -v "$URI" \
  -P /usr/share/ppd/captdriver/CanonLBP-2900-3000.ppd \
  -o printer-error-policy=abort-job -o PageSize=A4 -E
lpadmin -d "$QUEUE"
echo
echo "Installed queue $QUEUE on $URI:"
lpstat -p "$QUEUE"
echo "Test page: lp -d $QUEUE /usr/share/cups/data/testprint"
