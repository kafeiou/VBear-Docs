[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

# Moodle 4.x / 5.x Exam Exporter & SQL Importer CLI (`moodle-exporter.jar`)

One-stop CLI tool to export quizzes, questions, and each examinee's **latest attempt scores & per-question responses** from **Moodle 4.0–4.5 / 5.x**, and import the generated SQL directly into FormosaBearV Online Exam.

- **GIFT Question Banks**: `gift/*.gift`
- **Review Spreadsheets (UTF-8 BOM)**: `quizzes_summary.csv`, `last_attempts.csv`
- **Idempotent SQL Scripts**: `import_postgres.sql`, `import_h2.sql`

> **All-in-One Fat JAR**  
> Prebuilt [`moodle-exporter.jar`](./moodle-exporter.jar) is included in this directory with **MariaDB/MySQL (LGPL-2.1)**, **PostgreSQL (BSD-2-Clause)**, and **H2 (MPL-2.0 / EPL-1.0)** JDBC drivers bundled — no extra JARs or DB CLI clients (`psql` / `h2-*.jar`) required. Exported usernames are normalized to lowercase with full per-question response snapshots (`answers` / `results` / `questions_snapshot`).

---

## Compatibility

| Item | Supported |
| :--- | :--- |
| **Moodle Version** | Moodle **4.0 – 4.5** & **5.x** (versioned question bank schema: `quiz_slots` → `question_references` → `question_bank_entries` → `question_versions` → `question`) |
| **Source DB** | MySQL 5.7 / 8.x, MariaDB 10.x / 11.x, PostgreSQL 12+ |
| **Target DB** | FormosaBearV Online Exam (H2, PostgreSQL, MariaDB / MySQL) |
| **Runtime** | Java 25+ |

---

## Step 1: Export from Moodle

### 1. Dry-Run (Count Only, No Files Written)

```bash
java -jar moodle-exporter.jar \
  --db-type mariadb \
  --host 127.0.0.1 \
  --port 3306 \
  --db bitnami_moodle \
  --user moodle_readonly \
  --password your_password \
  --dry-run
```

> **Security Tip**: Pass the password via environment variable instead of `--password` to keep it out of shell history (`MOODLE_DB_PASSWORD` or `DB_PASSWORD`):
> - Linux / macOS: `export MOODLE_DB_PASSWORD=your_password`
> - Windows PowerShell: `$env:MOODLE_DB_PASSWORD='your_password'`

### 2. Export from MySQL or MariaDB

```bash
java -jar moodle-exporter.jar \
  --db-type mariadb \
  --host 127.0.0.1 \
  --port 3306 \
  --db bitnami_moodle \
  --user moodle_readonly \
  --password your_password \
  --out ./moodle-export
```

Optionally assign take-exam access to one or more FormosaBearV groups (comma-separated or repeated `--allowed-group`):

```bash
java -jar moodle-exporter.jar \
  --db-type mariadb \
  --host 127.0.0.1 \
  --port 3306 \
  --db bitnami_moodle \
  --user moodle_readonly \
  --password your_password \
  --allowed-group common,ExamStudents \
  --out ./moodle-export
```

### 3. Export from PostgreSQL Moodle

```bash
java -jar moodle-exporter.jar \
  --db-type postgres \
  --host 127.0.0.1 \
  --port 5432 \
  --db moodle \
  --user moodle_readonly \
  --password your_password \
  --out ./moodle-export
```

---

## Step 2: Import into FormosaBearV

> **Important**: Always back up your FormosaBearV database first and ensure the **Online Exam** plugin is enabled. For H2, stop FormosaBearV before importing to avoid file lock errors.

Use the same `moodle-exporter.jar` with `--import-sql`:

### Case A: H2 Embedded Database (Portable or Default Docker)

```bash
java -jar moodle-exporter.jar \
  --import-sql ./moodle-export/import_h2.sql \
  --db-type h2 \
  --h2-path ./data/db/docs \
  --user sa \
  --password ""
```

> Omit `--password` if H2 has an empty password. Pass `--h2-path` without `.mv.db` (e.g., `C:\FormosaBearV\data\db\docs` or `/data/db/docs`; passing the `data` directory also auto-detects `data/db/docs.mv.db`). You can also pass `--allowed-group common,ExamStudents` during `--import-sql` to override the allowed groups of all imported exams.

### Case B: PostgreSQL Database

```bash
java -jar moodle-exporter.jar \
  --import-sql ./moodle-export/import_postgres.sql \
  --db-type postgres \
  --host 127.0.0.1 \
  --port 5432 \
  --db docs \
  --user docs \
  --password your_password
```

### Case C: MariaDB / MySQL Database

```bash
java -jar moodle-exporter.jar \
  --import-sql ./moodle-export/import_postgres.sql \
  --db-type mariadb \
  --host 127.0.0.1 \
  --port 3306 \
  --db docs \
  --user docs \
  --password your_password
```

---

## CLI Options

| Option | Default | Description |
| :--- | :--- | :--- |
| `--db-type <type>` | `mariadb` | Database type: `mariadb`, `mysql`, `postgres`, `h2` |
| `--host <host>` | `127.0.0.1` | Database host |
| `--port <port>` | `3306` / `5432` | Database port (`3306` for MariaDB/MySQL, `5432` for PostgreSQL) |
| `--db <name>` | *(required)* | Database name (e.g., `bitnami_moodle`, `docs`) |
| `--h2-path <path>` | *(required for H2)* | H2 database path without `.mv.db` |
| `--user <user>` | *(H2 default `sa`)* | Database username (read-only is sufficient for export) |
| `--password <pass>` | `MOODLE_DB_PASSWORD` / `DB_PASSWORD` | Database password |
| `--jdbc-url <url>` | *(optional)* | Full JDBC URL override (overrides `--db-type`/`--host`/`--port`/`--db`) |
| `--prefix <prefix>` | Auto-detected (typically `mdl_`) | Moodle table prefix |
| `--out <dir>` | `./moodle-export` | Output directory |
| `--allowed-group <names>` | *(empty)* | FormosaBearV group name(s) granted exam access (comma-separated or repeated; overrides existing groups when passed with `--import-sql`) |
| `--import-sql <file>` | *(empty)* | Import mode: execute SQL script against the target DB |
| `--dry-run` | `false` | Connect and report counts without writing files |
| `-h`, `--help` | — | Show usage help |

---

## Output Files & Rules

Generated artifacts in `--out`:
- `gift/*.gift`: Standard GIFT question bank per non-empty quiz (0-question quizzes skipped).
- `quizzes_summary.csv`: Summary of exported exam codes, revisions, status (`enabled` / `disabled`), and question counts.
- `last_attempts.csv`: Latest finished non-preview attempt per examinee & quiz.
- `import_postgres.sql` / `import_h2.sql`: **Idempotent** import scripts (only updates `moodle-quiz-%` keys; never touches other exams).
- `sync_users_postgres.sql` / `sync_users_h2.sql`: Optional manual batch user-link scripts.
- `export_report.txt`: Export summary and question-type conversion notes.

### Automatic Disabled Status
Quizzes are automatically marked **`disabled`** on import if:
1. Title contains disabled or legacy markers (`(停用)`, `（停用）`, `(舊)`, `（舊）`, or `停用`).
2. Superseded older versions of the same exam code when multiple revisions exist.

---

## Auto-Claim for Not-Yet-Created Accounts

If a Moodle examinee (lowercase `username`) does not yet have a FormosaBearV account at import time:

1. The script stores the attempt under `moodle-user:<username>` (or 35-char `mu:<md5>` when username > 24 chars to fit `PLD_IDUSER_C VARCHAR(36)`), immediately visible and searchable by username, name, and email in Score Records.
2. Once the user is created (or logs in via AD/LDAP for the first time, case-insensitively) and opens Online Exam, the backend **automatically claims and rebinds the attempt to their real `USE_ID_C`** with no manual SQL required.
3. **Conflict Guardrail**: If the user already retook the same exam in FormosaBearV before claiming, the newer FormosaBearV attempt is preserved and the stale placeholder row is removed.
