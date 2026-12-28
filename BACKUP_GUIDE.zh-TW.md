[ English ](BACKUP_GUIDE.md) | [ 繁體中文 ](BACKUP_GUIDE.zh-TW.md)

# VBear 系統備份與災難復原維運指南 (Backup & Disaster Recovery Guide)

VBear 在 **設置 ➔ 備份與還原** 中提供 **兩套互補的備份與還原機制**：整合式加密快照（**內建 Restic 完整備份與還原**），以及原有的分離式架構（**輕量 ZIP ＋ 作業系統層級同步**），可依部署規模與維運習慣彈性選用。

| 比較項目 | 方案 A：內建 Restic 完整備份與還原（推薦） | 方案 B：輕量 ZIP ＋ 主機同步（二階段分離式） |
|---|---|---|
| **備份範圍** | 單一加密去重快照同時包含資料庫設定壓縮檔（`dump.sql` + `config.json` + `manifest.json`）**與 `storage/` 實體檔案** | 網頁下載輕量 ZIP（僅 DB 與設定，通常 < 5 MB）＋ 主機 `robocopy` / `rsync` 同步 `storage/` |
| **觸發方式** | 網頁 UI 手動一鍵觸發（限直屬管理員，不自動排程） | 網頁下載 ZIP ＋ 作業系統排程 |
| **加密與去重** | 內建 AES-256 加密與區塊級增量去重 | 依賴宿主機儲存／外部備份設備 |
| **網頁一鍵還原** | 須先於 `<data>/server.properties` 開啟 `maintenance.mode=true` ➔ 快照清單選一顆快照 ➔ 輸入短 ID 確認 ➔ **一次還原 DB 與 `storage/`** | 須先於 `<data>/server.properties` 開啟 `maintenance.mode=true` ➔ 手動放回 `storage/` ➔ 網頁上傳 ZIP 還原 DB |
| **維護模式保護** | **備份與還原雙重硬核保護**：備份中僅留發起者 Session 與內建 `admin`（強制全站唯讀＋頂部不可關閉橫幅＋暫停背景排程），其餘帳號（含其他管理群組）、API Key 與分享連結一律踢出；還原中踢出所有人（`503` 維護頁） | ZIP 還原期間啟用維護模式（踢出所有人）；輕量 ZIP 下載不踢人 |
| **適用情境** | Docker / Linux / Windows 希望透過網頁一站完成完整備份、換機與災難復原 | 100 GB 以上超大型環境，已有獨立 NAS／主機層級排程同步流程 |

---

## 1. 雙模式備份架構總覽

```mermaid
flowchart TD
    subgraph VBearApp ["VBear 應用程式"]
        direction TB
        AppDB[("資料庫 (H2 / PostgreSQL)")]
        AppCfg["系統設定 (T_CONFIG)"]
        AppStorage[("實體檔案 (storage/ 目錄)")]
    end

    subgraph ModeA ["方案 A：內建 Restic 完整備份 (Web UI)"]
        direction TB
        StageZip["1. 匯出暫存 vbear-db-backup.zip (dump.sql + config.json + manifest.json)"]
        ResticRun["2. 執行 restic backup --tag vbear-full (storage/ + 暫存 ZIP)"]
        ResticRepo[("加密去重 Restic 儲存庫 (/backup 或 <data>/backup)")]
        StageZip --> ResticRun --> ResticRepo
    end

    subgraph ModeB ["方案 B：二階段輕量分離式備份"]
        direction TB
        ZipOut["Web UI：串流匯出輕量 ZIP (dump.sql + config.json + manifest.json)"]
        HostSync["主機 OS：Robocopy (Windows) / rsync (Linux) 增量同步 storage/"]
        ExternalDisk[("外部備份硬碟 / NAS / 雲端儲存")]
        HostSync --> ExternalDisk
    end

    AppDB & AppCfg --> StageZip
    AppStorage --> ResticRun
    AppDB & AppCfg --> ZipOut
    AppStorage --> HostSync
```

---

