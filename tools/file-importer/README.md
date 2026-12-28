[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

# VBear-Docs Batch Folder Importer (`FileImporter.java`)

Zero-dependency single-file Java 25 CLI tool that calls the VBear-Docs REST API to batch-import a local directory hierarchy into **Tag Hierarchy + Documents + Files**.

## Features

- **Consistent English CLI & Log Output**: Console messages and log labels are always output in English (`en`) to avoid terminal code-page garbling across Windows CMD, PowerShell, Linux, and macOS (file/folder names in UTF-8 logs are preserved verbatim).
- **Permission Verification**: Automatically verifies after login that the account belongs to `tag_editor`, `administrators`, or holds `ADMIN` permission; aborts immediately otherwise.
- **Default File Extension Allowlist**: Imports common archive, document, and image formats (case-insensitive) by default; unlisted files are skipped and logged:
  - Archives: `zip`, `rar`, `7z`
  - Documents: `pdf`, `doc`, `docx`, `xls`, `xlsx`
  - Images: `png`, `jpg`, `jpeg`, `gif`, `webp`, `heic`, `svg`, `bmp`, `tif`, `tiff`
  - Customize with `--ext`, or pass `--ext all` to allow all extensions.
- **Directory → Tag Hierarchy**: Creates the target directory as the root tag (supports mounting under an existing parent tag via `--parent-tag`) and maps nested subdirectories to parent-child tags. Existing same-name sibling tags are reused; empty directories still create their corresponding tags.
- **Automatic Tag Sanitization (`--sanitize-tags`)**: Replaces spaces, colons (`:`, `：`), and special characters in folder names with `_` and truncates to 36 characters, logging both original and sanitized names. Without this flag, strict preflight validation aborts on invalid names.
- **Document Naming & Duplicate Handling**: Document titles omit file extensions (e.g., `SOP.pdf` → document `SOP`, file `SOP.pdf`). Duplicate filenames attach the current directory's tag to the earliest matching document (or log a warning and skip if read-only).
- **Full UTF-8 Logging**: Every run (including `--dry-run`) writes `import-yyyyMMdd-HHmmss.log` (or the path given by `--log`), recording directory-to-tag mappings, per-file statuses (`[IMPORT]`, `[DUP_TAG]`, `[SKIP_EXT]`, `[SKIP_HIDDEN]`, `[WARN_READONLY]`), and a summary.
- **Automatic Rollback & Transient Retry**: Automatically retries transient HTTP `500/502/503/504` responses and network timeouts/disconnects up to 3 times with backoff (`2s → 5s → 10s`, including idempotent orphan-file lookup before retrying ambiguous uploads). If an error still persists or a non-retryable `4xx` error occurs, execution halts immediately and rolls back newly created documents, tag modifications on existing documents, and newly created tags.

## Requirements

- **JDK 25+** for prebuilt `file-importer.jar` (or JDK 11+ when running `FileImporter.java` source directly via `java.net.http.HttpClient`)

## Usage

### Option A: Docker Container / Portable Jetty (Prebuilt `tools/file-importer/file-importer.jar`, Recommended)

Both the Docker image (`/app/tools/file-importer/file-importer.jar`) and Portable Jetty package (`tools/file-importer/file-importer.jar`) bundle a precompiled executable JAR containing all 16 language packs:

```bash
# 1. Run --dry-run preflight first and inspect the log summary
java -jar tools/file-importer/file-importer.jar --dir "/data/import/IT_Dept" --sanitize-tags --dry-run

# 2. Run actual import (inside Docker, connect directly to http://localhost:8080)
java -jar tools/file-importer/file-importer.jar --url http://localhost:8080 --user editor --dir "/data/import/IT_Dept" --sanitize-tags
```

### Option B: Run Single Source File Directly (Development Environment)

#### 1. Run `--dry-run` Preflight First (Recommended)

```bash
# Enable --sanitize-tags to convert spaces/colons to _ and output a preview log
java tools/file-importer/FileImporter.java --dir "D:\Import\IT_Dept" --sanitize-tags --dry-run
```

#### 2. Run Actual Import

```bash
# Windows / Linux — prompts securely for password and writes import-yyyyMMdd-HHmmss.log
java tools/file-importer/FileImporter.java \
  --url http://localhost:8080 \
  --user editor \
  --dir "D:\Import\IT_Dept" \
  --sanitize-tags

# Mount under an existing parent tag and specify a custom log file
java tools/file-importer/FileImporter.java \
  --url http://localhost:8080 \
  --user editor \
  --dir "D:\Import\IT_Dept" \
  --parent-tag "DocumentCenter" \
  --sanitize-tags \
  --log "D:\Import\result.log"

# Override allowed extensions (or pass --ext all)
java tools/file-importer/FileImporter.java \
  --url http://localhost:8080 \
  --user editor \
  --dir "D:\Import\IT_Dept" \
  --ext "pdf,docx,xlsx,pptx,txt"
```

## CLI Options

| Option | Required | Description |
| --- | :---: | --- |
| `--url <URL>` | Required for import | Server URL (e.g., `http://localhost:8080` or `https://docs.example.com`) |
| `--user, -u <username>` | Required for import | Account with `tag_editor` or `administrators` permission |
| `--dir, -d <path>` | Required | Local directory path to import |
| `--password, -p <password>` | Optional | Login password (prompted securely in terminal if omitted) |
| `--totp <code>` | Optional | 2FA TOTP verification code |
| `--parent-tag <name or ID>` | Optional | Mount the root folder tag under an existing parent tag |
| `--lang <locale>` | Optional | Document language code (default: auto-detected from server `default_language` via `/api/app`, fallback `eng`; e.g., `chi_tra`, `chi_sim`, `jpn`, `vie`) |
| `--ui-lang <locale>` | Optional | Deprecated (CLI and log output is always English) |
| `--ext <list or all>` | Optional | Override allowed extensions (comma-separated, or `all`) |
| `--sanitize-tags` | Optional | Automatically replace spaces, colons, and invalid characters in folder names with `_` |
| `--log <path>` | Optional | Custom UTF-8 log output path (default `import-yyyyMMdd-HHmmss.log`) |
| `--delay-ms <ms>` | Optional | Optional pause in milliseconds between imported files (default `0`) |
| `--dry-run` | Optional | Preflight and preview only; writes log without modifying the server |
| `--include-hidden` | Optional | Include hidden and temporary files (by default skips dotfiles, `Thumbs.db`, `desktop.ini`, `~$*`) |
| `-h, --help` | Optional | Show usage help |

## Large Batch Import & Memory / OCR Best Practices

- **JVM Heap (`JAVA_OPTIONS`)**: When importing hundreds of PDF/Office files—especially with AI Vision OCR (Ollama / OpenAI) enabled—ensure the VBear-Docs server has sufficient JVM heap memory (adjust based on available host/container RAM):
  ```yaml
  environment:
    JAVA_OPTIONS: "-Dfile.encoding=UTF-8 -Xmx4g"
  ```
- **Background Processing Concurrency**: VBear-Docs limits background file thumbnail / text / OCR workers to `2` by default; you can tune `DOCS_FILE_PROCESSING_CONCURRENCY` (`1`–`8`) or temporarily disable OCR in **Settings → OCR** during a large initial import, then re-enable it afterward.
- **Optional Pacing**: For very large imports on low-resource servers, pass `--delay-ms 200` (or similar) to pace API requests.
