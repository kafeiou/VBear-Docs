[ English ](BACKUP_GUIDE.md) | [ 繁體中文 ](BACKUP_GUIDE.zh-TW.md)

# VBear Backup & Disaster Recovery Guide

VBear provides **two complementary backup & restore strategies** in **Settings ➔ Backup & Restore**, allowing you to choose between an all-in-one encrypted snapshot workflow (**Restic Full Backup**) and a decoupled OS-level workflow (**Lightweight ZIP + Robocopy / rsync**).

| Feature | Mode A: Built-in Restic Full Backup (Recommended) | Mode B: Lightweight ZIP + OS Sync (Dual-Layer) |
|---|---|---|
| **Scope** | Database (`dump.sql` + `config.json` + `manifest.json`) **AND** physical `storage/` files in one deduplicated encrypted snapshot | Lightweight ZIP (< 5 MB, DB + config only) via Web UI + `robocopy` / `rsync` for `storage/` |
| **Trigger** | Manual one-click from Web UI (Direct Admin only) | Manual ZIP download + Host cron / Task Scheduler |
| **Encryption & Deduplication** | Built-in AES-256 encryption & block-level deduplication | Depends on host storage / backup destination |
| **In-App Restore** | Requires `maintenance.mode=true` in `<data>/server.properties` ➔ pick snapshot in UI ➔ type short snapshot ID ➔ restores **both DB & `storage/`** | Requires `maintenance.mode=true` in `<data>/server.properties` ➔ copy `storage/` back manually ➔ upload ZIP in UI |
| **Maintenance Mode** | Hardened protection for **both Backup** (retains only the initiating session & built-in `admin` in strict read-only mode with an unclosable top banner & paused background jobs; kicks all other users including other admin groups, API keys, and share links) **and Restore** (kicks all users, HTTP 503 during restore) | Automatic during ZIP Restore (kicks all users, HTTP 503); ZIP download does not kick users |
| **Best For** | Docker, Linux, and Windows servers wanting turnkey full backup & disaster recovery from UI | Very large (100 GB+) deployments integrating with existing NAS / host sync pipelines |

---

## 1. Architecture Overview

```mermaid
flowchart TD
    subgraph VBearApp ["VBear Application"]
        direction TB
        AppDB[("Database (H2 / PostgreSQL)")]
        AppCfg["System Config (T_CONFIG)"]
        AppStorage[("Physical Files (storage/ directory)")]
    end

    subgraph ModeA ["Mode A: Built-in Restic Full Backup (Web UI)"]
        direction TB
        StageZip["1. Export temp vbear-db-backup.zip (dump.sql + config.json + manifest.json)"]
        ResticRun["2. restic backup --tag vbear-full (storage/ + temp ZIP)"]
        ResticRepo[("Encrypted Restic Repository (/backup or <data>/backup)")]
        StageZip --> ResticRun --> ResticRepo
    end

    subgraph ModeB ["Mode B: Dual-Layer Lightweight Backup"]
        direction TB
        ZipOut["Web UI: Streaming ZIP Export (dump.sql + config.json + manifest.json)"]
        HostSync["Host OS: Robocopy (Windows) / rsync (Linux) for storage/"]
        ExternalDisk[("External Backup Disk / NAS / Cloud")]
        HostSync --> ExternalDisk
    end

    AppDB & AppCfg --> StageZip
    AppStorage --> ResticRun
    AppDB & AppCfg --> ZipOut
    AppStorage --> HostSync
```

---

## 2. Physical Data & Backup Locations

### 2.1 Docker Compose Environment (Recommended)
In the official VBear Docker image (`Dockerfile` includes `restic` pre-installed), `docs.home` is `/data` and the default Restic repository path is `/backup`.

```yaml
services:
  vbear-docs:
    # Recommended: set a fixed hostname so Restic snapshots keep a stable Host name across container upgrades
    hostname: vbear-docs
    volumes:
      - ./docs/data:/data
      # Mount an external disk / NAS path here for Restic encrypted snapshots
      - ./docs/backup:/backup
```

