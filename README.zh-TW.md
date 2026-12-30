[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

Demo https://vbear.kafeiou.pw/    
account : admin    
password : Demo@2026  

# VBear-Docs (4.0.0-SNAPSHOT)

**VBear-Docs** *(a.k.a. **V熊文管系統**)* 是一款專為個人與企業打造的開源、輕量級現代化文件管理系統 (Document Management System, DMS)。

[![License: GPL v2](https://img.shields.io/badge/License-GPL%20v2-blue.svg)](https://www.gnu.org/licenses/old-licenses/gpl-2.0.en.html)

> **分支說明 (Fork Notice)**：本專案分支出自 [https://github.com/sismics/docs](https://github.com/sismics/docs) (版本 `1.12`)，自 **`2.01`** 起進行全面現代化架構重構與獨立維護。

<details>
<summary><strong>16 國語系簡稱對照表 (Multilingual Short Names)</strong></summary>

| 語系 | 簡稱 | 語系 | 簡稱 |
|---|---|---|---|
| English (`en`) | **VBear-Docs** *(a.k.a. VBear)* | Italiano (`it`) | **VBear-Docs** *(a.k.a. VOrso Docs)* |
| 繁體中文 (`zh_TW`) | **VBear-Docs** *(a.k.a. V熊文管系統)* | Português (`pt`) | **VBear-Docs** *(a.k.a. VUrso Docs)* |
| 简体中文 (`zh_CN`) | **VBear-Docs** *(a.k.a. V熊文管系统)* | Português BR (`pt_BR`) | **VBear-Docs** *(a.k.a. VUrso Docs)* |
| 日本語 (`ja`) | **VBear-Docs** *(a.k.a. Vクマ文書)* | Polski (`pl`) | **VBear-Docs** *(a.k.a. VMiś Docs)* |
| Tiếng Việt (`vi`) | **VBear-Docs** *(a.k.a. VBear Hồ sơ)* | Русский (`ru`) | **VBear-Docs** *(a.k.a. VBear Докс)* |
| Deutsch (`de`) | **VBear-Docs** *(a.k.a. VBär Doku)* | Ελληνικά (`el`) | **VBear-Docs** *(a.k.a. VBear Έγγραφα)* |
| Français (`fr`) | **VBear-Docs** *(a.k.a. VBear Doc)* | Shqip (`sq_AL`) | **VBear-Docs** *(a.k.a. VBear Dok)* |
| Español (`es`) | **VBear-Docs** *(a.k.a. VOso Docs)* | Српски (`sr`) | **VBear-Docs** *(a.k.a. VBear Докс)* |

</details>

![VBear 登入畫面](docs-web/src/main/resources/image/login.png)

## 核心功能特色

- **現代化架構與跨平台免安裝部署**：基於 Java 25 (LTS)、Eclipse Jetty 12 與 Vue 3 + PrimeVue 4 + Vite 7 + TypeScript 現代化前端（支援深淺雙主題與完全離線運作）打造，支援標準 WAR、Docker 容器化與免安裝可攜綠色版（Portable Edition）即開即用。
- **多格式文件與 Office 線上互動預覽**：支援圖片、影片、PDF、新舊版 Office 文件（`.doc`／`.docx`／`.xls`／`.xlsx`／`.ppt`／`.pptx`／`.odt`／`.ods`／`.odp`）、Markdown、HTML 與純文字檔案，整合純 Java 本機轉檔（啟用 OnlyOffice 時亦支援高還原 PDF 預覽）、動態防洩漏浮水印覆蓋層與內建中日韓 (Pan-CJK) 字型渲染。
- **選配 OnlyOffice 線上編輯**：可串接 OnlyOffice Document Server（同機 Docker Compose profile 或外部主機，支援自簽 HTTPS），於瀏覽器線上編輯 Word／Excel／PowerPoint／PDF，並支援可編輯類型開關、多人共編與顯式儲存進版（詳見 [ONLYOFFICE_GUIDE.zh-TW.md](ONLYOFFICE_GUIDE.zh-TW.md)）。
- **線上檔案版本差異比對 (File Version Diff)**：內建零外部依賴的同檔案版本比對能力，支援 Word、Excel（多工作表）、純文字與 PDF，可由管理員控管開關與檔案類別、限具文件編輯（`WRITE`）權限者使用，並連動全域禁止下載防複製與預覽浮水印保護。
- **全文檢索與可擴充 AI 光學文字辨識 (OCR)**：內建 Apache Lucene 全文搜尋（支援即時建議與關鍵字醒目標示）與可擴充 OCR 架構，支援本機 Tesseract、Ollama 視覺模型與 OpenAI 相容 Vision API，並具備 PDF 逐頁文字品質偵測與自動降級保底機制。
- **階層式標籤、個人私密空間與報表匯出**：支援多層次樹狀標籤導航、父子標籤權限自動繼承、獨立權限邊界控管、每位帳號專屬之個人私密標籤空間，以及階層式標籤報表與歸檔匯出（PDF、HTML、Excel 與 JSON ZIP）。
- **細粒度文件、標籤與分享下載安全管控**：提供使用者與群組權限、全域／標籤層級硬鎖（含子標籤繼承）／單一文件三層下載管控、公開分享連結匯出限制與訪客補件／僅收件箱模式，以及 256-bit AES 儲存串流加密。
- **企業級身分驗證與離職治理**：支援本地認證、多組 LDAP 企業目錄備援整合（含 LDAPS / STARTTLS 與連線測試）、雙因素驗證 (2FA / TOTP)、帳號停用即時連線撤銷，以及員工離職資產與權限一鍵交接。
- **完整系統備份、還原與跨機災難復原**：內建 Restic 加密去重完整備份（資料庫＋實體檔案）與網頁一鍵快照還原，支援全新伺服器初始化精靈自動偵測 `backup/` 一鍵移轉還原與維護模式 Restic 執行檔升級，並保留輕量 ZIP 串流備份及 H2 ↔ PostgreSQL 跨資料庫遷移。
- **文件生命週期、垃圾桶與協作工作流**：支援檔案多版本控制與自訂版本標記、垃圾桶還原與永久清理、Dublin Core 與自訂中繼資料、審核簽核流程 (Review Workflow)、留言討論、操作稽核日誌、個人儲存配額管理（含無上限配額）與安全外部連結分享。
- **自動化匯入、桌面待簽核小工具與系統整合**：支援 EML 郵件匯入、IMAP 收件匣自動掃描、SMTP 郵件通知、RESTful Web API、Webhooks 事件推播，並隨附零外部相依之 JDK 21+ 桌面系統匣待簽核提醒小工具（`tools/workflow-tray-client/`）。
- **官方內建外掛平台**：一律僅提供經官方審查合併的內建外掛（不開放第三方 ZIP 上傳；新外掛須透過 Pull Request 提交至[官方 GitHub 專案](https://github.com/kafeiou/VBear-Docs)由官方整合發佈），支援於系統設定一鍵啟用／停用／手動升版、首次啟用延遲註冊、免重啟生命週期、沙箱化容器介面、保護標籤管控、16 國語系外掛標準規範及 Java `PluginHandler` SPI（內建 **線上考試系統** 官方外掛，詳見[外掛開發指南](docs-plugins/PLUGIN_GUIDE.zh-TW.md)與 [AI 外掛開發鐵律](docs-plugins/AGENTS.md)）。
- **執行期軟體組成清單 (SBOM) 與系統監控**：提供限管理員存取的軟體組成清單（支援 CycloneDX 1.5 JSON 與 CSV 匯出）、單一 HikariCP 資料庫連線池即時監控、跨頁即時索引與預覽重建進度（含補跑 OCR），以及伺服器日誌監控。
- **多國語系介面與內建使用手冊**：支援 16 種國際語言完整在地化（英文、法文、德文、西班牙文、義大利文、葡萄牙文、巴西葡萄牙文、波蘭文、俄文、希臘文、阿爾巴尼亞文、塞爾維亞文、日文、越南文、繁體中文與簡體中文），並提供 16 國語言 PDF 使用手冊（置於 [`docs-manuals/dist/`](docs-manuals/dist/)）。

## 從原始碼編譯與建置 (Building from Source)

### 環境需求

- **JDK 25**
- **Apache Maven 3.8+**
- **Tesseract 4+**、**ffmpeg** 與 **mediainfo**

### 專案模組架構

- `docs-core`：資料持久層、JPA 實體、DAO、全文檢索索引與文件處理服務
- `docs-web-common`：共用 JAX-RS 篩選器、安全提供者與 REST 工具類別
- `docs-web`：REST API 端點與 Vue 3（PrimeVue 4、Vite 7、Pinia 3、TypeScript）前端網頁應用程式
- `docs-plugins`：外掛開發指南、示範外掛（`online-exam`）與可上傳安裝的 `.zip` 套件包
- `docs-manuals`：多國語系使用手冊原始檔（`src/`）與 PDF 使用手冊（[`dist/`](docs-manuals/dist/)）
- `tools`：零外部相依隨附 Java 工具（`file-importer` 批次匯入、`moodle-exporter` 考題匯出、`workflow-api-client` 流程 API 用戶端與 JDK 21+ 桌面系統匣 `workflow-tray-client`）

### 建置所有模組並產生可部署的 WAR 檔

在專案根目錄下執行：

```bash
mvn clean package -DskipTests
```
*(或執行 `mvn clean install -DskipTests`)*

本建置會利用 `frontend-maven-plugin` 自動下載輕量 Node.js 執行階段至 `target/`，打包並壓縮前端資源至 `dist/`，並封裝出乾淨、可直接部署的 WAR 檔（`docs-web-4.0.0-SNAPSHOT.war`，不含原始 `src/` 目錄）—— **主機上只需安裝 JDK 25 與 Maven 即可獨立完成**：

```text
docs-web/target/docs-web-4.0.0-SNAPSHOT.war
```

### 打包免安裝可攜綠色版（無需 Docker）

在專案根目錄執行一鍵打包腳本：

```bash
# Windows 環境（或直接雙擊 package-portable.bat）
.\package-portable.bat

# Linux / macOS 環境
chmod +x package-portable.sh && ./package-portable.sh
```

此腳本會自動讀取 `tools/jetty/` 專案基底 Jetty 12 ZIP（缺少時自動從 Maven 中央倉庫下載），自動編譯 WAR 並組裝所有模組與腳本，最終產出：

```text
target/VBear-Docs-4.0.0-SNAPSHOT-portable.zip
```

解壓後只要電腦有安裝 Java 25，雙擊 `start.bat`（或執行 `./start.sh`）即可直接秒速啟動！

### 啟動本機開發伺服器 (Jetty 12.1 EE10)

於 `docs-web` 目錄下執行：

```bash
mvn jetty:run
```

---

## 使用 Docker 運行

> **重要前提**：由於 `Dockerfile` 會將 `docs-web/target/docs-web-*.war` 封裝至容器中 (`/app/webapps/docs.war`)，因此在建置 Docker 映像檔 (`docker build` 或 `docker compose up --build`) 之前，**必須先在主機執行 Maven 編譯** (`mvn clean package -DskipTests`)。

```bash
# 第一步：先以 Maven 編譯打包 WAR 檔
mvn clean package -DskipTests

# 第二步：建置 Docker 映像檔（或直接使用 docker compose）
docker build -t vbear-docs:4.0.0-SNAPSHOT .
```

專案內建 `Dockerfile`，基於 Ubuntu 26.04 LTS，包含 OpenJDK 25、Jetty 12.1 (`ee10`)、Tesseract OCR、`ffmpeg` 與 `mediainfo`，預設接聽 `8080` 連接埠。

若未指定 PostgreSQL 連線資訊，系統預設使用嵌入式 H2 2.3 資料庫（建議僅供本機測試評估使用；正式生產環境強烈建議搭配外部 PostgreSQL）。

- **預設管理員帳號密碼**：帳號 `admin`，密碼 `superSecure`（正式環境請於首次登入後立即變更）。
- **資料儲存磁碟卷**：請將持久化磁碟掛載至容器內的 `/data`。
- **基礎 URL**：預設為 `http://localhost:8080`，可直接於後台「系統設定 > 一般設定」維護，亦可透過 `DOCS_BASE_URL` 環境變數自訂。

### 常見環境變數一覽

- **通用設定**
  - `JAVA_OPTIONS`：傳遞給 Jetty JVM 的啟動參數（預設 `"-Dfile.encoding=UTF-8 -Xmx4g"`；請依宿主機／容器可用記憶體調整，例如批次 PDF／OCR 匯入建議 `-Xmx2g`～`-Xmx4g`）。
  - `DOCS_FILE_PROCESSING_CONCURRENCY`：背景檔案縮圖／文字萃取／OCR 同時處理執行緒上限（範圍 `1` 至 `8`，預設 `2`）。
  - `DOCS_BASE_URL`：系統產生外部公開分享連結時所依據的 Base URL。
  - `DOCS_GLOBAL_QUOTA`：套用於所有使用者的預設儲存配額（位元組 byte）。
  - `DOCS_BCRYPT_WORK`：密碼雜湊 bcrypt 計算權重（`4` 至 `31`，預設 `10`）。
- **管理員初始化**
  - `DOCS_ADMIN_EMAIL_INIT`：`admin` 帳號的初始電子信箱。
  - `DOCS_ADMIN_PASSWORD_INIT`：`admin` 帳號的初始 bcrypt 雜湊密碼（在 Docker Compose 中若有 `$` 請以 `$$` 轉義）。
- **資料庫連線**
  - `DATABASE_URL`：Hibernate JDBC 連線字串（例如 `jdbc:postgresql://db:5432/vbear`）。
  - `DATABASE_USER`：資料庫連線使用者帳號。
  - `DATABASE_PASSWORD`：資料庫連線密碼。
  - `DATABASE_POOL_SIZE`：單一 HikariCP 資料庫連線池上限（範圍 `5` 至 `100`，預設 `30`）。
  - `DATABASE_LEAK_DETECTION_MS`：選填 HikariCP 連線佔用過久警告門檻毫秒數（預設 `180000`；設 `0` 停用）。
- **語言支援**
  - `DOCS_DEFAULT_LANGUAGE`：預設 OCR 與文件語言（`eng`, `fra`, `ita`, `deu`, `spa`, `por`, `pol`, `rus`, `ukr`, `ara`, `hin`, `chi_sim`, `chi_tra`, `jpn`, `tha`, `kor`, `nld`, `tur`, `heb`, `hun`, `fin`, `swe`, `lav`, `dan`）。
- **電子郵件 (SMTP)**
  - `DOCS_SMTP_HOSTNAME`：SMTP 伺服器主機名稱。
  - `DOCS_SMTP_PORT`：SMTP 伺服器連接埠。
  - `DOCS_SMTP_USERNAME`：SMTP 帳號。
  - `DOCS_SMTP_PASSWORD`：SMTP 密碼。

## Docker Compose 配置範例

以下範例為求展示清晰而包含明文密碼，正式環境強烈建議搭配 `.env` 檔案或機密管理工具妥善管理敏感金鑰。

### 預設使用 PostgreSQL

```yaml
version: '3'
services:
# VBear-Docs 應用程式
  vbear-docs:
    image: kafeiou/vbear-docs:latest
    restart: unless-stopped
    ports:
      # 將內部連接埠對應至宿主機
      - "8080:8080"
    environment:
      # JVM 參數（請依主機／容器可用記憶體調整，例如 -Xmx2g～-Xmx4g）
      JAVA_OPTIONS: "-Dfile.encoding=UTF-8 -Xmx4g"
      # 外部基礎 URL
      DOCS_BASE_URL: "https://docs.example.com"
      # 管理員初始電子信箱
      DOCS_ADMIN_EMAIL_INIT: "admin@example.com"
      # 管理員初始密碼（本例密碼為: "superSecure"）
      DOCS_ADMIN_PASSWORD_INIT: "$$2a$$05$$PcMNUbJvsk7QHFSfEIDaIOjk1VI9/E7IPjTKx.jkjPxkx2EOKSoPS"
      # 資料庫連線配置。"vbear-db" 為同網路的主機名稱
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

# VBear-Docs 專屬 PostgreSQL 資料庫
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
  # 內部專用網路（無網際網路連線，確保資料庫安全性）
  docker-internal:
    driver: bridge
    internal: true
  internet:
    driver: bridge
```

### 使用嵌入式 H2 資料庫（僅供測試評估）

```yaml
version: '3'
services:
# VBear-Docs 應用程式
  vbear-docs:
    image: kafeiou/vbear-docs:latest
    restart: unless-stopped
    ports:
      - "8080:8080"
    environment:
      JAVA_OPTIONS: "-Dfile.encoding=UTF-8 -Xmx4g"
      DOCS_BASE_URL: "https://docs.example.com"
      DOCS_ADMIN_EMAIL_INIT: "admin@example.com"
      DOCS_ADMIN_PASSWORD_INIT: "$$2a$$05$$PcMNUbJvsk7QHFSfEIDaIOjk1VI9/E7IPjTKx.jkjPxkx2EOKSoPS"
    volumes:
      - ./docs/data:/data
```

## 授權條款 (License)

本專案依據 **GNU General Public License v2.0 (GPL-2.0)** 條款發布，完整授權內容請參閱 `COPYING` 檔案。
