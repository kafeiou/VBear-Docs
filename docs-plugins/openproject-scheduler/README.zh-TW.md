# OpenProject 例行任務排程外掛（`openproject-scheduler`）

**VBear-Docs** 官方內建外掛，透過 **OpenProject OAuth2 (PKCE)** 與 **Admin API Token** 整合，自動建立 OpenProject 原生 4 欄未完成看板，並依萬年曆週期（每週 / 每月 / 每季 / 每年）每日於背景自動刷入當期例行任務（Work Packages）。

> [For the English version, see README.md](README.md)

---

## 實測相容版本

| 項目 | 實測驗證版本 | 說明 |
| :--- | :--- | :--- |
| **OpenProject** | **16.6.3** | 已完整實測 OpenProject API v3（`/oauth/authorize`、`/oauth/token`、`/api/v3/users`、`/api/v3/projects`、`/api/v3/queries`、`/api/v3/grids`、`/api/v3/work_packages`）。 |
| **原生 4 欄看板** | OpenProject Boards 模組 | 目標專案須啟用 **看板（Boards）** 模組（OpenProject 企業版／看板功能）。 |
| **傳輸協定** | **HTTPS** | 正式環境執行 OAuth2 登入時，Redirect URI 必須為 HTTPS。 |

---

## OAuth2 應用程式設定注意事項（必讀）

請登入 OpenProject 後台，前往 **系統管理 → 身份驗證 → OAuth 應用程式 → ＋ 應用程式**：

1. **名稱**：例如 `VBear-Docs`
2. **轉址 URI（Redirect URI）**：請完整複製本外掛「管理員設定與授權」頁面顯示的網址：
   ```text
   https://<your-docs-host>/api/plugin/openproject-scheduler/action/oauth_callback
   ```
3. **範圍（Scopes）**：勾選 **`完整 API v3 存取（api_v3）`**。
4. **機密模式（Confidential）— 請選擇做法 A 或做法 B**：

| 模式 | OpenProject 後台設定 | VBear-Docs 外掛設定 | 注意事項 |
| :--- | :--- | :--- | :--- |
| **做法 A（推薦）：Public Client + PKCE (S256)** | **取消勾選**「機密的 (Confidential)」 | 僅填入 **`OAuth2 Client ID`**，`OAuth2 Client Secret` **留空** | 本外掛全程採 OAuth2 Authorization Code + **PKCE (S256)** 安全換發 Token，無須維護 Secret 即可安全完成登入。 |
| **做法 B：Confidential Client + PKCE (S256)** | **勾選**「機密的 (Confidential)」 | 同時填入 **`OAuth2 Client ID`** 與 **`OAuth2 Client Secret`**（以 AES-256-GCM 加密儲存） | OpenProject 僅於建立應用程式當下顯示**一次** `Client Secret`，請務必立即複製保存；若未記下，須刪除重建應用程式或改採做法 A。 |

### OAuth2 常見錯誤排解

- **出現「授權錯誤。由於用戶端未知、沒有包含用戶端身份驗證或不支援的身份驗證方法, 用戶端身份驗證失敗。」（`invalid_client`）**：
  1. 請確認外掛內填入的 **`OAuth2 Client ID`** 是 OpenProject 系統產生的隨機字串，而非應用程式名稱或瀏覽器誤填的帳號（例如 `admin`）。
  2. 若 OpenProject 勾選了 **「機密的 (Confidential)」（做法 B）**，外掛端就必須填寫正確的 **`OAuth2 Client Secret`**；若未保存 Secret，請改為取消勾選「機密的」採用 **做法 A**。
  3. 確認 **轉址 URI** 與外掛顯示完全一致（含 `https://`，不可多出斜線或空白）。

---

## 核心運作規則

