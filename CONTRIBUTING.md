# Contributing

Thanks for your interest in Sky Glass! Code, docs, new sources and especially
**hardware reports** are welcome.

## Ground rules

- This project is **not affiliated with XREAL**. Keep contributions free of
  proprietary material: no firmware images, decompiled code, firmware analysis
  output or internal documents.
- Never commit secrets or personal data: signing keystores, pairing codes,
  IP addresses or hostnames from your network, location defaults.
- Be respectful. Check existing issues before opening a new one.

## Project layout

- `app/` — Android app (pure Java, no AndroidX, GLES 2.0, minSdk 30)
- `native/` — libskysource (C) and the `sky_pipe` example source
- `examples/unity/` — Unity source scripts (no Unity sample assets, ever)
- `tools/source/` — contract test client (`probe_client.py`)
- `tools/test/` — app logic tests (plain JVM programs, no JUnit)
- `docs/` — protocol and build documentation

## Development setup

```bash
git clone https://github.com/alikh31/skyglass.git
cd skyglass
./gradlew assembleDebug        # app (JDK 21, Android SDK 35)
make -C native                 # libskysource + sky_pipe
```

## Before opening a pull request

- `./gradlew assembleDebug` succeeds and `make -C native` builds cleanly.
- App logic changes: run the JVM test programs under `tools/test/` (see README).
- Source/library changes: check `sky_pipe` against `tools/source/probe_client.py`.
- Changes to the wire protocol update `docs/SOURCE-CONTRACT.md` and keep v1
  compatibility, or bump the contract version with a migration note.
- Add or update tests for behaviour changes.

## Hardware reports

Only **XREAL One Pro + Pixel 10 Pro XL** (Android 17-based custom OS) has been tested; stock Android and the XREAL Air path are untested. Reports for other glasses or phones
are valuable — open an issue with glasses model and firmware version, phone
model and Android version, what you tried, and what happened (logs help).

## Licence

By contributing you agree that your contributions are licensed under the
project licence (see [LICENSE](./LICENSE)).
