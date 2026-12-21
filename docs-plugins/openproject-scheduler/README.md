# OpenProject Routine Task Scheduler (`openproject-scheduler`)

Official built-in plugin for **VBear-Docs** that connects with **OpenProject** via OAuth2 (PKCE) + Admin API Token to automatically provision native 4-column open-only Boards and daily background recurring Work Packages (Weekly / Monthly / Quarterly / Yearly).

> [繁體中文版說明請見 README.zh-TW.md](README.zh-TW.md)

---

## Verified Compatibility

| Component | Tested Version | Notes |
| :--- | :--- | :--- |
| **OpenProject** | **16.6.3** | Tested against OpenProject API v3 (`/oauth/authorize`, `/oauth/token`, `/api/v3/users`, `/api/v3/projects`, `/api/v3/queries`, `/api/v3/grids`, `/api/v3/work_packages`). |
| **Native 4-Column Board** | OpenProject Boards module | Requires the **Boards** module (OpenProject Enterprise / Boards enabled on target projects). |
| **Transport** | **HTTPS** | OAuth2 Redirect URI must be served over HTTPS in production. |

---

## OAuth2 Application Setup Guide (Important)

In OpenProject, go to **Administration → Authentication → OAuth applications → + Application**:

1. **Name**: e.g. `VBear-Docs`
2. **Redirect URI**: Copy the exact URL shown in the plugin's Admin tab:
   ```text
   https://<your-docs-host>/api/plugin/openproject-scheduler/action/oauth_callback
   ```
3. **Scopes**: Check **`api_v3` (Full API v3 access)**.
4. **Confidentiality Mode — Choose Option A or Option B**:

| Mode | OpenProject Setting | VBear-Docs Plugin Setting | Notes |
| :--- | :--- | :--- | :--- |
| **Option A (Recommended): Public Client + PKCE (S256)** | **Uncheck** `Confidential` | Enter **`Client ID`** only; leave `Client Secret` **blank** | This plugin always uses OAuth2 Authorization Code + **PKCE (S256)**, so a Public Client works securely without managing a Client Secret. |
| **Option B: Confidential Client + PKCE (S256)** | **Check** `Confidential` | Enter both **`Client ID`** and **`Client Secret`** (encrypted with AES-256-GCM) | OpenProject displays `Client Secret` **only once** upon creation. Copy it immediately; if lost, delete and recreate the OAuth application or switch to Option A. |

### Troubleshooting OAuth2 Errors

- **`invalid_client` ("Client authentication failed due to unknown client, no client authentication included, or unsupported authentication method")**:
  1. Verify that **`OAuth2 Client ID`** in the plugin matches OpenProject's generated Client ID (not the application name or a browser-autofilled username such as `admin`).
  2. If **`Confidential`** is checked in OpenProject (Option B), **`OAuth2 Client Secret`** must be configured in the plugin; otherwise uncheck `Confidential` to use Option A.
  3. Confirm the **Redirect URI** matches character-for-character (including `https://` and no trailing slash).

---

## Key Features & Operational Behavior

- **Single Authorization Group (`OpenProjectUsers`)**: Enabling the plugin automatically creates the `OpenProjectUsers` group. Only members of `OpenProjectUsers` (and administrators) can see the plugin navigation entry and use the plugin.
- **OAuth2 Login Gate (`oauth_ever_logged_in`)**: The daily background scheduler **never** processes employees who have never signed in via OAuth2. Only active `OpenProjectUsers` members who have completed OAuth2 login at least once are scheduled.
- **Zero-Touch Yearly Project & Board Provisioning (Board First → Tasks Second)**:
  - If an authorized user completes OAuth2 login without manually choosing a project, the scheduler automatically selects their **most recently created private project** (`public = false`, sorted by `createdAt DESC`).
  - Before creating any Work Package, the plugin ensures a **year-tagged 4-column open-only (`status = o`) native Board** exists (e.g. `2026 年度例行清單看板`, or `{year}` placeholder format) using `POST /api/v3/queries` + `POST /api/v3/grids` filtering cleanly by subject prefix (`subject ~ "2026-W" / "2026-M" / "2026-Q" / "Y2026"`), keeping task descriptions completely clean without hidden markers.
  - **Automatic Next-Year Pre-Creation**: During **December (`12/01–12/31`)**, the plugin proactively pre-creates next year's Board (e.g. `2027 年度例行清單看板`) before Dec 31 so cross-year single-project workflows are ready ahead of Jan 1.
  - **Closed Tasks Auto-Hide from Board & Yearly Closed Work Packages View**:
    - Because all 4 board columns enforce `status = o` (open only), setting a task to **Closed** automatically removes it from the Board view while preserving the Work Package history in OpenProject.
    - Alongside each yearly Board (including December next-year pre-creation), the plugin automatically provisions two **project-scoped public Work Packages views** named **`{year} opened`** (`status = o`) and **`{year} closed`** (`status = c`) (e.g. `2026 opened`, `2026 closed`, `2027 opened`, `2027 closed`), both scoped to `startDate` within `{year}-01-01 .. {year}-12-31`.
    - **Design Assumption (Dedicated Private Project per Employee & Manager)**: This plugin assumes each employee (together with their direct manager) uses a dedicated **private OpenProject project** (`public = false`) continuously across years. Because the project itself is private, project-scoped public views (`public = true`) are **strictly invisible to non-members** while allowing both the employee and their manager to review yearly closed tasks reliably via Admin API Token without depending on user OAuth2 token lifetimes.
- **Perennial Calendar, Deduplication & Deleted-Task Protection**:
  - Year-prefixed period codes: Weekly (`2026-W01`–`2026-W52/W53`, Mon–Sat), Monthly (`2026-M01`–`2026-M12`, month-end), Quarterly (`2026-Q01`–`2026-Q04`, quarter-end), Yearly (`Y2026`, Dec 31), with no workday shifting.
  - Deduplicates across **all statuses (`status = *`, including Closed)** by `subject (case-insensitive) + startYear`, so closed tasks are never recreated.
  - **Daily Scheduled Sync vs Manual Run (Option C)**: The plugin records a rolling 2-year `dispatched_keys` history. If an employee deletes a task they do not need that week, the **daily background scheduler (`scheduled`) will NOT resurrect it** (`SKIP_DISPATCHED`). If a task was deleted by mistake, clicking **Run Current Period** manually ignores `dispatched_keys` (checking only OpenProject `status = *`) so the employee can recreate it on demand.
- **Project Archive & Clean Renewal (User & Admin)**:
  - Authorized users (for their own private projects) and administrators (on behalf of any bound user) can archive a project by renaming it to `archive_{year}_{projectName}` (customizable) while keeping it **active and browsable** (`active = true`) so past history, comments, and attachments remain accessible anytime.
  - When **Keep original project for continued use** is checked, the plugin uses OpenProject's native `POST /api/v3/projects/{id}/copy` to create a brand-new clean project with the original name & identifier (preserving members, optionally keeping work package titles without any comments/journals, and clearing all attachments/boards/queries/wiki/forums), provisions fresh yearly Boards & `opened`/`closed` views, and seamlessly switches the user's scheduler target to the new project.
- **Clean-Slate Disable Policy (`purge_on_disable: true`)**: Disabling the plugin removes all plugin configuration/logs in `T_PLUGIN_DATA` and deletes the `OpenProjectUsers` group in VBear-Docs while leaving all projects, boards, and work packages in OpenProject untouched.