- **Container paths**: `/data/storage` (files), `/data/delete` (trash), `/backup` (default Restic repo)
- **Host paths**: `./docs/data/storage`, `./docs/backup`

### 2.2 Windows Native / Portable Environment
- **Base Data Directory**: `%APPDATA%\VBear\Docs` (or `<portable>\data` when `-Ddocs.home` is set)
- **Physical Files**: `<data>\storage`
- **Default Restic Repository**: `<data>\backup` (customizable in the Web UI)
- **Out-of-the-Box Dual-OS Portable Bundling**: Official Portable packages automatically fetch, `SHA256SUMS`-verify, and bundle both Windows x64 (`bin\restic.exe`) and Linux x64 (`bin/restic`) at build time, requiring zero manual installation.
- **Smart Version-Aware Discovery**: If `RESTIC_BIN` is set, it always takes top priority. Otherwise, VBear scans `<data>\bin\restic.exe`, Portable `bin\restic.exe`, system `PATH`, and `C:\Program Files\restic\restic.exe`, automatically selecting the **newest executable semantic version** (tie-breaker: `<data>\bin` > Portable `bin` > `PATH`).

### 2.3 Linux / Unix Native Environment (Non-Docker)
- **Base Data Directory**: `/var/docs` (or custom `-Ddocs.home`)
- **Physical Files**: `<data>/storage`
- **Default Restic Repository**: `/backup` if it exists on disk, otherwise `<data>/backup`
- **Smart Discovery & Linux Permission Self-Healing**: `RESTIC_BIN` takes top priority; otherwise VBear selects the newest working executable across `<data>/bin/restic`, Portable `bin/restic` (`start.sh` automatically runs `chmod +x`), system `PATH`, `/usr/bin/restic`, `/usr/local/bin/restic`, and `/opt/homebrew/bin/restic`. Missing execute bits are automatically repaired to `0755` where writable; if `<data>/bin` resides on a `noexec` mount, VBear safely falls back to another working binary and surfaces a diagnostic warning in the UI.

---

## 3. Mode A: Built-in Restic Full Backup & Snapshot Restore

All Restic operations are restricted to **Direct Administrators** (impersonated sessions and API keys are blocked).

### 3.1 First-Time Setup (UI-Configured Password, No Pre-Init)
1. Log in as a direct **Admin** and open **Settings ➔ Backup & Restore**.
2. Scroll to **Restic Full Backup & Snapshot Restore (DB + Storage)**.
3. Click **"Set Password & Repo"**:
   - **Repository Path**: Leave blank to use the platform default (`/backup` in Docker, `<data>/backup` on Windows/Linux), or specify a custom local/mounted path (e.g., `D:\vbear-backup` or `/mnt/nas/vbear-backup`).
   - **Repository Password** (minimum 8 characters) + **Confirm Password**.
   - Click **Save**. The password is encrypted at rest using **AES-256-GCM** in `T_CONFIG` and is never exposed in API responses or logs.

> **Important Security & Behavior Notes**
> - **No pre-initialization**: Saving settings **never** runs `restic init` on an empty folder. The repository is initialized automatically only when you click **"Run Full Backup (DB + Files)"** for the first time.
> - **Mounting an existing repository**: If the target path already contains a Restic repository (e.g., migrated from another server), you only need to enter the original repository password **once** to unlock and verify it (confirmation is only required when creating a brand-new repository).
> - **Back up your password separately**: Without this password, encrypted Restic snapshots cannot be decrypted.
> - **Rotating the password later**: Once initialized, use **"Change Repo Password"** in the UI. VBear safely adds the new Restic key, verifies unlock, updates encrypted config, and only then removes the old key.

### 3.2 Running a Manual Full Backup (with Optional Backup Note)
1. Click **"Run Full Backup (DB + Files)"** to open the confirmation dialog. Optionally enter a single-line **Backup Note** (up to 200 characters, e.g., *"Pre-upgrade v4.0 backup"*), then click **"Start Full Backup"**.
   - **Self-contained metadata**: The note is written directly onto the Restic snapshot (as a pure-ASCII `note-b64:` tag, immune to OS locale differences and special characters) and inside `vbear-db-backup.zip`'s `manifest.json` + Audit Log. Notes remain intact permanently even after restoring older snapshots or performing cross-machine disaster recovery.