- **單一授權群組（`OpenProjectUsers`）**：啟用外掛時自動建立 `OpenProjectUsers` 群組；僅該群組成員（與系統管理員）會看到外掛入口並具備使用權限。
- **OAuth2 登入閘道（`oauth_ever_logged_in`）**：每日背景排程**絕不處理從未完成 OAuth2 登入的員工**，僅針對屬於 `OpenProjectUsers` 且至少完成過一次 OAuth2 登入的啟用帳號執行。
- **零接觸年度掛名看板與「先建看板再刷任務」機制**：
  - 員工完成 OAuth2 登入後若未手動勾選目標專案，系統排程將自動選取該員工**最近建立的私人專案**（`public = false`，依 `createdAt` 新到舊排序）。
  - 每次刷入任務前，系統必定先透過 `POST /api/v3/queries` 與 `POST /api/v3/grids` 確保該年度的 **4 欄僅顯示未完成（`status = o`）原生看板** 存在（自動冠上年份，例如 `2026 年度例行清單看板`，亦支援 `{year}` 佔位符），並直接以任務主旨前綴篩選（`subject ~ "2026-W" / "2026-M" / "2026-Q" / "Y2026"`），**任務描述保持純淨不加任何隱藏標記**，同時確保不同年度任務不互相混雜。
  - **每年 12 月提前預建隔年看板**：每年 **12/01～12/31** 執行排程或儲存設定時，系統會自動檢查並預先建立隔年看板（例如 2026 年 12 月預建 `2027 年度例行清單看板`），讓同一專案跨年續用無縫銜接；任何時候刷入任務若發現尚無該年度看板亦會即時自動補建。
  - **已關閉任務自動從看板隱藏 ＋ 自動建立年度「已關閉」工作套件檢視**：
    - 4 欄看板皆內建 `status = o`（僅顯示開啟中）條件，員工將任務改為 **已關閉（Closed）** 後，卡片即自動從看板畫面消失，無須手動從看板移除，同時保留 OpenProject 歷史紀錄。
    - 系統在建立或預建每年度看板時，會同步於該專案左側「**工作套件（Work packages）**」建立一對以當年度命名的檢視：**`{year} opened`**（狀態 = 開啟中 `o`）與 **`{year} closed`**（狀態 = 已關閉 `c`）（例如 **`2026 opened`**、**`2026 closed`**，12 月同步預建 **`2027 opened`**、**`2027 closed`**），兩者皆篩選 **開始日期介於 `{year}-01-01` ～ `{year}-12-31`**。
    - **運作假設（每位員工與主管共用單一私人專案）**：本外掛設計假設每位員工（與其直屬主管）長期共用一個專屬的 **私人專案（`project.public = false`）** 跨年續用。該年度已關閉檢視採專案內公開檢視（`public = true`），**非該私人專案成員完全無法看到**，同時可讓員工本人與直屬主管直接查閱該年度所有已結案任務，且由 Admin API Token 穩定維護，不受員工 OAuth2 憑證過期或撤銷影響。
- **萬年曆週期、全狀態去重與「已刪任務不復活」保護機制**：
  - 任務主旨全面自帶年份防撞名：每週（`2026-W01`~`2026-W52/W53`，週一~週六）、每月（`2026-M01`~`2026-M12`，至月底）、每季（`2026-Q01`~`2026-Q04`，至季底）、每年（`Y2026`，至 12/31），不依工作日順延。
  - 建立任務前以 **全部狀態（`status = *`，含已關閉）** 比對 `任務名稱（不分大小寫）+ 起始年份`，已結案（Closed）的任務絕不會重複建立。
  - **每日背景排程 vs 手動立即刷入分流保護**：系統自動維護近 2 年的本地派發紀錄（`dispatched_keys`）。若員工因本週不需要而**直接刪除**某筆任務，隔天 01:00 的**每日背景自動排程不會再將該筆任務復活**（記為 `SKIP_DISPATCHED`）；若為不小心誤刪，員工只需手動點擊 **「立即刷入當期」**（僅比對 OpenProject 現存含已關閉任務），即可立刻補建全新的回來。
- **專案封存與乾淨翻新（支援一般使用者與管理員代操作）**：
  - 授權使用者（針對自己的私人專案）與管理員（可選擇任一已綁定使用者，列出其私人專案代為操作）可將專案更名為 `archive_{當年度}_{原專案名稱}`（可自訂），**維持 `active = true` 方便日後隨時點進 OpenProject 查閱歷史與留言**，並自動移出排程清單。
  - 若勾選「**保留原專案繼續使用**」，系統會透過 OpenProject 原生 `POST /api/v3/projects/{id}/copy` 以原名稱與原代號複製出全新乾淨專案（保留成員權限，可選擇是否保留工作項目結構，**所有留言、附件、舊看板、舊查詢、Wiki 與論壇全清空**），並自動建立新年度看板與 `opened / closed` 檢視、無縫切換外掛排程目標。
- **停用乾淨清空機制（`purge_on_disable: true`）**：停用外掛時僅清空本系統 `T_PLUGIN_DATA` 設定／紀錄並刪除 `OpenProjectUsers` 群組，**完全不影響 OpenProject 上已建立的專案、看板與工作項目**。
