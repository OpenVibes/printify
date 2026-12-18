Third-party libraries used by the web app when it prints without a server:

- `pdfjs.min.js`, `pdfjs.worker.min.js`: [pdf.js](https://github.com/mozilla/pdf.js) 6.5.438 (legacy build), Apache-2.0, see `LICENSE-pdfjs.txt`.
- `pdf-lib.min.js` (the ESM build): [pdf-lib](https://github.com/Hopding/pdf-lib) 1.17.1, MIT, see `LICENSE-pdf-lib.md`.

Copied from the npm packages `pdfjs-dist` and `pdf-lib`. Renamed to .js so any web server sends them with a JavaScript type; the source-map comment in pdf-lib was removed.