## 2. 實體檔案與備份目錄位置

### 2.1 Docker Compose 環境（官方推薦）
官方 VBear Docker 映像檔已內建 `restic`，`docs.home` 為 `/data`，Restic 預設儲存庫路徑為 `/backup`。

```yaml
services:
  vbear-docs:
    # 強烈建議設定固定 hostname，避免升級重建容器時 Restic 的 Host 變成隨機 12 碼容器 ID
    hostname: vbear-docs
    volumes:
      - ./docs/data:/data
      # 建議掛載到獨立磁碟或 NAS，存放 Restic 加密去重快照
      - ./docs/backup:/backup
```

- **容器內路徑**：`/data/storage`（實體檔案）、`/data/delete`（回收桶）、`/backup`（Restic 預設儲存庫）
- **宿主機對應路徑**：`./docs/data/storage`、`./docs/backup`

### 2.2 Windows 原生／Portable 環境
- **基礎資料目錄**：`%APPDATA%\VBear\Docs`（若啟動參數有設 `-Ddocs.home`，例如 Portable 的 `data\`，則以該路徑為準）
- **實體檔案目錄**：`<data>\storage`
- **Restic 預設儲存庫**：`<data>\backup`（可在網頁 UI 自訂為其他磁碟如 `D:\vbear-backup`）
- **Portable 開箱即用雙平台內建**：官方 Portable 發行包已於打包時自動查詢並經 `SHA256SUMS` 驗證內建 Windows x64（`bin\restic.exe`）與 Linux x64（`bin/restic`），無須手動安裝即可立即備份與還原。
- **Restic 執行檔智慧版本擇優**：若設定環境變數 `RESTIC_BIN` 則無條件優先採用；其餘自動掃描 `<data>\bin\restic.exe`、Portable `bin\restic.exe`、系統 `PATH` 與 `C:\Program Files\restic\restic.exe`，**自動挑選最新版本**（同版本優先 `<data>\bin` > Portable `bin` > 系統 `PATH`）。

### 2.3 Linux / Unix 原生環境（非 Docker）
- **基礎資料目錄**：`/var/docs`（或自訂 `-Ddocs.home`）
- **實體檔案目錄**：`<data>/storage`
- **Restic 預設儲存庫**：若主機存在 `/backup` 則預設使用 `/backup`，否則預設 `<data>/backup`
- **Restic 執行檔智慧版本擇優與權限自癒**：`RESTIC_BIN` 環境變數優先；其餘在 `<data>/bin/restic`、Portable `bin/restic`（`start.sh` 啟動時自動執行 `chmod +x`）、系統 `PATH`、`/usr/bin/restic`、`/usr/local/bin/restic`、`/opt/homebrew/bin/restic` 之間自動挑選最新且可執行的版本。若檔案遺失執行位元將自動嘗試補齊 `0755`；若 `<data>/bin` 位於 `noexec` 掛載分區，會安全跳過回退並於介面顯示診斷警訊。

---

## 3. 方案 A：內建 Restic 完整備份與一鍵快照還原

所有 Restic 設定、備份與還原 API 均嚴格限定 **直屬管理員（Direct ADMIN）** 執行（禁止變身帳號與 API Key）。

### 3.1 首次設定（網頁 UI 設定密碼，系統絕不預先 init）
1. 以直屬管理員登入 VBear ➔ 進入 **設置 ➔ 備份與還原**。
2. 捲動至 **Restic 完整備份與快照還原（資料庫＋檔案）** 區塊。
3. 點擊 **「設定儲存庫與密碼」**：
   - **儲存庫路徑**：留空將自動套用平台預設值（Docker `/backup`、Windows／Linux `<data>/backup`），或自訂掛載路徑。
   - **儲存庫密碼**（至少 8 字元）＋ **再次確認密碼**。
   - 點擊 **儲存**。密碼會以 **AES-256-GCM** 加密儲存於 `T_CONFIG`，API 永不回傳明文，亦不會寫入系統日誌。

> **重要安全與行為說明**
> - **絕不預先初始化**：儲存設定時**不會**對空目錄執行 `restic init`；只有首次按下 **「立即執行完整備份（DB + 檔案）」** 時才會初始化儲存庫並立即產出第一顆快照。
> - **掛載既有備份庫**：若目標路徑下已存在 Restic 儲存庫（例如從舊主機掛進來的 `/backup`），僅需輸入**單次**原儲存庫密碼即可解鎖驗證（建立新倉庫時才需兩次確認），密碼不符會直接攔截提示。
> - **務必另行妥善保存密碼**：忘記此密碼將無法解密還原任何歷史快照。
> - **日後變更密碼**：已初始化後若要更換密碼，請使用 UI 上的 **「變更現有儲存庫密碼」** 按鈕；系統會安全執行「新增金鑰 ➔ 驗證可用 ➔ 更新系統加密設定 ➔ 移除舊金鑰」，避免鎖死儲存庫。

### 3.2 執行手動完整備份（支援選填備份備註）
1. 點擊 **「立即執行完整備份（DB + 檔案）」** 開啟確認對話框，可選填單行 **備份備註**（上限 200 字元，例如「升級 4.0 前備份」），再點擊 **「開始完整備份」**。
   - **備註隨快照永久留存**：備註會以純 ASCII 的 `note-b64:` 標籤直接寫入該顆 Restic 快照中繼資料（完全免疫非 UTF-8 語系環境與特殊符號），並同步記錄於 `vbear-db-backup.zip` 的 `manifest.json` 與系統稽核日誌；即使日後還原舊快照或換新主機災難復原，所有歷史快照的備註皆完整保留。
2. 系統立刻進入 **備份維護模式** 並於背景以互斥鎖非同步執行（確保資料庫與實體檔案同一時間點一致，不超時、不重複併發）：
   - **三層一致性硬核隔離**：
     1. **單一操作者＋內建 `admin` 隔離**：立刻清除除了「發起備份之該筆 Session」與「內建 `admin` 帳號」之外的所有線上 Session（含其他 `administrators` 管理群組帳號、一般員工與變身 Session），並以 HTTP `503 SystemBackingUp` 阻擋非授權存取、外部 API Key（`fbv_...`）、匿名公開分享連結與非 `admin` 登入。
     2. **全站唯讀＋暫停背景排程**：留任的發起者與內建 `admin` 僅允許唯讀查詢（`GET` / `HEAD`）與登入／登出，任何寫入異動皆回傳 `503 SystemBackupReadOnly` 並跳出唯讀提示（不踢回登入頁）；背景排程（掃描收件匣、Webhook、檔案大小補算、外掛排程、通知清理）同步自動略過新輪次。
     3. **頂部不可關閉警示橫幅**：後端回應附帶 `X-VBear-Backing-Up: true` 標頭，前端即時於頂部顯示不可關閉的唯讀警示橫幅與「查看備份進度」捷徑，備份完成後自動收起。
   - 首次執行時自動初始化 Restic 儲存庫。
   - 匯出暫存 `vbear-db-backup.zip`（內含 `dump.sql` + `config.json` + 含備註之 `manifest.json`）。
   - 執行 `restic backup --group-by host,paths --tag vbear-full`（有填備註時附加編碼標籤）同時備份 `storage/` 與 `vbear-db-backup.zip`，確保不同備註不影響父快照快速去重。
   - 備份完成後自動刪除暫存 ZIP、自動解除備份維護模式（不登出管理員），並更新下方支援**關鍵字搜尋**與分頁（10 / 20 / 50 筆）的 **備份快照紀錄** 表格。

### 3.3 直接從網頁一鍵還原指定快照（免指令、免 `restic mount`）

```mermaid
sequenceDiagram
    autonumber
    actor Admin as 直屬管理員
    actor Users as 線上使用者 / 新登入者
    participant Filter as RequestContextFilter (維護閘道)
    participant VBear as ResticBackupService + BackupService
    participant Disk as 磁碟 storage 與 Restic 儲存庫

    Admin->>VBear: 1. 點選快照「還原」並輸入快照短 ID 二次確認
    VBear->>Filter: 2. 開啟 SystemRestoreState 全域維護模式
    Users->>Filter: 任何 API 請求或登入嘗試
    Filter-->>Users: 回傳 HTTP 503 SystemRestoring (踢出並顯示系統維護中)
    VBear->>Disk: 3. 驗證快照含 vbear-db-backup.zip 並檢查磁碟剩餘空間
    VBear->>Disk: 4. 執行 restic restore <snapshotId> 串流解壓至暫存目錄 (原生支援 Windows/Linux)
    VBear->>Disk: 5. 將現有 storage/ 改名保留為 storage_pre_restore_<時間戳> 並套用新檔案
    VBear->>VBear: 6. 還原 dump.sql + config.json (若 DB 還原失敗自動回滾 storage/)
    VBear->>VBear: 7. 以還原後的金鑰重加密保留 Restic 設定、清空所有 Session、重建 Lucene 索引
    VBear->>Filter: 8. 關閉維護模式 (刪除暫存解壓目錄；保留 storage_pre_restore_<時間戳>)
    VBear-->>Admin: 9. 顯示還原完成與舊檔留存路徑 ➔ 導回登入頁
