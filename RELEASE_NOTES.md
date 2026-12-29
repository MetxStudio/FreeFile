# FreeFile X2-r1

This release upgrades the tools reached from **Open with** into editor-grade workspaces: scrollbars can be dragged, hex bytes can be edited in place, and Office documents are rendered with their real layout instead of extracted text.

## ✨ New Features
- Added Office layout preview for DOCX / DOCM, XLSX / XLSM, and PPTX / PPTM, preserving pages, tables, styles, images, multiple worksheets, and positioned slides.
- Added an SO / ELF structure viewer covering the ELF header, program headers, section table, symbol table, and dynamic dependencies.
- Added Hex quick editing: tap a byte in files up to 256 KiB to open a two-digit field with a dedicated 0–F keypad.
- Added Ruler / Spirit Level with centimetre and inch scales, calibration, and an accelerometer bubble level.
- Added a Sound Level Meter with a live 30-second curve, peak hold, and calibration offset.
- Added an Image Color Picker with HEX / RGB / HSL readout and a recent-color palette.

## 🚀 Improvements
- Added draggable vertical scrollbars to text, Hex, Markdown, JSON / XML, database results, comparison views, and the rich-text editor.
- Improved Hex editing with physical-keyboard nibble input, click-to-position, and offset-based editing for large files.
- Improved the bottom status bar to wrap long information instead of clipping it.
- Renamed NPMan to FreePing while keeping the stored tool id so existing preferences remain valid.
- Improved the database grid with a fixed row-number column and shared horizontal scrolling.
- Improved network tools with duplicate-submit protection and off-main-thread TCP probing.
- Reworked the Open with toolbox around a title bar, toolbar, single content area, and status bar.

## 🐞 Bug Fixes
- Fixed a text editor crash caused by a null system scrollbar drawable.
- Fixed a Markdown viewer crash when scrolling to the bottom, and hardened rendering for very long lines and deep nesting.
- Fixed the database tool losing its editing session when write-back to the original file failed.
- Fixed duplicate `subscaleview` classes that broke the release build.

---

# FreeFile X1 — First Public Release

> All-in-one file master: a dual-pane Android file manager built with Jetpack Compose, now in its first public release.

FreeFile is built around a **dual-pane + tabs** workflow. A unified virtual file system (VFS) brings local storage, Root / Shizuku access, archive internals, and WebDAV / FTP / SMB / S3 remote locations under one consistent set of file operations. Beyond the core file manager, it ships with a terminal, a script engine, media and document viewers, file encryption, LAN transfer, and a file-management Agent that works with any OpenAI-compatible endpoint.

This is the project's first public release. Feedback is very welcome.

---

## Highlights

**File Management**
- Dual panes with independent browsing and multiple tabs; swap or hide panes at will
- Copy / cut / paste / rename / batch rename with live preview; recoverable trash
- Three view modes, multi-criteria sorting, fine-grained type filters, breadcrumbs / bookmarks / recent locations
- Properties panel with persistent MD5 / SHA-256 checksums

**Elevated Access & Remote Filesystems**
- Automatic engine selection: Root > Shizuku > local, with manual override
- WebDAV / FTP / SMB2/3 / S3 (including OSS-compatible endpoints) via a unified `remote://` path syntax
- LAN transfer: mDNS device discovery, no internet traffic required

**Archives & Search**
- Supports zip / 7z / tar family / rar4 / rar5 / gz / bz2 / xz; encrypted and split archives for ZIP
- Browse inside archives directly via `xxx.zip#/internal/path` — no extraction needed
- Search with configurable depth, wildcards, regex, and content matching; index cache for instant results

**Built-in Tools**
- Real PTY terminal (Termux core) with multi-tab sessions, normal / Root modes
- Lua script engine with file APIs, plus support for device Python interpreters; common scripts bundled
- Text / rich-text editors, image / video / audio viewers, PDF and web viewers
- AES-256-GCM file encryption (`.cry`) with PBKDF2-HMAC-SHA256 key derivation
- APK tool tray and a customizable launcher for uninstalled APKs

**File-Management Agent (AI)**
- OpenAI-compatible protocol with presets for OpenAI / DeepSeek / Kimi / Qwen
- 30+ local file tools; write operations require preview confirmation and support undo
- External MCP server support; sends file metadata only by default, no bundled API keys

**Experience**
- Simplified Chinese / English, switchable in-app with immediate effect
- Gallery document center (agreement / privacy / help / about) with a built-in feedback page
- No telemetry, no ads, MIT licensed

---

## Download & Installation

- Requires Android 7.0 (API 24) or later
- Download `app-release.apk` from the Assets below (or build a debug APK yourself — see the [README](README_EN.md))
- Grant "All files access" on first launch

> Root and Shizuku are optional enhancements and are not required for basic file management.

## Getting Started

1. In Settings, choose your language, search depth, and index cache preferences
2. To access system directories, authorize Shizuku or use Root mode
3. For AI features, enter your endpoint, model, and API key in Agent settings, then run "Test connection"
4. To reach a NAS or cloud drive, add a WebDAV / FTP / SMB / S3 location from the drawer

## Feedback

- In-app: drawer → Gallery → **Feedback** (device info can be attached automatically)
- GitHub: [open an issue](https://github.com/MetxStudio/FreeFile/issues/new) with your device model, Android version, and reproduction steps

## Known Limitations

- Archive encryption and splitting are ZIP-only; 7z compression does not support encryption yet
- Agent write operations target the local filesystem; remote locations and archive internals are mostly read-only
- No background media notification controls yet (video supports Picture-in-Picture)
- Long-running tasks run as foreground coroutines; no resumable transfers
- Test coverage is limited — edge cases may exist in this first release; reports are appreciated

## Roadmap

- Write support for remote locations and archive internals
- More viewers and tool capabilities
- Automated testing and CI
- Continued optimization for large directories, huge files, and low-memory devices

---

<p align="center">
  Thanks to everyone willing to try a first release.<br>
  If it helps you, a star means a lot.
p.s.The "idea" directory of the current code in the repo hasn't been deleted yet.Please delete it in your build.
</p>