2. VBear enters **Backup Maintenance Mode** and runs asynchronously in the background (with a mutex lock preventing overlapping jobs):
   - **3-layer point-in-time consistency protection**:
     1. **Operator + built-in `admin` isolation**: Immediately revokes all sessions except the initiating backup session token and built-in `admin`, blocking all other users (including other `administrators` group members), external API keys (`fbv_...`), anonymous share links, and non-`admin` logins with HTTP `503 SystemBackingUp`.
     2. **Strict read-only mode + paused background schedulers**: Retained operators (`admin` / backup initiator) are restricted to read-only requests (`GET`/`HEAD` plus login/logout); any write attempt returns `503 SystemBackupReadOnly` with a non-disruptive toast warning, and background scheduled jobs (`InboxService`, `FileSizeService`, `OpenProjectSchedulerService`, `WebhookDeliveryService`, `NotificationCleanupService`) automatically skip new runs.
     3. **Instant unclosable top banner**: Allowed responses carry `X-VBear-Backing-Up: true` so the UI immediately displays an unclosable read-only warning banner with a shortcut to Backup Progress, auto-clearing once the backup completes.
   - Initializes the repository if this is the very first backup.
   - Exports a temporary `vbear-db-backup.zip` (`dump.sql` + `config.json` + `manifest.json` including any backup note).
   - Executes `restic backup --group-by host,paths --tag vbear-full` (plus the encoded note tag when provided) covering both `storage/` and `vbear-db-backup.zip`, preserving full parent-snapshot deduplication speed.
   - Deletes the temporary ZIP, exits Backup Maintenance Mode automatically, and refreshes the searchable, paginated **Backup Snapshots** table.

### 3.3 Restoring a Snapshot from the Web UI (Zero CLI Required)

```mermaid
sequenceDiagram
    autonumber
    actor Admin as Direct Admin
    actor Users as Online Users / New Logins
    participant Filter as RequestContextFilter (Maintenance Gate)
    participant VBear as ResticBackupService + BackupService
    participant Disk as Storage & Restic Repo

    Admin->>VBear: 1. Click Restore on snapshot & type short snapshot ID
    VBear->>Filter: 2. Activate SystemRestoreState (Maintenance Mode)
    Users->>Filter: Any API call or Login attempt
    Filter-->>Users: HTTP 503 SystemRestoring (kick out & show Maintenance banner)
    VBear->>Disk: 3. Verify vbear-db-backup.zip & check free disk space
    VBear->>Disk: 4. restic restore <snapshotId> to temp dir (native streaming, no mount needed)
    VBear->>Disk: 5. Move existing storage/ to storage_pre_restore_<timestamp> & swap in restored storage/
    VBear->>VBear: 6. Restore dump.sql + config.json (auto-rollback storage/ if DB restore fails)
    VBear->>VBear: 7. Re-encrypt Restic password with restored admin key, wipe all sessions, trigger Lucene reindex
    VBear->>Filter: 8. Exit Maintenance Mode (temp extract dir removed; storage_pre_restore_<timestamp> preserved)
    VBear-->>Admin: 9. Display completion notice & preserved path -> redirect to Login
```

