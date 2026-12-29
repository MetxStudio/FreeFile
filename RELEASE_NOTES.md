# FreeFile X2-r1 — Tooling, Preview & Stability Update

> The "Open with" toolbox gets real editor-grade interactions, local Office layout rendering, and a batch of stability fixes.

X2-r1 focuses on the tools reached from **Open with**. Instead of stacked feature cards, the editor-style tools now behave like editors: scrollbars can be dragged, hex bytes can be edited in place, and Office documents are rendered with their actual layout instead of being flattened into plain text.

## Highlights

**Editor-grade interactions**
- Draggable vertical scrollbars across the text, hex, Markdown, JSON / XML, database-result, and comparison views, plus the rich-text visual editor and HTML preview
- Hex editing by physical keyboard with explicit nibble state, plus click-to-position and offset-based editing on large files
- Files up to 256 KiB can be edited by tapping a byte: a two-digit hex field appears with a dedicated 0–F keypad, reusing the existing undo / redo and save path
- The bottom status bar now wraps instead of clipping long information

**Office layout preview**
- DOCX / DOCM, XLSX / XLSM, and PPTX / PPTM are parsed locally into HTML and displayed in a sandboxed WebView — no third-party Office dependency and no new Gradle download
- Word: page size and margins, paragraph and run styles, tables, explicit page breaks, and related local images
- Excel: multiple worksheets, shared and inline strings, cached formula values, row / column dimensions, styles, hidden rows and columns, and merged cells
- PowerPoint: slide size and order, positioned shapes, text and images, basic fill / border / rotation, and proportional scaling
- Network access, content URIs, and external navigation are blocked; extracted media is limited to 32 MiB per file and 128 MiB total, and active SVG / EMF / WMF content is never extracted

**New utilities**
- **SO / ELF structure viewer**: ELF header, program headers, section table, symbol table (filterable, capped), dynamic dependencies, and SONAME, parsed purely in Kotlin with bounds checking
- **Ruler / spirit level**: horizontally scrollable centimetre and inch scale with calibration, plus an accelerometer bubble level
- **Sound-level meter**: microphone sampling with a 30-second curve, peak hold, and calibration offset
- **Image color picker**: tap any pixel to read HEX / RGB / HSL with a recent-color palette
- **FreePing**: the former NPMan tool is renamed to FreePing; the persisted tool id stays `npman` so existing preferences keep working

**Fixes**
- Fixed a crash in the text editor caused by a system scrollbar drawable being null on a programmatically created editor view
- Strengthened the Markdown renderer against very long lines and deep nesting, with plain-text fallback and bounded recursion
- Database tool: fixed the row-number column drifting during horizontal scrolling, added busy guards, and kept the cache copy recoverable when write-back fails
- Network tools: prevented duplicate request submission and moved TCP probing off the main thread

## Notes and limitations

- Office rendering is a local OOXML approximation, not a pixel-identical reproduction of Microsoft Office. Complex Word pagination, floating objects, headers and footers, Excel formula recalculation, charts and conditional formatting, and PowerPoint inheritance, group transforms, SmartArt, and animations remain limited.
- Legacy `.doc` / `.xls` / `.ppt` and encrypted documents still need conversion or decryption first.
- The sound-level meter is not acoustically calibrated; absolute values are indicative only.
- The ruler depends on the device's declared DPI; use the calibration controls for better accuracy.
- APK tooling (decompile / edit / repack) is scheduled for a later, separate module and is not part of this release.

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
