[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

# VBear-Docs 資料夾批次匯入工具 (`FileImporter.java`)

零外部相依的單檔 Java 25 CLI 工具，直接呼叫 VBear-Docs 現有 REST API，將本機資料夾階層批次匯入為「標籤階層 + 文件 + 檔案」。

## 功能特色

- **統一英文終端與 Log 輸出**：終端機訊息與 Log 標籤一律採英文輸出，避免在 Windows CMD（Big5/CP950）與各平台終端產生亂碼（UTF-8 Log 內的中文資料夾與檔名仍完整保留）。
- **權限控管**：登入後自動檢核帳號是否屬於 `tag_editor`、`administrators` 群組或具備 `ADMIN` 權限；不符立即中止。
- **預設副檔名白名單**：預設僅匯入常見壓縮、文件與圖片格式（不分大小寫），不在清單內的檔案自動跳過並記錄於 Log：
  - 壓縮檔：`zip`, `rar`, `7z`
  - 文件檔：`pdf`, `doc`, `docx`, `xls`, `xlsx`
  - 圖片檔：`png`, `jpg`, `jpeg`, `gif`, `webp`, `heic`, `svg`, `bmp`, `tif`, `tiff`
  - 可透過 `--ext` 自訂清單，或 `--ext all` 不限制副檔名。
- **目錄 → 標籤階層**：指定目錄本身建立為根標籤（支援 `--parent-tag` 掛載在既有父標籤下），多層子目錄建立父子標籤階層；同父層已有同名標籤則沿用；空資料夾仍建立對應標籤。
- **特殊字元自動轉換（`--sanitize-tags`）**：加上 `--sanitize-tags` 會自動將資料夾名稱中的空白、冒號（`:`、`：`）等特殊字元轉為 `_` 並截斷至 36 字元，同時於 Log 記錄原始目錄名與轉換後的標籤名；未加時則採嚴格預檢中止。
- **文件命名與重複檔名處理**：文件標題不含副檔名（例：`SOP.pdf` → 文件 `SOP`、檔案 `SOP.pdf`）；重複檔名以最早建立的文件為主並補掛目前目錄的標籤（無寫入權限時印出警告略過）。
- **全程 UTF-8 Log 紀錄**：每次執行（含 `--dry-run`）皆自動寫出 `import-yyyyMMdd-HHmmss.log`（或由 `--log` 指定），清楚紀錄每個目錄對應的標籤名、每個檔案匯入或跳過原因（`[IMPORT]`、`[DUP_TAG]`、`[SKIP_EXT]`、`[SKIP_HIDDEN]`、`[WARN_READONLY]`）與總計摘要。
- **瞬時錯誤自動重試與失敗還原（Rollback）**：遇到瞬時 HTTP `500/502/503/504` 或網路逾時／瞬斷會自動退避重試最多 3 次（間隔 `2s → 5s → 10s`，上傳遇不確定狀態重試前會先比對孤兒暫存檔避免重複上傳）；若仍連續失敗或遇不可重試的 `4xx` 錯誤，才立即終止並自動還原本次新建的文件、修改過標籤的既有文件與新建的標籤。

## 系統需求

- 預編譯 `file-importer.jar` 需 **JDK 25+**（直接執行 `FileImporter.java` 原始碼則相容 JDK 11+，內建 `java.net.http.HttpClient`，免安裝任何外部 JAR）

## 使用方式

### 方式 A：Docker 容器／Jetty 可攜版（使用隨附的 `tools/file-importer/file-importer.jar`，推薦）

Docker 映像檔（`/app/tools/file-importer/file-importer.jar`）與 Jetty 可攜版（`tools/file-importer/file-importer.jar`）皆已內建編譯完成且包含全部 16 國語系的單一可執行 JAR：

```bash
# 1. 先試跑 --dry-run 預檢與檢視 Log 結論（可匯入 / 不可匯入）
java -jar tools/file-importer/file-importer.jar --dir "/data/import/資訊部" --sanitize-tags --dry-run

# 2. 正式匯入（Docker 容器內直接連本機 http://localhost:8080）
java -jar tools/file-importer/file-importer.jar --url http://localhost:8080 --user editor --dir "/data/import/資訊部" --sanitize-tags
```

### 方式 B：直接執行單一原始碼（開發環境）

#### 1. 先執行 `--dry-run` 預檢並檢視 Log（推薦）

```bash
# 啟用 --sanitize-tags 自動將目錄空白／冒號轉為 _，並輸出預覽 Log
java tools/file-importer/FileImporter.java --dir "D:\Import\資訊部" --sanitize-tags --dry-run
```

#### 2. 正式匯入

```bash
# Windows / Linux — 密碼由終端機安全隱藏輸入，自動產生 import-yyyyMMdd-HHmmss.log
java tools/file-importer/FileImporter.java \
  --url http://localhost:8080 \
  --user editor \
  --dir "D:\Import\資訊部" \
  --sanitize-tags

# 掛載於既有父標籤「文件中心」之下，並自訂 Log 檔名
java tools/file-importer/FileImporter.java \
  --url http://localhost:8080 \
  --user editor \
  --dir "D:\Import\資訊部" \
  --parent-tag "文件中心" \
  --sanitize-tags \
  --log "D:\Import\result.log"

# 若要額外允許其他副檔名（或不限副檔名）
java tools/file-importer/FileImporter.java \
  --url http://localhost:8080 \
  --user editor \
  --dir "D:\Import\資訊部" \
  --ext "pdf,docx,xlsx,pptx,txt"
```

## 參數一覽

| 參數 | 必要 | 說明 |
| --- | :---: | --- |
| `--url <URL>` | 正式匯入必填 | 系統網址（例如 `http://localhost:8080` 或 `https://docs.example.com`） |
| `--user, -u <帳號>` | 正式匯入必填 | 具備 `tag_editor` 或 `administrators` 權限的帳號 |
| `--dir, -d <路徑>` | 必填 | 要匯入的本機目錄路徑 |
| `--password, -p <密碼>` | 選填 | 登入密碼（未填時由終端機安全隱藏輸入） |
| `--totp <驗證碼>` | 選填 | 2FA 一次性驗證碼 |
| `--parent-tag <名稱或ID>` | 選填 | 將根目錄標籤掛載在系統既有父標籤之下 |
| `--lang <語系>` | 選填 | 新建文件語系（未指定時自動讀取伺服器 `/api/app` 的 `default_language`，取不到時退回 `eng`；亦可手動指定如 `chi_tra`、`chi_sim`、`jpn`、`vie`） |
| `--ui-lang <語系>` | 選填 | 已停用（終端機與 Log 輸出固定為英文） |
| `--ext <清單或all>` | 選填 | 覆寫允許的副檔名清單（逗號分隔，或 `all` 不限） |
| `--sanitize-tags` | 選填 | 將資料夾名稱中的空白、冒號等特殊字元自動轉為 `_` |
| `--log <路徑>` | 選填 | 指定 UTF-8 Log 檔輸出路徑（預設 `import-yyyyMMdd-HHmmss.log`） |
| `--delay-ms <毫秒>` | 選填 | 每匯入一個檔案後的選用間隔毫秒數（預設 `0`，特大批次需要節流時可設定） |
| `--dry-run` | 選填 | 僅預檢與預覽並輸出 Log，不對伺服器進行任何寫入 |
| `--include-hidden` | 選填 | 一併匯入隱藏檔與系統暫存檔（預設自動忽略 `.` 開頭、`Thumbs.db`、`desktop.ini`、`~$*`） |
| `-h, --help` | 選填 | 顯示使用說明 |

## 大批次匯入記憶體與 OCR 建議

- **伺服器 JVM 記憶體（`JAVA_OPTIONS`）**：一次匯入數百份 PDF／Office 檔案（特別是開啟 Ollama／OpenAI Vision OCR 時），建議在 Docker Compose 或啟動環境提供足夠 Heap 上限（請依主機／容器可用記憶體調整，例如 `-Xmx2g`～`-Xmx4g`）：
  ```yaml
  environment:
    JAVA_OPTIONS: "-Dfile.encoding=UTF-8 -Xmx4g"
  ```
- **背景處理並發上限**：VBear-Docs 背景檔案縮圖／文字萃取／OCR 預設限制最多同時處理 `2` 檔，可透過伺服器環境變數 `DOCS_FILE_PROCESSING_CONCURRENCY`（`1`～`8`）微調；進行大型初次匯入時，亦可先於「設定 → OCR」暫時停用 OCR，待批次匯入完成後再開啟。
- **選用節流參數**：若目標主機資源較吃緊，可加上 `--delay-ms 200` 適度放緩連續送檔節奏。