1. **Enable server maintenance mode (required guardrail)**: To prevent accidental or unauthorized database overwrites during normal operation, restore controls are hidden in the UI and blocked (`403`) on the backend while `maintenance.mode=false`. Edit `<data>/server.properties` (Docker: `./docs/data/server.properties`) to set **`maintenance.mode=true`** (hot-reloaded automatically without restarting), then refresh **Settings ➔ Backup & Restore**.
2. In the **Backup Snapshots** table (paginated 10 / 20 / 50 rows, with keyword search across notes, snapshot IDs, timestamps, and tags), locate the target snapshot and click **"Restore"**.
3. Review the snapshot ID, timestamp, backup note, and paths, then **type the exact short snapshot ID** (e.g., `f6462cca`) to enable **"Confirm Restore"**.
4. During restoration:
   - **Global Maintenance Mode**: All other active users are immediately signed out (`503 SystemRestoring`), and the Login screen displays a **System Maintenance** notice until restoration completes. Only the initiating administrator's browser continues polling restore progress.
   - **Native bulk extraction**: Uses `restic restore` directly (works identically on Docker, Linux, and **Windows** — no `restic mount` / FUSE required).
   - **Disk space check & rollback**: Checks free space before modifying live data. Existing physical files are moved to `<data>/storage_pre_restore_<yyyyMMdd_HHmmss>` before swapping; if database restoration fails, VBear automatically rolls back `storage/`.
   - **Post-restore safety copy**: Upon success, the temporary extraction folder is removed, while **`storage_pre_restore_<yyyyMMdd_HHmmss>` is intentionally preserved** on disk. Its exact path is displayed on screen and recorded in the audit log — once you verify the restored system, delete that folder manually to reclaim disk space.
5. **Disable maintenance mode**: After signing back in and verifying the restored data, set **`maintenance.mode=false`** in `<data>/server.properties` to hide and lock the web restore controls again.

### 3.4 Cross-Machine Disaster Recovery (Initial Setup Wizard — Zero CLI, No Manual `maintenance.mode`)
When rebuilding or migrating onto a brand-new blank server (copying only your `backup/` folder):
1. Mount or copy your existing Restic backup folder into the new server's default backup directory (Docker: `./docs/backup:/backup`, Portable/Windows: `<data>\backup`, or any custom path).
2. Start VBear and sign in as the default `admin`:
   - The mandatory **Initial Setup Wizard** automatically detects an existing Restic repository (`config`) in the default backup path and guides you straight into **"Restore from Existing Restic Backup"** — **no manual `server.properties` edit for `maintenance.mode=true` is needed on an uninitialized blank server**.
3. Confirm (or adjust) the repository path, enter the **original Restic password once**, and click **"Unlock & List Snapshots"** (never pre-initializes empty folders or mutates the database).
4. Pick the target snapshot (searchable & paginated), acknowledge the confirmation, and click **"Start Migration Restore"**.
5. VBear restores both `storage/` and the database, re-encrypts the Restic credentials using the **restored `admin` key**, wipes all sessions, and **immediately locks** `file_encrypt_locked=true` so strict `maintenance.mode=true` protection resumes automatically.
6. After redirecting to the Login page, sign in using the **original server's administrator account** — your Restic repository is already unlocked and ready for future incremental backups.

> If the new server has already completed initial setup (`file_encrypt_locked=true`), enable `maintenance.mode=true` in `<data>/server.properties` and follow **Section 3.3** in **Settings ➔ Backup & Restore**.

#### Credentials Behavior After Migration Restore
Whether restoring via **Restic Full Restore** or **Lightweight ZIP Restore**, credentials behave as follows:

| Credential Layer | Active Credentials After Restore | Notes |
|---|---|---|
| **Database Connection Credentials**<br>(PostgreSQL `DATABASE_USER` / `DATABASE_PASSWORD`, or embedded H2 `sa`) | **Always keeps the NEW server's settings** | Backup archives (Restic / ZIP) **never store** database connection credentials and never modify PostgreSQL user passwords. You can freely set brand-new PostgreSQL credentials on the new host, and cross-engine **H2 ↔ PostgreSQL** migration works seamlessly. |
| **VBear Web Login Accounts**<br>(`admin` and all users in `T_USER`) | **Restored to the ORIGINAL server's credentials** | `dump.sql` restores all users, password hashes, private keys, 2FA, and LDAP settings and wipes active sessions. Sign back in using the **original server's `admin` password** from that snapshot. |
| **Restic Repository Password** | **Automatically preserves the password used to unlock** | Re-encrypted at the end of restore using the restored `admin` private key so future incremental backups work immediately without re-configuration. |