```

1. **開啟伺服器維護模式（必填防呆）**：為防止平時誤觸或帳號外洩造成正式資料庫覆蓋，網頁還原按鈕預設隱藏且後端封鎖（`403`）。執行還原前，請先於主機開啟 `<data>/server.properties`（Docker 為 `./docs/data/server.properties`）將 `maintenance.mode=false` 改為 **`maintenance.mode=true`**（熱載入、免重啟），再重新整理 **設置 ➔ 備份與還原** 頁面。
2. 在 **備份快照紀錄** 表格中（支援依備註、快照 ID、建立時間關鍵字搜尋與分頁）找到目標時間點的快照，點擊該列的 **「還原」** 按鈕。
3. 核對快照 ID、建立時間、備份備註與路徑後，在確認欄**手動輸入該快照的短 ID**（例如 `f6462cca`），再點選 **「確定還原此快照」**。
4. 還原期間系統自動提供以下保護：
   - **全域維護模式**：所有其他線上使用者會立即被強制登出（`503 SystemRestoring`），新開啟登入頁者會看到 **「系統維護中：正在執行資料還原」** 提示並暫時鎖定登入；僅發起還原的管理者畫面會持續顯示階段進度。
   - **跨平台原生大量還原**：透過 `restic restore` 多執行緒串流解壓（Docker、Linux 與 **Windows** 全部原生支援，完全不依賴 `restic mount` / FUSE）。
   - **空間預檢與失敗回滾**：動手改檔前會先檢查磁碟剩餘空間與 DB 備份完整性；若資料庫還原中途失敗，會自動將原 `storage/` 回滾復原。
   - **保守留存原實體檔案**：還原成功後，系統會自動清除暫存解壓目錄，但**刻意保留原本的 `storage_pre_restore_<yyyyMMdd_HHmmss>` 目錄**並在完成畫面與稽核紀錄顯示完整路徑；請於登入確認資料與附件皆正常後，手動刪除該目錄以釋放硬碟空間。
5. **關閉維護模式**：登入確認資料無誤後，請記得將 `<data>/server.properties` 改回 **`maintenance.mode=false`**，以關閉網頁還原入口。

### 3.4 換新主機災難復原 SOP（初始化精靈自動偵測，免指令、免手動改維護模式）
當伺服器損毀或遷移至全新空白主機時（僅需把舊機的 `backup/` 複製過去）：
1. 將舊有的 Restic 備份目錄掛載／複製到新主機預設備份位置（Docker 掛 `./docs/backup:/backup`，Portable / Windows 放 `<data>\backup`，或任意自訂路徑）。
2. 啟動全新的 VBear 並以預設 `admin` 登入：
   - 系統於強制 **「首次系統初始化」精靈** 中會自動偵測預設備份路徑是否已含 Restic 倉庫（`config`），並直接引導切換至 **「從現有 Restic 備份移轉還原」** 模式（**空白未初始化系統免手動修改 `server.properties` 開啟 `maintenance.mode=true`**）。
3. 確認（或修改）儲存庫路徑，輸入**單次原 Restic 備份密碼**並點擊 **「解鎖並讀取快照」**（系統絕不會對空目錄預先 `init`，也不會寫入未驗證設定）。
4. 從快照清單挑選目標時間點（支援搜尋與分頁）➔ 勾選確認 ➔ 點擊 **「立即開始移轉還原」**！
5. 系統自動一次還原 `storage/` 與資料庫、以**還原後的 `admin` 私鑰**重新加密保存 Restic 設定、清空所有舊 Session，並**立即鎖定為已初始化狀態（`file_encrypt_locked=true`）**，自動恢復嚴格的 `maintenance.mode=true` 還原門檻。
6. 畫面自動導回登入頁後，請改用 **「原伺服器」的管理員帳號與密碼** 登入即可正常使用（後續新增備份會直接沿用已解密掛載之 Restic 儲存庫）。

> 若新伺服器已完成過全新初始化（已非空白狀態），請依 **3.3 節** 先於 `<data>/server.properties` 開啟 `maintenance.mode=true` 後至 **設置 ➔ 備份與還原** 解鎖並還原。

#### 移轉還原後的各層帳號密碼說明
無論使用 **Restic 完整還原** 或 **輕量 ZIP 還原**，三種憑證的歸屬如下：

| 帳密類型 | 還原後沿用哪一邊？ | 說明 |
|---|---|---|
| **資料庫連線帳密**<br>（PostgreSQL `DATABASE_USER` / `DATABASE_PASSWORD`，或 H2 內嵌 `sa`） | **一律維持「新伺服器」的設定** | 備份檔（Restic / ZIP）**不包含**資料庫連線帳密，還原僅透過新機既有連線寫入資料表，絕不會覆蓋新機 PostgreSQL 帳密；新機可放心使用全新密碼，亦支援 **H2 ↔ PostgreSQL 跨庫移轉還原**。 |
| **VBear 網頁登入帳密**<br>（`admin` 與所有使用者、`T_USER`） | **還原為「舊伺服器（快照當時）」的帳密** | `dump.sql` 會完整還原所有帳號、密碼雜湊、私鑰、2FA 與 LDAP 設定並清空所有 Session；還原導回登入頁後請改用**舊機當時的 `admin` 密碼**登入。 |
| **Restic 備份倉庫密碼** | **自動保留剛剛解鎖輸入的密碼** | 還原最後會自動以還原後的 `admin` 私鑰重新加密保存倉庫路徑與密碼，重登後無須重設即可繼續增量備份。 |

### 3.5 維護模式線上升級 Restic 執行檔（SHA-256 驗證 ＋ Linux `noexec` 防護）
在 **設置 ➔ 備份與還原** 的 Restic 區塊中，直屬管理員可隨時點擊 **「檢查 / 升級 Restic」** 檢視目前生效版本、執行檔來源（`RESTIC_BIN`、`data/bin`、`Portable 內建`、`PATH` 或系統路徑）以及官方 GitHub Releases（`restic/restic`）最新穩定版。
- **維護模式安全門檻**：實際下載與寫入升級按鈕僅於 `<data>/server.properties` 設定 **`maintenance.mode=true`**（熱載入免重啟，重新整理頁面即可生效）且無執行中備份／還原任務時開放（非維護模式回傳 `403`）。
- **多層安全驗證流程**：
  1. 來源嚴格鎖定官方 `github.com/restic/restic/releases`，不接受任何外部自訂 URL。
  2. 強制下載官方 `SHA256SUMS` 並比對壓縮檔 SHA-256 雜湊，不符立即丟棄且保留原檔。
  3. 解壓至 `<data>/bin/` 同目錄暫存檔，於 Linux/macOS 自動賦予 POSIX `0755` 權限並**原地執行 `version` 預檢**（主動驗證磁碟非 `noexec` 掛載且 CPU 架構相容），通過後才原子替換為 `<data>/bin/restic(.exe)`。
  4. 升級後的二進位保存在持久化的 `<data>/bin/` 中（Docker 對應 `./docs/data/bin/restic`），容器重建不遺失；且因系統採版本擇優機制，日後若升級至內含更新版 `restic` 的 Docker 映像或 Portable，亦不會被舊版 `<data>/bin/restic` 卡住。
  5. 離線環境下若無法連線 GitHub，僅提示離線訊息，完全不影響既有備份與還原運作。

### 3.6 維護模式快照刪除（`forget`）與獨立空間清理（`prune`）
為避免日常維運手滑或帳號外洩導致歷史備份遭一次清空，網頁刪除 Restic 快照與清理磁碟空間與「快照還原」共用**最高等級安全門檻**：
- **嚴格門檻**：須同時滿足 **直屬管理員（Direct ADMIN，禁變身、禁 API Key）＋ `<data>/server.properties` 開啟 `maintenance.mode=true`**（熱載入免重啟）。平時 `maintenance.mode=false` 時，前端完全隱藏勾選欄、單列刪除、批次刪除與「清理空間」按鈕，後端一律回傳 `403 MaintenanceModeRequired`；空白機初始化移轉精靈亦永不提供刪除或清理功能。
- **單顆與當前分頁批次刪除（`restic forget`）**：
  - 支援單列**刪除單顆快照**（二次確認須輸入該**快照短 ID**）與勾選**當前分頁多顆快照批次刪除**（單次上限 100 顆；切換分頁或重新搜尋自動清空勾選防誤刪；二次確認須輸入 **`DELETE`**）。
  - 允許刪至剩餘 0 顆快照；當選取會清空倉庫內所有備份時，確認對話框會顯示醒目紅色警告。
  - 於背景非同步執行（與其他備份／還原／升級／清理作業互斥），因僅操作備份倉庫、不動資料庫與 `storage/`，**不會踢出線上使用者亦不鎖定全站**。
- **獨立空間清理（`restic prune`）**：
  - 刪除快照（`forget`）僅秒速移除快照索引、尚未實際釋放硬碟空間；刪除完成後系統會提示「建議清理空間」，您可批次整理完所有舊快照後再點擊獨立的 **「清理空間 (Prune)」** 按鈕於背景非同步回收未引用區塊（同樣不踢線上使用者）。
  - 本機磁碟倉庫會透過記憶體快取顯示 **本機倉庫磁碟佔用**（避免輪詢反覆掃描磁碟），並於 Prune 完成後在狀態橫幅與稽核日誌回報實際釋放空間與前後容量。
  - *提醒*：超大型倉庫（100 GB+）執行 `restic prune` 磁碟讀寫較高且可能耗時數分鐘，建議於離峰時段執行；整理完成後請記得將 `maintenance.mode` 改回 `false`。

### 3.7 Restic CLI 快照欄位說明（`Host` 與 `Tags`）
若直接在伺服器終端機執行 `restic -r /backup snapshots` 檢視快照，會看到類似下方的 `Host` 與 `Tags` 欄位，設計用意如下：

- **`vbear-full` 標籤**：標記該顆快照是由 VBear 網頁觸發的系統完整備份（同時含 `storage/` 與 `vbear-db-backup.zip`），方便在同一個 Restic 儲存庫中與其他外部或手動快照區隔。
- **`note-b64:<編碼字串>` 標籤（備份備註）**：
  - VBear 會將您輸入的備份備註以 **UTF-8 轉 Base64URL（純 ASCII 英數）** 寫入快照標籤，網頁介面讀取時會自動解碼還原為原本的多語系文字（亦相容手動 CLI 下 `--tag note:純文字` 的明文備註）。
  - **為何不直接寫明文中文**：`restic backup --tag` 會以英文逗號 `,` 切割多標籤，且不同作業系統（Windows Big5／精簡版非 UTF-8 容器）傳遞多語系參數容易亂碼或被特殊符號截斷；採用純 ASCII `note-b64:` 可 100% 避免逗號、空白、引號與多語系亂碼問題，並讓備註直接跟著儲存庫走（換機復原不遺失），同時搭配 `--group-by host,paths` 確保不影響父快照去重速度。
  - 若在 Linux 終端機臨時想直接解碼檢視該備註明文，可執行：
    ```bash
    echo '<note-b64:後面的字串>' | tr '_-' '/+' | base64 -d; echo
    ```
- **`Host` 欄位（Docker 環境常見 12 碼英數）**：
  - Docker 容器未設定 `hostname` 時會自動以 12 碼容器 ID（例如 `a8a056e6b293`）作為主機名稱，每次升級映像檔重建容器時此 ID 都會更換。
  - **對空間無影響**：Restic 的去重機制屬於全儲存庫內容雜湊層級，即使更換 `Host`，重複的檔案區塊依然**不會**重複佔用硬碟空間。
  - **對備份速度的影響**：由於備份採 `--group-by host,paths`，更換 `Host` 後第一次備份會因找不到同 `Host` 父快照而重新掃描比對一次 `storage/`；於 `docker-compose.yml` 設定固定 `hostname: vbear-docs` 即可讓快照清單易讀，且升級容器後仍直接命中父快照維持秒級增量速度。

---

## 4. 方案 B：輕量 ZIP ＋ 作業系統層級增量同步（二階段分離式）

若您的環境檔案量達數百 GB 且已由外部備份工具管理 `storage/`，系統完整保留原本的二階段輕量備份流程。

### 4.1 步驟一：由網頁後台下載資料庫與組態輕量 ZIP
1. 以管理員身分登入 VBear ➔ **設置 ➔ 備份與還原**。
2. 可選填簡短的 **備份備註**（上限 200 字元），再點選 **「下載備份檔案 (ZIP)」**。
3. 系統以標準時間戳檔名即時串流產出包含 `dump.sql`、`config.json` 與 `manifest.json`（若有填寫備註會記錄於 `"note"` 欄位並寫入稽核日誌）的輕量壓縮檔（通常 < 5 MB）。

### 4.2 步驟二：作業系統層級增量同步 `storage/`

**Windows（Robocopy）：**
```powershell
robocopy "$env:APPDATA\VBear\Docs\storage" "D:\Backup\VBear\storage" /MIR /R:3 /W:5 /MT:8 /NP /LOG:"D:\Backup\VBear\backup.log"
```

**Docker / Linux（rsync）：**
```bash
rsync -avz --delete --progress ./docs/data/storage/ /backup/vbear/storage/
```

### 4.3 輕量 ZIP 還原流程
1. 先將備份好的 `storage/` 實體檔案放回目標主機目錄（Docker 為 `./docs/data/storage`，Windows／Linux 為 `<data>\storage`），並將 `<data>/server.properties` 設為 **`maintenance.mode=true`**（熱載入、免重啟）。
2. 啟動系統並以 **直屬管理員** 登入 ➔ **設置 ➔ 備份與還原**。
3. 將輕量 ZIP 拖入 **「還原備份」** 區塊並點擊 **「開始還原」**：
   - **安全防呆**：當上傳的 ZIP 不含 `storage/` 時，系統**絕對不會清空**磁碟上既有的實體檔案；平時 `maintenance.mode=false` 時本還原區塊隱藏且 API 鎖定 `403`。
   - **維護模式保護**：ZIP 還原同樣會自動開啟全域維護模式（還原期間踢出其他線上使用者並對新登入者顯示「系統維護中」），完成後清空所有舊 Session 並於背景自動重建 Lucene 全文索引（`RebuildIndexAsyncEvent`）。
4. 登入確認還原無誤後，請將 `<data>/server.properties` 改回 **`maintenance.mode=false`**。
