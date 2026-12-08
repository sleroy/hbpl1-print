# HBPL1 Print: Android printing for Dell 1350cnw and Xerox Phaser 6000 printers

An Android print service for printers that use **HBPL version 1**, the
host-based language of the Xerox Phaser 6000/6010 engine and its rebadges.
Print from any app on a phone or tablet straight to the printer over Wi-Fi,
with no computer, cloud service or account involved.

These printers have no AirPrint, Mopria or IPP support, and Android's
built-in printing can't drive them. Normally a computer has to convert each
page with a host-side driver. This app runs that driver, the open-source
[`foo2hbpl1`](https://github.com/sleroy/foo2zjs), on the phone itself.

| Printer | Status |
|---|---|
| Dell 1350cnw | Tested (network, A4 colour) |
| Dell 1250c, C1660w, C1760nw | Same engine and driver |
| Xerox Phaser 6000 / 6010 | Same engine and driver |
| Epson AcuLaser C1700, Fuji Xerox DocuPrint CP105b | Same driver |

The Dell 1355, C1765 and Xerox 3010/3040/6015 speak HBPL **v2** and are not
supported. The app ignores them during discovery.

## Install

1. Download `hbpl1-print-<version>.apk` from
   [Releases](https://github.com/sleroy/hbpl1-print/releases) on the phone or
   tablet. Android 8.0 or later is required.
2. Open it and allow installing apps from your browser or file manager when asked.
3. Open **HBPL1 Print** and tap **Open print settings**, then turn on
   **HBPL1 Print (Dell 1350cnw, Phaser 6000)**. On most devices it is
   already on after install.
4. In any app, choose **Print**, pick your printer from the list, and tap the
   print button. The first time, Android asks you to confirm the print service.

Printers on the same Wi-Fi network are found automatically. They advertise
themselves as raw-port (`_pdl-datastream._tcp`) printers. If yours doesn't
show up, for example on guest networks or when the phone and printer are on
different subnets, add it in the app by IP address. The address is on the
printer's network configuration page; the port is 9100. **Test** checks
the connection without printing, and **Print test page** prints colour
patches and a grey ramp so you can check the output.

Verify the APK before installing if you like:

```sh
sha256sum -c hbpl1-print-<version>.apk.sha256
apksigner verify --print-certs hbpl1-print-<version>.apk
# Signer certificate SHA-256:
# 63c92d2ca13ffeb79bde7c6dfde7ea331801fca3f091fad96aa8d29c8af0b531
```

## How it works

```
app ── PDF ──> Android print spooler ──> HBPL1 Print service
                                           │ PdfRenderer, 600 dpi, 256-row bands
                                           ▼
                             RGB → CMYK (colour) or grey (mono)
                                           │ PAM / PGM on stdin
                                           ▼
                                foo2hbpl1 (native executable)
                                           │ HBPL v1 printer stream
                                           ▼
                                 TCP port 9100 on the printer
```

- **Encoder:** `native/foo2hbpl1.c` is vendored unmodified from
  [sleroy/foo2zjs](https://github.com/sleroy/foo2zjs), which carries the
  test suite (`tools/check-vendored.sh` checks the hash). It is
  cross-compiled for `arm64-v8a`, `armeabi-v7a` and `x86_64` and shipped as
  an executable (`libfoo2hbpl1.so`). It runs as a separate process, not via
  JNI. That keeps the C code unchanged, keeps its `exit()` calls away from
  the app, and keeps its page buffer out of the
  Java heap limit (peak RSS about 140 MB for colour A4).
- **Rendering:** pages are rasterised in bands, so the app's own memory use
  stays small. Landscape pages are rotated onto portrait paper.
- **Colour:** the app converts RGB to CMYK with full black generation
  (K = 1 − max(R,G,B)), the classic PostScript conversion. The printer
  halftones the 8-bit data itself.
- **Paper and margins:** A4, Letter, Legal, A5 and JIS B5, with a 4.2 mm
  unprintable border. Copies and page ranges are supported. The printer has
  no duplex.

## Troubleshooting

When something goes wrong, open the app and tap **Share diagnostic log**,
then send the file, by email for example, or attach it to a
[GitHub issue](https://github.com/sleroy/hbpl1-print/issues). The log
records discovery, every stage of each job with timings, the device's
memory, and why Android last stopped the app. It is capped at 512 KB, and it
contains printer addresses and document titles but no document content.

- **The job sits "in progress" and the printer's light blinks:** the job
  probably asks for a paper size that isn't loaded. Phones set to a US or
  Canadian region default to Letter. Set **Default paper size** to A4 in
  the app, or pick A4 in the print dialog. A job that makes no progress for
  90 seconds now fails with a message instead of waiting forever.
- **Printer not listed:** add it by IP address in the app. Some routers
  block multicast (mDNS) between Wi-Fi clients.
- **"Can't connect to the printer":** check that the printer is on, and that
  the phone is on the same network and not on mobile data.
- **"The printer stopped responding … KB accepted":** if 0 KB were accepted,
  the printer never read the job. It may be busy with another computer's
  job or waiting for paper.
- **"Printing was interrupted":** Android stopped the app during the job,
  usually because memory was low. Try black & white, and share the log.
- **Older phones with little memory:** a colour A4 page needs about 150 MB
  for the encoder process. Print in black & white if colour jobs fail.

## Build

Needs JDK 17+, the Android SDK (platform 36, build-tools 36) and NDK
28.2.13676358, and a host C compiler for the unit tests.

```sh
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew testDebugUnitTest assembleDebug
```

Release builds are signed from the environment (`HBPL1_KEYSTORE`,
`HBPL1_KEYSTORE_PASSWORD`, `HBPL1_KEY_ALIAS`). Without them the release
build falls back to the debug key. `tools/release.sh` runs the tests and
lint, then writes a signed APK and checksum to `dist/`.

## Tests

- **`./gradlew testDebugUnitTest`** (JVM, 39 tests):
  - Raster conversion, page geometry, page selection, model matching and PJL text sanitising.
  - The full pipeline against a host build of the same `foo2hbpl1.c`: identical output when the raster is fed directly, the printer's paper code for A4, Letter, Legal and A5, and encoder errors, truncated input, cancellation, a lost connection, and the raw port.
- **`tools/verify-device.sh`** (device or emulator):
  - Installs the app and runs `DeviceTest` (8 tests): the cross-compiled encoder, `PdfRenderer` geometry (portrait, landscape rotation, colours at known pixels), page selection, cancellation and the raw port.
  - Re-encodes the device's rasters on the host and requires byte-identical printer streams.
- **Real printer:** `DeviceTest.realPrinterTestPage` sends one page when
  run with `-e printerHost <ip>`.
- **System print dialog, end to end:** use `tools/fake-printer.py`, a
  port-9100 sink on the host that the emulator reaches as `10.0.2.2`, with
  `tools/ui.py` for adb UI driving.

## License

GPL-2.0-or-later (see [`COPYING`](COPYING)), because the app ships
`foo2hbpl1`.

- `foo2hbpl1` encoder: Dave Coffin, part of Rick Richardson's
  [foo2zjs](http://foo2zjs.rkkda.com/).
- Hardening and tests: [sleroy/foo2zjs](https://github.com/sleroy/foo2zjs).