### 3.5 Maintenance-Mode Restic Binary Upgrade (SHA-256 Verified & Linux `noexec` Preflight)
In **Settings ➔ Backup & Restore**, a Direct Admin can click **"Check / Upgrade Restic"** to inspect the active binary version, source (`RESTIC_BIN`, `data/bin`, `Portable Bundled`, `PATH`, or `System`), and latest official release on GitHub (`restic/restic`).
- **Strict Maintenance Gate**: Executing the binary upgrade requires `maintenance.mode=true` in `<data>/server.properties` (hot-reloaded without restarting; refresh the page) and no active backup/restore job (otherwise blocked with `403`).
- **Defense-in-Depth Verification**:
  1. Hard-locked to official `github.com/restic/restic/releases` HTTPS endpoints (no user-supplied URLs accepted).
  2. Downloads official `SHA256SUMS` and strictly verifies the archive SHA-256 digest before extraction; any mismatch immediately aborts and preserves the existing binary.
  3. Extracts to a staging file inside `<data>/bin/`, enforces POSIX `0755` permissions on Linux/macOS, and executes `version` **in place** inside `<data>/bin/` (catching `noexec` mounts and architecture mismatches before overwriting anything), then atomically swaps into `<data>/bin/restic(.exe)`.
  4. Persists cleanly across Docker container upgrades (`./docs/data/bin/restic`), while version-aware discovery guarantees you never get pinned to an older `<data>/bin/restic` if a newer Docker image or Portable build ships a newer release.
  5. Offline / air-gapped servers gracefully report connectivity failure without affecting local backup or restore operations.

### 3.6 Maintenance-Mode Snapshot Deletion (`forget`) & Independent Space Pruning (`prune`)
To prevent accidental or unauthorized erasure of backup history during daily operation, deleting Restic snapshots and pruning repository space share the **same strict maintenance gate** as snapshot restoration:
- **Required Gate**: Direct `ADMIN` (no impersonation, no API keys) **AND** `<data>/server.properties` set to **`maintenance.mode=true`** (hot-reloaded without restarting). When `maintenance.mode=false`, all selection checkboxes, delete buttons, and the Prune button are hidden in the UI and blocked (`403 MaintenanceModeRequired`) on the backend. Deletion/pruning is never exposed in the blank-server Initial Setup Wizard.
- **Single & Current-Page Batch Delete (`restic forget`)**:
  - Supports deleting an individual snapshot (requires typing its exact **short snapshot ID**) or selecting multiple snapshots on the **current page** (up to 100 per batch; switching pages or searching automatically clears selection; requires typing **`DELETE`**).
  - Allows deleting all snapshots down to 0 (displays a prominent red warning when removing the last remaining backup(s)).
  - Runs asynchronously in the background **without disconnecting online users or locking the site read-only** (mutually exclusive only with other Restic backup/restore/upgrade/prune jobs).
- **Independent Space Reclamation (`restic prune`)**:
  - Deleting snapshots (`forget`) removes snapshot metadata quickly without immediately freeing disk blocks. Click the standalone **"Prune Space"** button whenever ready to run `restic prune` asynchronously in the background (also does not disconnect online users).
  - Local filesystem repositories display cached **Repository Disk Usage** (refreshed on manual refresh or after backup/delete/prune jobs) and report exact reclaimed bytes upon completion.
  - *Tip*: On very large repositories (100 GB+), `restic prune` performs heavy disk I/O and may take several minutes — running during off-peak hours is recommended. Remember to set `maintenance.mode=false` afterward.

### 3.7 Understanding Restic CLI Snapshot Fields (`Host` & `Tags`)
When inspecting the repository directly from the command line (`restic -r /backup snapshots`), you will see the following `Tags` and `Host` values:

