# GameStream pairing worker licensing

All source files in this pairing module are licensed under GPL-3.0-only.
See `lib/COPYING` for the full license and `README.md` for build and
corresponding-source details.

The module is a plain Dart package. On Android it is compiled into the single
launcher APK and runs in the launcher process. On Windows it is also built as
`lulu_pairing_worker.exe`, which the launcher drives over a local pipe. Neither
form changes the licence: the launcher is GPL-3.0-only as well, so the whole
product is distributed under one GPL-3.0-only notice.
