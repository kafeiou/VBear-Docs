[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

Demo https://vbear.kafeiou.pw/    
account : admin    
password : Demo@2026     
• All demo accounts use the same password: Demo@2026

# VBear-Docs (4.0.0)

**VBear-Docs** *(a.k.a. **VBear**)* — is an open-source, lightweight document management system for individuals and businesses.

[![License: GPL v2](https://img.shields.io/badge/License-GPL%20v2-blue.svg)](https://www.gnu.org/licenses/old-licenses/gpl-2.0.en.html)

> **Fork Notice**: This repository is forked from [https://github.com/sismics/docs](https://github.com/sismics/docs) (version `1.12`), modernized and maintained independently starting from version **`2.01`**.

<details>
<summary><strong>Multilingual Short Names (16 Languages)</strong></summary>

| Language | Short Name | Language | Short Name |
|---|---|---|---|
| English (`en`) | **VBear-Docs** *(a.k.a. VBear)* | Italiano (`it`) | **VBear-Docs** *(a.k.a. VOrso Docs)* |
| 繁體中文 (`zh_TW`) | **VBear-Docs** *(a.k.a. V熊文管)* | Português (`pt`) | **VBear-Docs** *(a.k.a. VUrso Docs)* |
| 简体中文 (`zh_CN`) | **VBear-Docs** *(a.k.a. V熊文管)* | Português BR (`pt_BR`) | **VBear-Docs** *(a.k.a. VUrso Docs)* |
| 日本語 (`ja`) | **VBear-Docs** *(a.k.a. Vクマ文書)* | Polski (`pl`) | **VBear-Docs** *(a.k.a. VMiś Docs)* |
| Tiếng Việt (`vi`) | **VBear-Docs** *(a.k.a. VBear Hồ sơ)* | Русский (`ru`) | **VBear-Docs** *(a.k.a. VBear Докс)* |
| Deutsch (`de`) | **VBear-Docs** *(a.k.a. VBär Doku)* | Ελληνικά (`el`) | **VBear-Docs** *(a.k.a. VBear Έγγραφα)* |
| Français (`fr`) | **VBear-Docs** *(a.k.a. VBear Doc)* | Shqip (`sq_AL`) | **VBear-Docs** *(a.k.a. VBear Dok)* |
| Español (`es`) | **VBear-Docs** *(a.k.a. VOso Docs)* | Српски (`sr`) | **VBear-Docs** *(a.k.a. VBear Докс)* |

</details>

![VBear Login](docs-web/src/main/resources/image/login.png)

## Features

- **Modern Architecture & Portable Deployment**: Built on Java 25 (LTS), Eclipse Jetty 12, and a modern Vue 3 + PrimeVue 4 + Vite 7 + TypeScript frontend (with Light/Dark themes and full offline support), supporting standard WAR deployment, Docker containers, and a zero-install Standalone Portable Edition.
- **Multi-Format & Interactive Office Previews**: Supports images, videos, PDF, Office documents (`.doc`, `.docx`, `.xls`, `.xlsx`, `.ppt`, `.pptx`, `.odt`, `.ods`, `.odp`), Markdown, HTML, and plain text with pure-Java local rendering (plus OnlyOffice high-fidelity PDF preview when enabled), dynamic anti-leak watermark overlay, and bundled Pan-CJK font rendering.
- **Optional OnlyOffice Online Editing**: Connect an OnlyOffice Document Server (same-host Docker Compose profile or external host, self-signed HTTPS supported) to edit Word, Excel, PowerPoint, and PDF in the browser with configurable format toggles, co-editing, and explicit-save versioning (see [ONLYOFFICE_GUIDE.md](ONLYOFFICE_GUIDE.md)).
- **Online File Version Diff**: Built-in, zero-dependency version comparison for Word, Excel (multi-sheet), Plain Text, and PDF files—controlled by admin format toggles, restricted to users with document edit (`WRITE`) permission, and integrated with download copy-blocking and preview watermarks.
- **Full-Text Search & Extensible AI OCR**: Powered by Apache Lucene (with instant suggestions and highlighting) and an extensible OCR pipeline supporting local Tesseract, Ollama Vision AI, and OpenAI-compatible Vision APIs with smart per-page PDF text detection and automatic fallback.
- **Hierarchical Tags, Personal Private Space & Report Export**: Multi-level nested tag tree navigation with automatic ancestor permission inheritance, customizable security boundaries, per-user owner-only Personal Space, and hierarchical tag report/archive export (PDF, HTML, Excel, and JSON ZIP).
- **Granular Document, Tag & Share Download Security**: User/group access control, global, tag-level hard-lock (inheriting down subtags), and per-document download controls, share-level export restrictions and visitor upload/file-drop modes, and 256-bit AES storage encryption.
- **Enterprise Authentication, Delegation & Offboarding Governance**: Supports internal authentication, multi-LDAP directory failover integration with LDAPS/STARTTLS and connection testing, Two-Factor Authentication (TOTP), dual-scope user delegation (full Act-As account switching and workflow-scoped no-switch approval), instant session revocation on account deactivation, and one-click asset and permission handover.
- **Full System Backup, Restore & Disaster Recovery**: Built-in Restic encrypted deduplicated full backup (DB + physical files) with one-click snapshot restore, fresh-server migration restore right from the Initial Setup Wizard, maintenance-mode verified Restic upgrades, and streaming lightweight ZIP backup with H2 ↔ PostgreSQL migration support.
- **Document Lifecycle, Trash & Collaboration**: File versioning with custom version labels, Trash / Recycle Bin recovery, Dublin Core and custom metadata, document review workflows, comments, audit logs, per-user storage quotas (including unlimited quota support), and URL sharing.
- **Automated Import, Desktop Tray Client & Integration**: EML email import, automated IMAP inbox scanning, customizable SMTP notifications, RESTful Web API, outgoing Webhooks, and standalone companion tools including a zero-dependency JDK 21+ desktop system-tray pending workflow notifier (`tools/workflow-tray-client/`).
- **Official Built-in Plugin Platform**: Provides only officially reviewed built-in plugins (third-party ZIP uploads are disabled; new plugins must be submitted via Pull Request to the [official GitHub repository](https://github.com/kafeiou/VBear-Docs) for official integration), featuring lazy registration on first enable, zero-restart enable/disable and manual version upgrade lifecycle, sandboxed UI containers, protected tag governance, 16-language plugin i18n standard, and Java `PluginHandler` SPI (including the built-in **Online Exam** official plugin; see [Plugin Development Guide](docs-plugins/PLUGIN_GUIDE.md) and [AI Plugin Rules](docs-plugins/AGENTS.md)).
- **Runtime SBOM & System Monitoring**: Admin-only Software Bill of Materials (SBOM) inventory with CycloneDX 1.5 JSON and CSV export, unified HikariCP database pool monitoring, real-time index and preview rebuild progress tracking with optional OCR reprocessing, and server log monitoring.
- **Multilingual User Interface & Built-in Manuals**: Comprehensive internationalization covering 16 languages (English, French, German, Spanish, Italian, Portuguese, Brazilian Portuguese, Polish, Russian, Greek, Albanian, Serbian, Japanese, Vietnamese, Traditional Chinese, and Simplified Chinese), with built-in multi-language PDF user manuals available in [`docs-manuals/dist/`](docs-manuals/dist/).

## Building and Running from Source

### Prerequisites

- **JDK 25**
- **Apache Maven 3.8+**
- **Tesseract 4+**, **ffmpeg**, and **mediainfo**

### Project Structure

- `docs-core`: Persistence layer, JPA entities, DAOs, full-text indexing, and document processing services
- `docs-web-common`: Shared JAX-RS filters, security providers, and REST utilities
- `docs-web`: REST API resources and Vue 3 (PrimeVue 4, Vite 7, Pinia 3, TypeScript) web application
- `docs-plugins`: Plugin development guides, showcase plugins (`online-exam`), and distributable `.zip` packages
- `docs-manuals`: Multi-language user manual sources (`src/`) and ready-to-read PDF manuals ([`dist/`](docs-manuals/dist/))
- `tools`: Zero-dependency companion Java utilities (`file-importer`, `moodle-exporter`, `workflow-api-client`, and the JDK 21+ desktop `workflow-tray-client`)

### Build All Modules & Generate Deployable WAR

From the project root directory, run:

```bash
mvn clean package -DskipTests
```
*(or `mvn clean install -DskipTests`)*

This build uses `frontend-maven-plugin` to automatically download a portable Node.js runtime into `target/`, bundle and minify the frontend assets into `dist/`, and generate the clean, deployable WAR archive (`docs-web-4.0.0.war`, without raw `src/` directories) — **requiring only JDK 25 and Maven on the host machine**:

```text
docs-web/target/docs-web-4.0.0.war
```

### Build Standalone Portable Edition (No Docker Required)

Run the one-click packaging script from the project root:

```bash
# Windows (or simply double-click package-portable.bat)
.\package-portable.bat

# Linux / macOS
chmod +x package-portable.sh && ./package-portable.sh
```

This automatically downloads the base Jetty 12 ZIP into `tools/jetty/` if absent, compiles the WAR, assembles all modules, and outputs:

```text
target/VBear-Docs-4.0.0-portable.zip
```

Simply unzip this package on any computer with Java 25 and run `start.bat` or `./start.sh`!

### Run Development Server (Jetty 12.1 EE10)

From the `docs-web` directory:

```bash
mvn jetty:run
```

---

## Running with Docker

> **Important Prerequisite**: Because the `Dockerfile` packages `docs-web/target/docs-web-*.war` into the container (`/app/webapps/docs.war`), **you must first compile the project with Maven** (`mvn clean package -DskipTests`) before building the Docker image (`docker build` or `docker compose up --build`).

```bash
# Step 1: Build the WAR archive with Maven first
mvn clean package -DskipTests

# Step 2: Build the Docker image (or use docker compose)
docker build -t vbear-docs:4.0.0 .
```

A `Dockerfile` is included to build a self-contained container image based on Ubuntu 26.04 LTS with OpenJDK 25, Jetty 12.1 (`ee10`), Tesseract OCR, `ffmpeg`, and `mediainfo`, listening on port `8080`.

If no PostgreSQL configuration is provided, an embedded H2 2.3 database is used (suitable for testing only; use PostgreSQL for production deployments).

- **Default admin credentials**: username `admin`, password `superSecure` (change immediately in production).
- **Data volume**: mount a persistent volume to `/data`.
- **Base URL**: defaults to `http://localhost:8080`, directly configurable in Admin Settings under General Settings, or customizable via `DOCS_BASE_URL`.

### Environment Variables

- **General**
  - `JAVA_OPTIONS`: JVM flags passed to Jetty (default `"-Dfile.encoding=UTF-8 -Xmx4g"`; adjust `-Xmx` according to available host/container RAM, e.g., `-Xmx2g` to `-Xmx4g` for batch PDF/OCR processing).
  - `DOCS_FILE_PROCESSING_CONCURRENCY`: Maximum concurrent background file thumbnail / text / OCR workers (`1` to `8`, default `2`).
  - `DOCS_BASE_URL`: Base URL used by the application when generating external links.
  - `DOCS_GLOBAL_QUOTA`: Default storage quota (in bytes) applied to users.
  - `DOCS_BCRYPT_WORK`: Work factor for bcrypt password hashing (`4` to `31`, default `10`).
- **Admin Initialization**
  - `DOCS_ADMIN_EMAIL_INIT`: Initial email address for the `admin` user.
  - `DOCS_ADMIN_PASSWORD_INIT`: Initial bcrypt password hash for the `admin` user (escape `$` with `$$` in Docker Compose).
- **Database**
  - `DATABASE_URL`: JDBC connection string for Hibernate (e.g., `jdbc:postgresql://db:5432/vbear`).
  - `DATABASE_USER`: Database username.
  - `DATABASE_PASSWORD`: Database password.
  - `DATABASE_POOL_SIZE`: Unified HikariCP connection pool max size (`5` to `100`, default `30`).
  - `DATABASE_LEAK_DETECTION_MS`: Optional HikariCP slow-checkout warning threshold in milliseconds (default `180000`; `0` disables).
- **Language**
  - `DOCS_DEFAULT_LANGUAGE`: Default OCR/document language (`eng`, `fra`, `ita`, `deu`, `spa`, `por`, `pol`, `rus`, `ukr`, `ara`, `hin`, `chi_sim`, `chi_tra`, `jpn`, `tha`, `kor`, `nld`, `tur`, `heb`, `hun`, `fin`, `swe`, `lav`, `dan`).
- **Email (SMTP)**
  - `DOCS_SMTP_HOSTNAME`: SMTP server hostname.
  - `DOCS_SMTP_PORT`: SMTP server port.
  - `DOCS_SMTP_USERNAME`: SMTP username.
  - `DOCS_SMTP_PASSWORD`: SMTP password.

## Docker Compose Examples

In the following examples some passwords are exposed in cleartext. This was done in order to keep the examples simple. We strongly encourage you to use variables with an `.env` file or other means to securely store your passwords.

### Default, using PostgreSQL

```yaml
version: '3'
services:
# VBear-Docs Application
  vbear-docs:
    image: kafeiou/vbear-docs:latest
    restart: unless-stopped
    ports:
      # Map internal port to host
      - "8080:8080"
    environment:
      # JVM options (adjust -Xmx based on host/container RAM)
      JAVA_OPTIONS: "-Dfile.encoding=UTF-8 -Xmx4g"
      # Base url to be used
      DOCS_BASE_URL: "https://docs.example.com"
      # Set the admin email
      DOCS_ADMIN_EMAIL_INIT: "admin@example.com"
      # Set the admin password (in this example: "superSecure")
      DOCS_ADMIN_PASSWORD_INIT: "$$2a$$05$$PcMNUbJvsk7QHFSfEIDaIOjk1VI9/E7IPjTKx.jkjPxkx2EOKSoPS"
      # Setup the database connection. "vbear-db" is the hostname
      # and "vbear" is the name of the database the application
      # will connect to.
      DATABASE_URL: "jdbc:postgresql://vbear-db:5432/vbear"
      DATABASE_USER: "vbear_db_user"
      DATABASE_PASSWORD: "vbear_db_password"
      DATABASE_POOL_SIZE: "30"
    volumes:
      - ./docs/data:/data
    networks:
      - docker-internal
      - internet
    depends_on:
      - vbear-db

# DB for vbear
  vbear-db:
    image: postgres:16-alpine
    restart: unless-stopped
    expose:
      - 5432
    environment:
      POSTGRES_USER: "vbear_db_user"
      POSTGRES_PASSWORD: "vbear_db_password"
      POSTGRES_DB: "vbear"
    volumes:
      - ./docs/db:/var/lib/postgresql/data
    networks:
      - docker-internal

networks:
  # Network without internet access. The db does not need
  # access to the host network.
  docker-internal:
    driver: bridge
    internal: true
  internet:
    driver: bridge
```

### Using the internal database (only for testing)

```yaml
version: '3'
services:
# VBear-Docs Application
  vbear-docs:
    image: kafeiou/vbear-docs:latest
    restart: unless-stopped
    ports:
      # Map internal port to host
      - "8080:8080"
    environment:
      # JVM options (adjust -Xmx based on host/container RAM)
      JAVA_OPTIONS: "-Dfile.encoding=UTF-8 -Xmx4g"
      # Base url to be used
      DOCS_BASE_URL: "https://docs.example.com"
      # Set the admin email
      DOCS_ADMIN_EMAIL_INIT: "admin@example.com"
      # Set the admin password (in this example: "superSecure")
      DOCS_ADMIN_PASSWORD_INIT: "$$2a$$05$$PcMNUbJvsk7QHFSfEIDaIOjk1VI9/E7IPjTKx.jkjPxkx2EOKSoPS"
    volumes:
      - ./docs/data:/data
```

## License

Released under the terms of the GNU General Public License v2.0 (GPL-2.0). See `COPYING` for full license text.