- **`vbear-full` tag**: Identifies snapshots created by VBear's full backup workflow (containing both `storage/` and `vbear-db-backup.zip`), making them easy to distinguish if the repository is shared with other backups.
- **`note-b64:<encoded>` tag (Backup Note)**:
  - Backup notes are encoded as **UTF-8 Base64URL (pure ASCII)** directly on the Restic snapshot metadata and automatically decoded back to human-readable text in the VBear Web UI (plain CLI tags formatted as `--tag note:<text>` are also supported).
  - **Why Base64URL instead of raw text**: `restic backup --tag` splits tags on commas (`,`), and passing multi-language strings (Chinese, Japanese, Vietnamese, quotes, spaces) via process arguments can break or garble under Windows codepages or minimal non-UTF-8 containers. Pure-ASCII `note-b64:` guarantees zero character corruption across all platforms, keeps notes self-contained inside the repository for cross-machine disaster recovery, and works with `--group-by host,paths` so varying notes never slow down parent-snapshot deduplication.
  - To decode a `note-b64:` tag directly in a Linux terminal:
    ```bash
    echo '<value-after-note-b64:>' | tr '_-' '/+' | base64 -d; echo
    ```
- **`Host` column (12-character hex ID in Docker)**:
  - When a Docker container does not specify `hostname`, Docker assigns the container's 12-character Container ID (e.g., `a8a056e6b293`) as its hostname, which changes whenever the container is recreated during an upgrade.
  - **Disk space is unaffected**: Restic deduplication operates repository-wide by content hash, so changing `Host` never duplicates stored data blocks.
  - **Incremental scan speed**: Because backups run with `--group-by host,paths`, a changed `Host` causes the first backup after recreation to re-read `storage/` to verify hashes instead of skipping unchanged files via the parent snapshot. Setting a fixed `hostname: vbear-docs` in `docker-compose.yml` keeps `restic snapshots` readable and preserves fast parent-snapshot lookup across upgrades.

---

## 4. Mode B: Lightweight ZIP + OS-Level Incremental Sync (Dual-Layer)

For ultra-large deployments (100 GB+) where physical storage is already synchronized by host-level backup software, the original decoupled workflow remains fully supported.

### 4.1 Step 1: Download Database & Configuration ZIP via Web UI
1. Log in as **Admin** ➔ **Settings ➔ Backup & Restore**.
2. Optionally enter a short **Backup Note** (max 200 chars), then click **"Download Backup Archive (ZIP)"**.
3. VBear streams a lightweight ZIP (< 5 MB) with a standard timestamp filename containing `dump.sql`, `config.json`, and `manifest.json` (which records the `"note"` field when provided, alongside the Audit Log).

### 4.2 Step 2: Sync `storage/` at the OS Level

**Windows (Robocopy):**
```powershell
robocopy "$env:APPDATA\VBear\Docs\storage" "D:\Backup\VBear\storage" /MIR /R:3 /W:5 /MT:8 /NP /LOG:"D:\Backup\VBear\backup.log"
```

**Docker / Linux (rsync):**
```bash
rsync -avz --delete --progress ./docs/data/storage/ /backup/vbear/storage/
```

### 4.3 Restoring a Lightweight ZIP
1. Place your backed-up `storage/` directory onto the target host (`./docs/data/storage` for Docker or `<data>\storage` on Windows/Linux), and set **`maintenance.mode=true`** in `<data>/server.properties` (hot-reloaded without restarting).
2. Start VBear, log in as a **Direct Admin**, and go to **Settings ➔ Backup & Restore**.
3. Upload the lightweight backup ZIP in the **Restore Backup** card and click **"Start Restore"**.
   - **Built-in Guardrail**: Because the lightweight ZIP contains no `storage/` entries, existing on-disk files are **never deleted**; when `maintenance.mode=false`, the restore card is hidden and the API returns `403`.
   - **Maintenance Mode**: ZIP restoration also activates global maintenance mode (signing out all users, blocking logins with HTTP 503 during restore), wipes all old sessions on completion, and triggers background Lucene full-text reindexing (`RebuildIndexAsyncEvent`).
4. After signing back in and verifying the restored system, set **`maintenance.mode=false`** in `<data>/server.properties`.
