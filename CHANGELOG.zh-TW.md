[ English ](CHANGELOG.md) | [ 繁體中文 ](CHANGELOG.zh-TW.md)

# VBear 版本更新紀錄 (Changelog)

本專案記錄自版本 `v2.01`（Teedy 現代化重構架構）以來的各版本更新歷程、安全性強化、架構改進與錯誤修復。

---

## [v4.0.0] - 2027-01-01

### 新增與優化 (Added & Improved)
- **首次初始化自動依語系設定國際網站名稱、導覽列 `[V]` 徽章保留、登入頁精巧副標與 Email 寄件人 UTF-8 編碼（`BuiltInWorkflowTemplateLoader.java`、`AppResource.java`、`EmailUtil.java`、`api/app.ts`、`InitialSetupDialog.vue`、`AppLayout.vue`、`LoginView.vue`、`TestInitialSetupResource.java`）**：
  - **全新安裝自動套用在地化站名與寄件人名稱**：`POST /api/app/initial_setup` 依安裝者所選語系自動寫入 `ConfigType.THEME` 網站名稱（`zh_TW` → `V熊厲害文管系統`、`zh_CN` → `V熊厉害文档系统`、`ja` → `VBear 文書管理`、其餘 13 語系 → `VBear Docs`，日後可隨時於「設置 → 系統組態 → 佈景主題」修改），並同步更新預設 `SMTP_FROM_NAME`；同步強化 `EmailUtil.configureEmail()` 明確指定 `UTF-8` 編碼防止非 ASCII 寄件人名稱亂碼，且 `InitialSetupDialog.vue` 完成初始化後立即呼叫 `themeStore.loadBranding()` 免手動重整即更新導覽列與分頁標題。
  - **保留 `[V]` 品牌徽章、1366px 單排導覽列微調與登入頁副標**：於 `AppLayout.vue` 擴充內建 `V` 系列名稱皆保留黑底白字 **`[V]`** 徽章（如 **`[V] 熊厲害文管系統`**、**`[V] 熊厉害文档系统`**、**`[V] Bear 文書管理`**、**`[V] Bear Docs`**）並加入 `<= 1420px` 緊湊間距微調，確保 1366px 筆電含「線上考試」外掛仍穩定維持 54px 單排不折行；同步於 `LoginView.vue` 主視覺圖片正下方呈現柔和精巧的網站名稱副標（若站名僅為 `VBear` 則自動隱藏不重複）。
- **線上考試外掛 `v1.3.10` — 成績紀錄多維篩選、預設空白日期、即時 KPI 統計列與條件同步彙總 PDF（`ExamPluginHandler.java`、`ExamPdfExporter.java`、`docs-plugins/online-exam/`、`docs-plugins/dist/plugin-online-exam.zip`、`TestOnlineExamPlugin.java`、`TestPluginResource.java`、16 國語系）**：
  - **預設空白日期區間與多維度成績篩選**：將「成績紀錄」之起始／結束日期預設改為空白，開啟即可完整呈現所有歷史紀錄（含 Moodle 匯入成績）；新增**作答狀態**（`作答完畢`［預設］／`尚未作答`［附直接「開始考試」按鈕］／`全部（含尚未作答）`）、**考卷狀態**（全部／啟用中／已停用／已作廢）、**出題來源**（與「篩選考卷」選單即時連動）、**分數門檻**（不限／≥ 60／≥ 80／滿分 100%／< 60）、一鍵**重設篩選**與即時 **KPI 統計列**（符合筆數、已作答／尚未作答、平均分數、滿分筆數）；同時將「分數」與「操作（檢視作答結果／重新測驗／開始考試＋下載 PDF）」緊鄰考卷名稱呈現以符合寬螢幕動線，支援從成績頁檢視或應考後返回原分頁與深淺色主題同步（同步補齊 16 國語系並重新封裝 `plugin-online-exam.zip` `v1.3.10`）。
  - **空白日期與全條件同步之成績彙總表 PDF ＋ 邊界防呆**：升級 `export_summary_pdf` 與 `ExamPdfExporter` 支援起始／結束日期皆空白或單邊填寫（空白時於 PDF 表頭顯示 16 國語系「全部日期」並輸出 `exam_summary_all.pdf`），完整承接 `examStatus`、`owner`、`scorePreset`、選填 `minScore`/`maxScore` 與 `q` 關鍵字篩選且於表頭呈現生效篩選條件，加入 `from > to`、無效格式／門檻等嚴格 `400 ValidationError` 防呆；`attempts` 補回傳 `exam_status` 欄位，並同步修正既有 `TestPluginResource` 以對齊群組可見性隔離規範。
- **指定工作流程範圍之免切換職務代理（`ALL` vs `WORKFLOW`）、六道資安防外洩防線與大量流程多選優化（`dbupdate-074-0.sql`、`UserDelegation*.java`、`WorkflowDelegationService.java`、`RouteDao.java`、`BackupService.java`、`TokenBasedSecurityFilter.java`、`DelegationResource.java`、`RouteModelResource.java`、`RouteResource.java`、`DocumentResource.java`、`FileResource.java`、`delegation.ts`、`workflow.ts`、`document.ts`、`SettingsDelegationView.vue`、`SettingsUserEditView.vue`、`WorkflowManageView.vue`、`WorkflowCenterView.vue`、`DocumentView.vue`、`DocumentViewContent.vue`、`DocumentViewWorkflow.vue`、`DocumentReviewerCard.vue`、`WorkflowDetailDialog.vue`、`App.vue`、`UserDelegationDaoTest.java`、`TestDelegationResource.java`、`TestWorkflowScopedDelegation.java`、16 國語系）**：
  - **雙模式代理範圍與 PostgreSQL 安全遷移（DB v74，`T_USER_DELEGATION.UDL_SCOPE_C`、`T_USER_DELEGATION_ROUTE_MODEL`）**：在既有 `(被代理人 → 代理人)` 唯一規則上擴充 `ALL`（預設向下相容，可切換代理身分）與 `WORKFLOW`（綁定 1～N 支有效流程範本，透過不依賴發起 ACL 的 `GET /api/delegation/route_models` 挑選，嚴格排除於 `GET /api/delegation/available` 並於 `POST /api/delegation/switch` 拒絕回 `403 DelegationScopeNotSwitchable`，由 `ALL` 改為 `WORKFLOW` 時立即撤銷既有代理 Token）；純 ANSI SQL 遷移通過 H2 與 PostgreSQL 嚴格 `autoCommit=false` 驗證並納入 `BackupService.PREFERRED_TABLE_ORDER`。
  - **免切換直接代簽與既有生態全面連動（`WorkflowDelegationService`）**：授權流程之被代理人待簽關卡（含遞迴部門／群組關卡並採本人優先去重，平行會簽獨立列示 `step_id`）直接呈現在代理人自己的「**工作流程中心 → 待我審查**」，附 `[代理 被代理人]` 徽章、`全部待簽 / 本人待簽 / 代理待簽` 篩選晶片、審核卡醒目代簽橫幅與後端交叉驗證之多主管消歧（`delegatedForUserId`）；簽核與轉派落款記錄 `validator=B, delegated_for=A` 與 `[Delegate: B -> A]` 稽核軌跡且不觸發 `skip_if_same_as_previous`；請假單 `ACTIVATE_DELEGATION` 一次啟用所有預先設定之 `ALL` 與 `WORKFLOW` 代理並保留原設定；`GET /api/route/pending_count` 依授權範本精準統計（`vbear-tray.jar` 免重裝直接相容）；軟刪除流程範本不中斷進行中舊單代簽，刪除前預警受影響代理筆數（`GET /api/routemodel/{id}/delegation_count`），列表以淡灰刪除線標示並於編輯時自動排除。
  - **六道資安防外洩防線與 `route_form_data` 隱藏欄位外洩修補**：全程零寫入 `T_ACL`，每次請求即時 4 條件動態驗權，簽完／轉派／過期／停用立即回 `403`/`404` 收回，並封鎖 Act-As 二層套娃、`ADMIN` 與 `guest`；`GET /api/route?documentId=...` 嚴格隔離同文件無關歷史流程；`GET /api/document/{id}` 採最小化審查投影（`workflow_delegated_only=true`、`writable=false`、清空 `tags`/`acls`/`inherited_acls`/`relations`/`contributors`，前端隱藏權限／活動／留言／通知／OnlyOffice）；表單欄位權限僅授單一當關 `STEP:k` Token；檔案僅放行最新版預覽並依**代理人本人身分**套用 `DownloadPolicyService`（絕不繼承被代理人之建立者／`tag_editor` `block_download` 豁免）；`allow_upload` 關卡禁止 `previousFileId` 覆蓋舊版且不解除 `workflow_only`；同步修補 `DocumentResource.get()` 原先誤傳 `isManagerOrAdmin=true` 予 `WorkflowFormUtil.filterVisibleData()` 導致隱藏欄位資料外洩於 `route_step.route_form_data` 之缺陷。
  - **大量流程多選器虛擬捲動與確認對話框排版優化**：於 `SettingsDelegationView.vue` 與 `SettingsUserEditView.vue` 的流程 `MultiSelect` 補上 `max-selected-labels="3"` 摘要收合、`filter-fields="['name','category']"`（同時支援分類與流程名稱搜尋）、`scroll-height="260px"`、`show-clear`、超過 50 支流程自動啟用 PrimeVue 虛擬捲動，以及表格超過 4 支流程自動收合 `+N`（含完整清單 tooltip）；並於 `App.vue` 統一限定全域 `<ConfirmDialog />` 最大寬度 `34rem` 搭配 `white-space: pre-line` 換行。
- **JDK 21+ 桌面系統匣待簽核小工具（`vbear-tray.jar`）、內網 CIDR 白名單與代理待簽核去重計數（`ConfigType.java`、`IntranetCidrUtil.java`、`ConfigUtil.java`、`RouteDao.java`、`RouteResource.java`、`AppResource.java`、`settings.ts`、`app.ts`、`SettingsConfigView.vue`、`tools/workflow-tray-client/`、`docs-web/pom.xml`、`scripts/package-portable.ps1`、`Dockerfile`、`IntranetCidrUtilTest.java`、`TestPendingCountIntranet.java`、16 國語系）**：
  - **內網 CIDR 白名單與代理待簽核去重計數（`GET /api/route/pending_count`）**：於「**設置 → 系統組態**」新增管理員專屬設定卡片（`GET`/`POST /api/app/config_pending_count_intranet`，預設關閉）與 16 國語系，支援 IPv4／IPv6 單一 IP 與 CIDR 嚴格驗證（`IntranetCidrUtil` 禁止 `0.0.0.0/0` 與 `::/0` 全網開放，僅比對真實 TCP `request.getRemoteAddr()`、絕不信任 `X-Forwarded-For`）；免登入白名單查詢自動省略 `email`（資料最小化），查無工號或已停用回傳 `404`。同步擴充 `GET /api/route/pending_count`（完全向下相容）納入目前有效非管理員／非訪客之「別人代理給我（incoming）」待簽核統計（`delegated_pending_count`、`total_pending_count`、`delegations[]`），並依 `route_id` 排除與本人同群組重疊之流程。
  - **零外部相依 JDK 21+ V 熊系統匣小工具（`tools/workflow-tray-client/VBearTrayClient.java`）**：以 `--release 21` 編譯並隨 Maven、Portable 與 Docker 封裝為 `vbear-tray.jar`（附 `config.properties`、`menu.txt`、`start.bat` 及雙語說明）；支援 `--user` → `config.properties` → Windows `%USERNAME%` 工號優先序、`--interval`（預設 `60` 秒、下限 `15` 秒）與同工號單一實例防呆鎖檔；內建高 DPI 多解析度無框滿版圖示切換（0 件為靜止待機 V 熊，> 0 件自動切換為無框柔圓角淺底、不疊紅點之 4 格 ~500ms 正面揮手招手動畫 V 熊，離線為灰階 V 熊加 `?` 靜默重試）；滑鼠懸停顯示自己與各代理人件數並內建 Windows 127 字元上限防截斷濃縮機制；氣泡通知僅於初次有單或件數增加時觸發防洗版，左鍵雙擊或點氣泡直達 `<url>/#/workflow`；右鍵採 UTF-8 Swing `JPopupMenu`（無分隔線無子選單），支援使用者編輯同目錄 `menu.txt`（容忍 UTF-8 BOM、第一個 `=` 切分、`{username}` 代換、限 `http/https` 白名單）啟動載入與執行期間自動熱重載，並內建免管理員權限之 Windows `HKCU\...\Run` 開機自動啟動開關。
- **寬螢幕操作按鈕靠左優化（`online-exam` v1.3.9 ＋ 全站表單與標題列）與 PDF OCR 分段即時全文索引強化（`docs-plugins/online-exam/`、`FormatHandler.java`、`PdfFormatHandler.java`、`FileProcessingAsyncListener.java`、`LuceneIndexingHandler.java`、`TesseractOcrProvider.java`、`DocumentEditView.vue`、`DocumentView.vue`、`DocumentViewContent.vue`、`FilePreviewModal.vue`、`TagEditView.vue`、`WorkflowManageEditView.vue`、`SettingsLdapView.vue`、`SettingsDelegationView.vue`、`SettingsShareView.vue`、`SettingsBackupView.vue`、`LuceneIndexingHandlerRecoveryTest.java`、`PdfFormatHandlerMemoryTest.java`、16 國語系）**：
  - **寬螢幕動線與 `online-exam` v1.3.9 升級**：將內建線上考試外掛的「開始考試／管理操作」欄移至**考卷名稱正後方**（同步讓考卷名稱可直接點擊開啟，並由最末欄吸收寬螢幕右側餘白），工具列改靠左對齊，依規範遞增外掛版本至 `1.3.9` 並重新封裝 `plugin-online-exam.zip`；將 `DocumentEditView.vue` 底部「儲存／取消」改為靠左對齊並為表單加入 `960px` 舒適閱讀寬度上限；同步將 `DocumentView.vue`、`TagEditView.vue`、`WorkflowManageEditView.vue` 及 `SettingsLdapView`／`SettingsDelegationView`／`SettingsShareView`／`SettingsBackupView` 等頂部主按鈕列統一緊鄰標題左側對齊。
  - **PDF 即時建檔名索引、分段增量 OCR 落盤、Lucene 執行緒安全讀取器與 Tesseract 加速逾時防護**：`FileProcessingAsyncListener` 於耗時 OCR 啟動前先將檔名入索引，並透過 `PdfFormatHandler` 進度回呼於 AI Vision OCR 每頁完成（或 Tesseract 每 5 頁／10 秒）即分段寫入 DB 與 Lucene，讓多頁 PDF 無須等整份跑完即可逐步搜尋；重構 `LuceneIndexingHandler` 改採同步引用計數（`tryIncRef`/`decRef`）管理 `DirectoryReader` 並於 `createFile()` 改用冪等 `updateDocument()` 杜絕併發失效與重複索引；優化 `TesseractOcrProvider` 改以 `1000px` 縮圖計算傾角並加上單頁 `120` 秒程序逾時強制回收；前端於 `DocumentViewContent.vue` 網格與列表雙模式皆明確顯示「文字擷取 / OCR 處理中」徽章，並在 `FilePreviewModal.vue` 檢視純文字時提供處理中提示與重新整理按鈕（同步補齊 16 國語系，不再誤顯示找不到檔案）。
- **標籤層級禁止下載硬鎖（`block_download`）、集中式 `DownloadPolicyService` 與四道反繞過防線（`dbupdate-073-0.sql`、`Tag.java`、`TagDto.java`、`TagDao.java`、`DownloadPolicyService.java`、`TagReportService.java`、`TagZipExportService.java`、`TagResource.java`、`DocumentResource.java`、`FileResource.java`、`ShareResource.java`、`OnlyOfficeResource.java`、`format.ts`、`TagEditView.vue`、`DocumentEditView.vue`、`DocumentViewContent.vue`、`ShareSettingsFields.vue`、`DocumentView.vue`、`DocumentViewPermissions.vue`、`ShareView.vue`、`TagAdminLayout.vue`、`TestTagBlockDownload.java`、`format.spec.ts`、16 國語系）**：
  - **標籤硬鎖與 `inherit_acl` 中斷繼承邊界（DB v73，`TAG_BLOCK_DOWNLOAD_B`，Deny-Wins）**：公共標籤新增「禁止下載（含以下子標籤）」開關，未中斷繼承之子孫標籤自動承襲（遇 `inherit_acl = false` 同步中斷並重新起算，個人空間標籤強制排除）；只要文件所屬任一公共標籤有效禁止下載，即壓過全域開放下載與單筆 `doc.allow_download = true`，阻擋單檔下載、ZIP、`POST /file/zip`、文件 PDF 匯出與標籤整包 ZIP 匯出（保留線上預覽、工作流程簽核單 PDF 匯出，且未受限文件 100% 沿用既有規則）。
  - **統一 `DownloadPolicyService` 與 OnlyOffice 嚴格唯讀檢視**：將後端 6 處下載判定統一收斂至 `DownloadPolicyService`，一致豁免 `ADMIN`、`tag_editor` 群組、文件建立者及檔案上傳者本人；受限標籤下非豁免角色開啟 OnlyOffice 強制鎖定為唯讀檢視（`edit=false, download=false, print=false, copy=false`，PDF 禁止線上編輯）。
  - **四道後端反繞過與 CWE-200 隱私防洩漏**：僅 `ADMIN` 與 `tag_editor` 可開關 `block_download` 及對受限標籤執行中斷繼承／移動／刪除（`403 BlockDownloadTagManageForbidden`）；非豁免 `WRITE` 協作者不得透過編輯或拖曳拔除受限標籤（`403 BlockDownloadTagDetachForbidden`，拖曳強制僅加掛）；建立／更新分享連結禁止啟用 `allow_export=true`（`403 BlockDownloadShareExportForbidden`）且既有分享連結同步即時阻擋下載；前端標籤與文件受限提示嚴格過濾僅顯示檢視者可見之標籤名稱，絕不外洩無權限祖先名稱。
- **刪除文件／附件關聯標籤與回收桶歸屬提醒＋「標籤設定／文件設定」16 國語系分頁調整（`FileResource.java`、`app.ts`、`DocumentView.vue`、`DocumentViewContent.vue`、`TestFileResource.java`、16 國語系）**：
  - 將刪除文件確認升級為結構化防呆對話框：僅依後端權限過濾後的 `doc.tags` 顯示目前操作者自己可見的關聯標籤晶片（個人空間根標籤同步呈現屋子圖示與多語系「個人空間」，絕不外洩他人個人空間或無權限機密標籤），並依未貼標籤／單一標籤／多重標籤分級強化警示，提醒若僅想自特定標籤移出請改至「**標籤設定**」移除即可。
  - 於刪除文件（`DocumentView.vue`）與刪除單一附件檔案（`DocumentViewContent.vue`）同步加入即時 `file_delete` 模式與回收桶歸屬說明：系統為永久刪除模式時顯示紅色不可還原警示；系統為回收桶模式時，本人刪自己項目不額外干擾，非建立者刪除他人文件／檔案時明確提示將移至建立者「`{creator}`」（或檔案上傳者與文件建立者）的回收桶；後端 `GET /api/file/list` 僅對已登入非訪客請求補回傳檔案上傳者 `creator`，匿名公開分享頁嚴格不回傳。
  - 將標籤文件管理內之雙分頁名稱於全部 16 國語系調整為「**標籤設定**」（`Tag Settings`）與「**文件設定**」（`Document Settings`），讓標籤關聯與文件操作職責更直覺清晰。
- **全寬桌機版面、多裝置響應式（桌機／平板／手機）零破版強化與工作流程「設計新流程」文案調整（`AppLayout.vue`、`TagAdminLayout.vue`、`TagEditView.vue`、`DocumentLayout.vue`、`DocumentView.vue`、`WorkflowCenterView.vue`、`WorkflowManageView.vue`、`SettingsLayout.vue`、`SettingsUsersView.vue`、`SettingsGroupsView.vue`、`SettingsConfigView.vue`、`AuditLogTable.vue`、`AppFooter.vue`、16 國語系）**：
  - **桌機全寬鋪滿與頁首主按鈕靠左對齊**：解除 `.app-main` 原 `1600px` 寬度限制以對齊頂部全寬導覽列，將 `TagAdminLayout` 與 `DocumentLayout` 左欄調整為自適應 `clamp(340px, 24vw, 440px)`，移除 `TagEditView` 卡片 `820px` 上限並修復 `.color-field` 內部撐寬問題；將工作流程中心、工作流程管理、使用者管理、群組管理頁首主要按鈕改為緊鄰標題左側（改善大螢幕動線），放寬頁尾語系選單寬度消除省略號截斷，並將 16 國語系建立流程範本按鈕／標題統一調整為「**設計新流程**」（英文 `Design Workflow`），與「發起工作流程」明確區隔。
  - **手機（`390×844`）與平板（`768×1024`）零溢位響應式全面修補**：根治手機版 `SettingsConfigView`（SMTP 選單 `+73px` → `0px`）與 `DocumentView`（`+24px` → `0px`）水平破版；於 `AppLayout` 加入手機／平板漢堡折疊導覽抽屜（頂欄高度由 `202px` 精簡至 `53px`）並於 `SettingsLayout` 加入可收合側邊選單（由 `820px` 精簡至 `43px`，首屏直接呈現設定內容）；於 `AuditLogTable` 手機版改採雙行堆疊排版避免檔名腰斬，並讓 `WorkflowCenterView` 流程分頁列於窄螢幕自動換行顯示全部 7 個分頁。
- **個人標籤空間 — 每位帳號專屬私人根標籤與自建子標籤（`dbupdate-072-0.sql`、`ConfigType.java`、`ConfigUtil.java`、`Tag.java`、`TagDao.java`、`AclDao.java`、`AuditLogDao.java`、`LuceneIndexingHandler.java`、`BaseResource.java`、`AppResource.java`、`TagResource.java`、`DocumentResource.java`、`AclResource.java`、`AuditLogResource.java`、`UserResource.java`、`document.ts`、`tagTree.ts`、`TagAdminLayout.vue`、`TagAdminDocumentView.vue`、`TagDocCheckboxNode.vue`、`TagTree.vue`、`TagTreeNode.vue`、`TagParentPicker.vue`、`TagEditView.vue`、`DocumentLayout.vue`、`DocumentView.vue`、`DocumentEditView.vue`、`AuditLogTable.vue`、`SettingsConfigView.vue`、`TestTagResource.java`、`TestDocumentResource.java`、`tagTree.spec.ts`、16 國語系）**：
  - **惰性自動建立個人空間與系統組態總開關（DB v72，`TAG_PERSONAL_ROOT_B`、`PERSONAL_TAG_SPACE_ENABLED` 預設開啟）**：所有非 `guest` 使用者透過冪等端點 `POST /api/tag/personal/ensure` 自動擁有唯一一顆僅限本人可見（`READ + WRITE`）之個人根標籤，固定置頂於標籤樹最上方並以專屬居家／鎖頭圖示及 16 國多語系名稱（「個人空間」／`Personal Space`）與公司公共標籤區隔（同步統一顯示於文件詳情晶片、快速貼標晶片與核取樹、進階搜尋標籤選單、拖曳子標籤路徑與最新活動稽核日誌）；`ADMIN` 可於「設定 → 系統組態」隨時啟閉總開關（`POST /api/app/personal_tag_space`），關閉後既有個人標籤與文件仍保持可見，僅停止自動建立與禁止新建個人子標籤（`403 PersonalTagSpaceDisabled`）。
  - **前後端雙重權限隔離、拖曳防呆與檢視者視角「未貼標籤的文件」**：後端 `PUT /api/tag` 同步收緊，非 `ADMIN`／非 `tag_editor` 一般帳號僅能於自己個人空間下建立子標籤（個人根佔第 1 層，共 5 層上限），嘗試建頂層或公共子標籤一律回 `403 TagManageForbidden`；個人根標籤受保護不可改名、改上層、排序或刪除（`400 PersonalRootTagProtected`），但可改顏色與說明並直接貼附文件；所有個人標籤強制 `hidden = false`、`inherit_acl = true`，全面封鎖透過 `PUT /api/acl` 授權給他人（`403 PersonalTagAclForbidden`）、嚴禁個人與公共標籤跨邊界搬移（`400 PersonalTagBoundaryViolation`），並排除個人標籤對非建立者 `allow_download` 修改權之越權提升（`DocumentResource`）。開放一般帳號從「未貼標籤的文件」與公共標籤拖曳可編輯文件至自己有寫入權的標籤（含個人空間），同時阻擋拖放至唯讀標籤，並將「公共標籤 → 個人空間」及唯讀來源拖曳強制鎖定為僅加掛（隱藏移動按鈕以保留原公共標籤）。將「未貼標籤的文件」（`TagDao.findUntaggedDocuments`）改為檢視者相對視角，並於 `AclDao`、`TagDao`、`LuceneIndexingHandler` 與 `AuditLogDao` 統一純 ANSI SQL 的純個人文件隱私判定：凡共享予 `common`、部門群組或同事的未貼標籤文件，即使被某人收進個人空間，對其他具權限成員與 `ADMIN` 仍完整保留於未貼標籤清單且不外洩任何人的個人標籤；僅對建立者以外無任何內部使用者／群組 ACL 之純個人文件（含僅設外部匿名分享 `T_SHARE` 者），才於標籤樹、未貼標籤、直連 API、全文搜尋與稽核日誌全鏈路對未變身 `ADMIN` 嚴密隱身。
  - **離職資產移轉防衝突與職務代理相容**：個人空間內文件仍可自由同時貼公共標籤、建立分享連結或送審工作流程；職務代理期間沿用完整業務代理原則可正常檢視與操作；離職資產移轉（`POST /api/user/{username}/transfer`）自動將離職者個人根標籤解除保護並改名為 `<原帳號>_personal` 轉為普通標籤，避免接手人產生重複個人空間。
- **Docker／Portable 升級後 SPA 黑屏自動復原防護（`RobotsFilter.java`、`chunkRecovery.ts`、`main.ts`、`router/index.ts`、`App.vue`、`chunkRecovery.spec.ts`、`TestRobotsFilter.java`）**：
  - 於後端 `RobotsFilter` 對 SPA 入口頁面（`/`、`/index.html`、`/share.html`）強制加上 `Cache-Control: no-cache, no-store, must-revalidate`、`Pragma: no-cache` 與 `Expires: 0`，避免升級後瀏覽器或反向代理沿用快取的舊版 `index.html` 與失效 Vite Chunk 雜湊（`/assets/*` 仍維持內容雜湊快取不影響效能）。
  - 前端新增 `vite:preloadError`、`router.onError`、`router.isReady()` 舊 Chunk 404 自動重整機制（內建 `sessionStorage` 15 秒節流鎖防止斷網無限重刷），並於啟動重建索引遮罩關閉時自動檢查空白路由與 `serverUnavailable` 狀態，根治升級重建完成後出現全黑畫面需手動重刷的問題。
- **舊版 Office（`.doc`／`.xls`／`.ppt`）雙軌 PDF 預覽 — 純 Java 本機轉換器 ＋ OnlyOffice 高還原優先與自動救場（`pom.xml`、`docs-core/pom.xml`、`DocFormatHandler.java`、`PptFormatHandler.java`、`XlsxFormatHandler.java`、`OnlyOfficeService.java`、`PdfUtil.java`、`PreviewRebuildService.java`、`FileResource.java`、`DocumentResource.java`、`format.ts`、`FilePreviewModal.vue`、`OnlyOfficeServiceTest.java`、`LegacyOfficeFormatHandlerTest.java`）**：
  - **補齊舊版 Office 純 Java 本機轉換器（`poi-scratchpad:5.2.0`）與 OnlyOffice 優先批次重建預覽**：新增 `DocFormatHandler`（`.doc` 段落／表格／內嵌圖片與誤改副檔名 `.docx` 相容）、`PptFormatHandler`（`.ppt` HSLF 含 Pan-CJK 字型投影片繪製），並擴充 `XlsxFormatHandler` 同時支援 `.xlsx` 與 `.xls`（`WorkbookFactory`＋`HSSFColor`），無需安裝 LibreOffice 即具備離線縮圖、全文搜尋索引、PDF 預覽與整份文件匯出 PDF 能力；同時為 `DocxFormatHandler` 缺少儲存格內距的表格補上預設 `w:tblCellMar`，避免離線轉 PDF 時中文字壓線貼齊表格底框；同步升級「**設定 → 系統監控 → 重建預覽圖與縮圖**」（`PreviewRebuildService` 與 `SettingsMonitoringView.vue`）納入 `.doc`／`.xls`／`.ppt`（及 `.ods`／`.odp`／`.rtf`），且在已啟用 OnlyOffice 時優先透過 OnlyOffice 一次產出高還原 `_pdf`、`_web` 與 `_thumb`（未啟用或失敗時自動降級本機轉換器）。
  - **OnlyOffice 高精準轉 PDF 優先與自動救場（`POST /ConvertService.ashx`）**：當系統已啟用 OnlyOffice 且由已登入非訪客使用者預覽或匯出 `.doc`／`.xls`／`.ppt`／`.ods`／`.odp`／`.rtf` 時，`PdfUtil.getOrCreatePdfFile` 優先交由 OnlyOffice 轉出高還原不跑版 PDF 並快取為 `<檔名>_pdf`（內建 100 MB／120 秒保護上限、全域 4 併發信號量、同檔去重鎖、防 SSRF 下載與 `%PDF-` 檔頭驗證），OnlyOffice 停用／連不上時自動無縫降級回本機純 Java 轉換器兜底；新版 `.docx`／`.xlsx`／`.pptx`／`.odt` 維持本機優先，若遇複雜檔案本機轉檔失敗亦自動改由 OnlyOffice 救場；匿名公開分享頁僅複用既有 `_pdf` 快取、絕不觸發新轉檔。
  - **修復 `GET /api/file/{id}/pdf` 吞掉 404 錯回 500、橫向 PDF 旋轉方向與預設 16px 基準字型（`FileResource.java`、`FilePreviewModal.vue`、`SettingsMonitoringView.vue`、`TagAdminLayout.vue`、`theme.ts`、`AppLayout.vue`、`SettingsAccountView.vue`、16 國語系）**：修正 `FileResource.pdf()` 於 `try` 內丟出 `NotFoundException` 卻被自己 `catch (Exception)` 吞成 HTTP `500` 的缺陷（正確放行 `WebApplicationException` 回 `404`），更新 `FilePreviewModal.vue` 遇 `404` 改呈現友善無法預覽提示並尊重 PDF 頁面內建 `page.rotate`（修正橫向 `.xls`／`.xlsx` 與橫向 PDF 預覽側躺 90° 問題），修正系統監控重建預覽執行中狀態語系、精簡各語系側邊欄「新增標籤／新增文件」按鈕文字（英文 `Add tag`／`Add doc`）避免折行，並將全站 100% 基準字型由舊版 `14px` 調回瀏覽器與 PrimeVue 4 標準 `16px`（支援 `12px`～`24px` 並平滑遷移既有預設 `14px` 瀏覽器設定，搭配等比縮放之導覽列 Logo 與 `A- / 100% / A+` 控件）。
- **工作流程自動啟用職務代理系統關卡（`ACTIVATE_DELEGATION`）與 16 國語系請假示範範本（`RouteStepType.java`、`RouteStepTransition.java`、`RouteModelResource.java`、`RouteResource.java`、`WorkflowPdfExportService.java`、`WorkflowDocxTemplateService.java`、`AppContext.java`、`leave-request/*.json`［16 語系］、`WorkflowManageEditView.vue`、`WorkflowFlowDiagram.vue`、`WorkflowDetailDialog.vue`、`DocumentViewWorkflow.vue`、`DocumentReviewerCard.vue`、`workflowForm.ts`、`TestDelegationResource.java`、16 國語系）**：
  - **獨立系統自動關卡（`RouteStepType.ACTIVATE_DELEGATION`、`RouteStepTransition.ACTIVATED`）**：新增核准後自動執行之系統關卡（沿用 `RTP_ROUTING_RULES_C` 零資料庫異動，維持 `WORKFLOW_SCHEMA_VERSION = "4.0"`），嚴格要求前方至少包含 1 個 `APPROVE`／`VALIDATE` 關卡（禁止設於第 1 關，並阻擋平行會簽、表單欄位、上傳、駁回、手動簽核、退回候選與改派），支援必填綁定表單 `DATE_RANGE`（正規化為 `00:00:00 ~ 23:59:59`）／`DATETIME_RANGE` 欄位，以及選填綁定 `USER_PICKER` 指定對象欄位。
  - **僅啟用預先設定代理人與防呆自動略過**：前關核准通過後，系統自動將發起人「已預先設定」之有效非管理員代理人強制設為啟用並覆寫起訖時間（涵蓋原停用／已過期／永久有效，且不受 `USER_DELEGATION_SELF_MANAGE=false` 限制）同時寫入 `T_AUDIT_LOG`；絕不憑空建立新代理關係——若發起人無有效代理人、屬管理者／停用帳號、缺少有效日期區間，或指定人員不在發起人既有代理名單內，皆自動標記 `SKIPPED` 並記錄 5 種結構化多語系標記（`AUTO_DELEGATION_*`），於前端簽核歷程、青色虛線流程圖節點、PDF 匯出與 DOCX 範本完整呈現。
  - **內建請假單範本示範（16 語系）、關閉競態與選員防卡死修復**：同步更新全部 16 國語系內建 `leave-request/*.json` 請假申請單範本，於「人資確認」後與「核准通知（代理人）」前內建示範用 `ACTIVATE_DELEGATION` 關卡（綁定 `leave_period` 與 `deputy`）；強化 `AppContext.shutDown()` 等待 `WebhookDeliveryService` 優雅終止後再釋放單例；並於實機驗收中修復 `UserTargetPicker.vue`／`WorkflowFormRenderer.vue`／`WorkflowManageEditView.vue` 在表單 `USER_PICKER` 選取人員時因參考不等觸發雙向 `watch` 無限迴圈造成分頁凍結的重大問題（加入 `isSameTarget` 結構相等守衛）。
- **職務代理大量帳號優化 — 全站管理總覽、部門快取多選挑人與管理者變身設定（`BaseResource.java`、`UserDelegationDao.java`、`DelegationResource.java`、`UserTargetPicker.vue`、`SettingsDelegationView.vue`、`SettingsUserEditView.vue`、`TestDelegationResource.java`、16 國語系）**：
  - **ADMIN 全站職務代理總覽與批次操作（`GET /api/delegation/admin/all`、`POST /api/delegation/admin/batch`）**：升級 `ADMIN` 進入「設定 → 代理人設定」為全站代理控制台，支援關鍵字搜尋（被代理人／代理人／部門／備註）、狀態與組織階層部門篩選、分頁、單頁直接指派、勾選批次停用／刪除（同步標記 Token `REVOKED` 即時回 `401 DelegationExpired`）與一鍵清理全站已過期紀錄（僅清理 `enabled=true` 且到期之紀錄）。
  - **大量帳號秒搜快取、部門篩選與一次多選（`POST /api/delegation/batch`、`UserTargetPicker.vue`）**：為人員選擇器加入 60 秒快取（連動 `directoryStore.invalidate()`）避免逐字重打 API、選項顯示部門並支援部門關鍵字與部門下拉篩選，新增代理對話框支援一次連續多選多位代理人並以全有或全無檢核 10 位上限與自動略過重複對象。
  - **一般使用者自設代理人總開關（`ConfigType.USER_DELEGATION_SELF_MANAGE`，預設 `false`，`POST /api/app/user_delegation_self_manage`）**：管理員可於「設定 → 系統組態」或「設定 → 代理人設定（全站總覽）」頂部隨時啟閉；關閉時（預設）一般使用者端新增／批次／編輯／刪除一律回 `403 DelegationSelfManageDisabled` 並轉為唯讀提示，但不影響既有效代理之切換使用，且系統管理員（含管理者變身）完全不受限。
  - **開放管理者變身期間設定代理人**：允許 `ADMIN` 變身成一般帳號後直接於該帳號的「個人設定 → 代理人設定」新增／開關／編輯／刪除代理人（稽核日誌記錄真實變身管理員），同時維持禁止變身疊代理（`AlreadyImpersonating`）與禁止一般代理套娃（`DelegationActionForbidden`）。
- **本地帳號首次轉移 LDAP 時強制同步名稱與 Email（`LdapAuthenticationHandler.java`、`LdapAuthenticationHandlerTest.java`）**：
  - 當既有非 `admin` 本地帳號（`INTERNAL`）首次透過 LDAP 驗證成功並轉移為 `auth_source=LDAP`（同步重置作廢本地密碼）時，若 LDAP 具備非空白的顯示名稱或 `mail`，將強制覆蓋原本地名稱與 Email；若 LDAP 對應欄位為空或未設定，則保留原本地設定不被覆蓋；後續 LDAP 登入維持保留既有資料不重複覆蓋，內建 `admin` 緊急登入保護不受影響。
- **使用者職務代理與明確切換代理身分（`dbupdate-071-0.sql`、`UserDelegation*.java`、`DelegationResource.java`、`TokenBasedSecurityFilter.java`、`AuditLogUtil.java`、`RouteResource.java`、`WorkflowPdfExportService.java`、`WorkflowDocxTemplateService.java`、`SettingsDelegationView.vue`、`SettingsUserEditView.vue`、`AppLayout.vue`、`TestDelegationResource.java`、`UserDelegationDaoTest.java`、16 國語系）**：
  - **多對多代理與選填時段排程（DB v71，`T_USER_DELEGATION`）**：一般使用者可於「設定 → 代理人設定」（及 `ADMIN` 於「設定 → 使用者管理」）為單一被代理人設定最多 10 位代理人，支援總開關與選填精確至分鐘的起訖時間（留空即開關開啟便持續生效）；允許雙向互設（`A ↔ B`），嚴格排除 `ADMIN` 與 `guest` 參與代理、禁止自我代理與轉代理套娃（`A → B → C`），代理期間被代理人本人仍可正常登入操作，且不發送多餘站內通知。
  - **明確切換代理 Session 與即時撤銷（`T_AUTHENTICATION_TOKEN.AUT_DELEGATEID_C`）**：代理人於頂部導覽列可直接查看並一鍵切換生效中的可代理對象，進入獨立代理 Session 並顯示與管理者變身視覺區隔的常駐代理橫幅與 `[切回自己]` 按鈕；每次請求皆即時檢核授權狀態，一旦關閉開關、刪除、到期或任一方帳號停用即立刻清除 Token 並回傳 `401 DelegationExpired` 導回登入頁；代理期間開放完整業務權限（標籤、文件、OnlyOffice 編輯、歷史版本與 Diff、分享連結、工作流程），並嚴格封鎖高敏設定（修改密碼／Email／名稱、2FA、API Key、Session 管理、代理人設定、刪除帳號與系統維護，一律回 `403 DelegationActionForbidden`）。
  - **工作流程雙軌簽核落款與全域稽核軌跡（`T_ROUTE_STEP.RTP_IDDELEGATEDFOR_C`）**：代理期間執行簽核時自動寫入真實簽核人（`B`）與結構化被代理人欄位（`A`），不汙染簽核留言且不觸發 `skip_if_same_as_previous` 誤略過，並於前端簽核歷程、PDF 匯出與 DOCX 範本清楚呈現；`AuditLogUtil` 自動於代理期間所有稽核日誌附註 `[Delegate: B -> A]`。
- **Vue 3 前端架構全面現代化改版（Phase 0～6，全面取代舊版 AngularJS 1.8 / Grunt / Bootstrap 3）**：
  - **現代化前端技術棧（`docs-web/src/main/webapp/`）**：全面遷移至 **Vue 3.5 + PrimeVue 4 + Vite 7 + Pinia 3 + TypeScript 5.9 + vue-i18n 11**，全程離線零外部 CDN 相依，內建全站淺色／深色雙主題（`html.dark-mode`）、導覽列字型縮放（`A- / 100% / A+`）、16 國語系完整性檢核（`npm run i18n:check`，1,532 鍵 × 16 語系）與 Vitest 單元測試（36/36 全數通過）。
  - **文件搜尋、預覽與公開分享**：重構文件搜尋（`#/document`）、文件檢視頁、PDF.js 浮水印預覽與純文字檢視、檔案歷史版本、回收桶（`#/settings/trash`）與免登入唯讀公開分享頁（`#/share/:docId/:shareId`）；文件搜尋徹底與工作流程脫鉤，並於搜尋結果直接呈現 Lucene 粗體命中相連片段（`<strong>`）。
  - **5 層標籤管理與多格式報表升級**：重構標籤文件管理（`#/tagadmin`）支援 5 層階層、即時搜尋展開、拖曳排序與權限管理；強化多格式標籤匯出報表（**PDF** 內嵌 Noto Sans CJK TrueType 字型跨 Windows／Linux／Docker 正常顯示並加入同標籤多文件區隔線、**HTML**、**Excel** 依多行內容自動調整欄寬列高、**JSON**），並同步內建外掛 iframe（線上考試、OpenProject 排程）深淺色主題。
  - **組織架構、通訊錄與設定中心**：重構帳號與群組雙分頁組織樹（`#/user`，L0～L4 階層與人員清單）、管理者變身橫幅與全套設定模組（個人設定、安全性與 API Key、連線階段、已分享連結、系統組態含 OCR 儲存前檢查防呆、詞彙、中繼資料、收件匣、多台 LDAP、系統監控、備份還原、外掛管理與 SBOM）。
  - **工作流程中心與動態表單引擎**：完整重構工作流程中心 6 大分頁（`#/workflow`）、工作流程管理（`#/workflow/manage`）、流程設計器（12 種動態欄位含藍綠色 `GRID` 明細表、關卡權限 `editable_by`/`visible_to`、條件路由、平行／串簽會簽、16 國「內建範本」彈窗與即時 API 整合指南），並新增專屬全寬流程文件檢視頁（`/workflow/document/:id/workflow`），點選流程不再誤跳至「文件搜尋」；前後端與 PDF 統一改派紀錄排版（`[改派] YYYYMMDD HH:mm`、純名稱 `來源 -> 目標`、`--` 區隔）。
  - **自動化 Vue 3 前端 SBOM（`vite.config.ts`、`SbomService.java`）**：新增 Vite 建置外掛自動產出 `dist/sbom-frontend.json`（含實際安裝版本與 CycloneDX `purl`），於執行期 SBOM 徹底移除已退役之 AngularJS／jQuery／Bootstrap 3 條目。
- **全文檢索穩定性與 CLI 工具雙語文件強化**：
  - **RAM Lucene 啟動自動重建索引與命中片段保留（`LuceneIndexingHandler.java`）**：記憶體索引（`RAM`）啟動時自動於背景執行純索引重建（`OcrMode.NONE`），避免重啟後文件標題與檔名搜尋為空；並修正同文件標題與附件同時命中時 `highlight` 片段被覆寫為 `null` 之問題。
  - **CLI 工具統一雙語文件與英文輸出（`tools/`）**：將 `file-importer`、`moodle-exporter`、`workflow-api-client` 統一整理為英文為主（`README.md`）＋繁體中文（`README.zh-TW.md`），並將 `FileImporter.java`／`file-importer.jar` 改為固定英文終端與 Log 標籤，徹底避免 Windows CMD 亂碼。
- **資安清理 — 移除上游遺留實驗性 `JwtBasedSecurityFilter`（`web.xml`、`docs-web-common/pom.xml`）**：
  - 完整移除預設關閉之上游遺留 `JwtBasedSecurityFilter`（其直接信任未驗章之 JWT `iss` 欄位抓取 JWKS、缺乏白名單防護且寫死 `RSA256`），同步清除 `web.xml` 註冊與已無引用之 `com.auth0:java-jwt` 相依套件，縮減攻擊面與 SBOM 依賴，為後續導入標準 OIDC 預留乾淨架構。
- **底座全面升級 — Java 25 LTS、Ubuntu 26.04 LTS、Jetty 12.1.16 與 Hibernate ORM 7.4.18.Final 基線（`pom.xml`、`docs-core/pom.xml`、`docs-web/pom.xml`、`persistence.xml`、`QueryUtil.java`、`Dockerfile`、`.github/workflows/`、`scripts/`、`tools/`）**：
  - 將全專案編譯與執行基準由 Java 21 升級至 **Java 25 (LTS)**（`<release>25</release>`、升級 `net.bytebuddy:byte-buddy` 至 `1.18.17` 與 Eclipse Jersey 至 **`3.1.12`** 含 ASM 9.8+ 以完整支援 Java 25 class file v69 之 Hibernate／JAX-RS 掃描，並同步重編 `tools/file-importer/file-importer.jar` 與 `tools/moodle-exporter/moodle-exporter.jar`），原生具備 JDK 後量子密碼學（ML-KEM / ML-DSA 與 SunJSSE TLS 1.3 `X25519MLKEM768` 混合金鑰交換）。
  - 將 **Hibernate ORM** 由 `6.3.1.Final`（LGPL）升級至最新穩定版 **`7.4.18.Final`**（Apache License 2.0、**Jakarta Persistence `3.2.0`**）：補齊 Hibernate 7 獨立模組 `org.hibernate.orm:hibernate-scan-jandex`（`io.smallrye:jandex:3.3.2`）以支援自動 `@Entity` 掃描、升級 `META-INF/persistence.xml` 至 Jakarta Persistence `3.2` Schema（`<exclude-unlisted-classes>false</exclude-unlisted-classes>`）、於 `QueryUtil` 新增 `toDate()`／`toEpochMillis()`／`toEpochMillisOrZero()` 工具（附 `QueryUtilTest` 單元測試）並全面更新全專案 14 處 DAO／Resource 原生 SQL 時間欄位轉換與 `BackupService.java` 以相容 Hibernate 7 原生 `java.time.LocalDateTime`/`Instant`/`OffsetDateTime` 回傳型別，同時將 `docs-web/src/dev/resources/hibernate.properties` 舊版 `HSQLDialect` 對齊為 `H2Dialect`。
  - 將 `Dockerfile` 升級為 **`ubuntu:26.04` + `openjdk-25-jdk`**（內建 OpenSSL 3.5+ 系統級後量子 TLS），同步將 `pom.xml` Jetty 升級至 **`12.1.16`**、GitHub Actions CI（`build-deploy`、`codeql`、`dast`）升至 Temurin 25，並強化 Portable 打包與啟動腳本（`package-portable.ps1`、`package-portable.sh`、`start/stop/demo.{bat,sh}`）檢核為 Java 25+，且每次打包自動檢查並下載最新穩定版 Jetty 12（離線優雅降級本機快取，不擅改 `pom.xml` 僅印出版本落差提醒）。
- **Restic 新機移轉一鍵還原、Portable 雙平台內建與維護模式升級（`ResticBinaryManager.java`、`ResticBackupService.java`、`AppResource.java`、`BackupResource.java`、`InitialSetupDialog.vue`、`SettingsBackupView.vue`、`scripts/package-portable.ps1`、`package-portable.sh`、`scripts/templates/start.sh`、`BACKUP_GUIDE*.md`、16 國語系）**：
  - **初始化精靈自動偵測 Restic 倉庫並支援免維護模式一鍵移轉還原**：全新未初始化系統（`file_encrypt_locked == false`）由直屬管理員登入時，`GET /api/app` 主動偵測預設備份路徑是否含既有 Restic 倉庫並於 `InitialSetupDialog` 提供「全新安裝／從現有 Restic 備份移轉還原」雙模式；透過專屬 `GET /api/backup/restic/migration/detect`、`POST /api/backup/restic/migration/inspect`、`POST /api/backup/restic/migration/restore` 單欄輸入原密碼即可讀取快照並一鍵完成整機還原（無須先完成無意義初始化或手動修改 `server.properties`），還原完成後立即鎖定為 `file_encrypt_locked=true` 並恢復嚴格 `maintenance.mode=true` 門檻（已初始化系統呼叫移轉端點一律回 `403 InitialSetupAlreadyCompleted`）；同步簡化「設置 → 備份」解鎖既有磁碟倉庫為單次密碼輸入。
  - **智慧版本擇優執行檔解析與 Linux 權限/`noexec` 防護（`ResticBinaryManager`）**：遵守 `RESTIC_BIN` 環境變數優先，其餘自動掃描 `<data>/bin`、Portable `bin/`（含 `jetty.base` 與當前目錄）、系統 `PATH` 與 OS 標準路徑並比較語意版本自動採用最新版；於非 Windows 自動修復遺失之 POSIX `0755` 權限，遇 `noexec` 掛載或權限拒絕安全跳過回退並回報診斷警訊。
  - **維護模式受控線上升級 Restic 執行檔（`GET /api/backup/restic/upgrade/check`、`POST /api/backup/restic/upgrade`）**：限定直屬管理員且處於 `maintenance.mode=true` 時執行；鎖定官方 GitHub Releases（`restic/restic`，優先無限流 Redirect 查版＋API fallback），強制比對官方 `SHA256SUMS`、複用 `commons-compress` 解壓 `.bz2`／JDK 解壓 `.zip`，先於 `<data>/bin/` 原地落地暫存檔設 `0755` 並執行 `version` 預檢（防 `noexec` 與架構不符），通過後才原子替換至 `<data>/bin/restic(.exe)`。
  - **Portable 打包自動內建雙平台 `restic`**：升級 `scripts/package-portable.ps1` 與 `package-portable.sh` 比照 Jetty 12 自動保鮮機制於 `tools/restic/` 快取並驗證 `SHA256SUMS`（離線降級沿用本機最高版快取），自動同時打包 Windows `bin/restic.exe`（PE 驗證）與 Linux x64 `bin/restic`（ELF 驗證，Windows 透過內嵌 Java + `commons-compress` 零外部工具解壓 `.bz2`），並於 `start.sh` 啟動前自動 `chmod +x bin/restic`。
- **文件分享訪客上傳（雙向補件／僅收件箱模式）與全連結到期控管（`dbupdate-070-0.sql`、`Share.java`、`ShareDao.java`、`FileDao.java`、`FileUtil.java`、`ShareFilenameUtil.java`、`Notification*.java`、`ShareAccessUtil.java`、`ShareResource.java`、`DocumentResource.java`、`FileResource.java`、`CommentResource.java`、`ForbiddenClientException.java`、`ShareSettingsFields.vue`、`DocumentView*.vue`、`SettingsShareView.vue`、`ShareView.vue`、`AppLayout.vue`、`NotificationsCenterView.vue`、`TestShareResource.java`、`ShareFilenameUtilTest.java`、16 國語系）**：
  - **雙向補件與僅收件箱模式（DB v70，`T_SHARE`）**：於 `T_SHARE` 新增 `allow_upload`（預設關閉）、`upload_only`（自動強制開啟上傳並關閉下載／匯出）、`require_uploader_name`、全連結適用之 `expire_date`、動態檔數上限 `max_upload_count` 與分享建立者 `SHA_IDUSER_C`，並於建立分享彈窗、文件權限頁與「設定 → 已分享連結」同步支援完整設定與事後編輯；專屬免登入上傳端點 `PUT /api/share/{shareId}/file` 永遠禁止覆蓋或刪除既有檔案；啟用「僅收件模式」時訪客僅能看到文件標題、說明（收件指示）與上傳區，後端嚴格封鎖既有檔案清單、原檔、縮圖、純文字、ZIP、PDF 與留言（一律回 `403`），上傳後僅於當次瀏覽器分頁記憶體顯示上傳收據（無預覽／下載連結，重整即清除）。
  - **全連結到期控管、動態總檔數上限與同名自動序號防撞（`ShareAccessUtil`、`ShareFilenameUtil`）**：任何文件分享連結到期後全端點統一回傳 JSON `403 ShareExpired` 並顯示專屬「此分享連結已過期」提示頁，管理列表保留該連結並標示紅色「已過期」徽章以便擁有者延長期限或撤銷；`max_upload_count` 依文件鎖動態計算所有未刪除最新版檔案總數（達上限回 `400 ShareUploadLimitReached`，擁有者刪檔後自動釋放額度，且僅收件模式隱藏 `X / Y` 累計數量）；檔名自動清除路徑穿越與非法字元、依上傳者姓名冠 `<姓名>_` 前綴並於同名時自動遞增 ` (2)`、` (3)`，絕不拋 `FileNameDuplicate` 或洩漏既有檔名。
  - **擁有者歸屬、單筆 `guest` + IP 稽核紀錄與 60 秒站內通知合併（`Notification.TYPE_SHARE_UPLOAD`）**：訪客上傳檔案歸屬文件擁有者（沿用其空間配額、加密金鑰、縮圖／OCR／Lucene 流程），僅寫入單筆 `CREATE` 稽核紀錄（匿名記為 `guest`、已登入記原帳號，並於訊息附帶分享名稱、上傳者姓名、備註與淨化後客戶端 IP），並同時發送站內通知給文件擁有者與分享建立者（自動去重並排除 `guest` 與停用帳號，60 秒內同文件連續未讀 `SHARE_UPLOAD` 通知自動原地合併摘要）。
- **OnlyOffice Document Server 線上檔案編輯與即時多人共編整合（`ConfigType.java`、`ConfigUtil.java`、`OnlyOfficeJwtUtil.java`、`OnlyOfficeSessionTracker.java`、`OnlyOfficeService.java`、`AppResource.java`、`FileResource.java`、`OnlyOfficeResource.java`、`SettingsConfigView.vue`、`OnlyOfficeEditorView.vue`、`DocumentViewContent.vue`、`FilePreviewModal.vue`、`docker-compose*.yml`、`OnlyOfficeJwtUtilTest.java`、`OnlyOfficeServiceTest.java`、`TestOnlyOfficeResource.java`、16 國語系）**：
  - **零新外部相依 HS256 JWT、自簽 HTTPS 與啟用前雙段連線防呆**：於既有 `T_CONFIG` 儲存 OnlyOffice 組態（免資料庫遷移），以 AES-256-GCM 加密儲存 `JWT_SECRET`（絕不回傳明文），同時支援公開網址、選填內部網址（Docker 內網／跨主機）與回呼網址及「信任自簽 SSL/TLS 憑證」開關；於 `POST /api/app/onlyoffice/test` 與啟用存檔時強制執行雙段實測（`GET /healthcheck` ＋ HS256 簽章呼叫 `CommandService.ashx` 驗證密鑰一致並回報版本），失敗即阻擋啟用，並於設定頁自動偵測 HTTPS 網頁配 HTTP 公開網址之 Mixed Content 風險給予反向代理指引。
  - **嚴格權限隔離、可編輯類型勾選（Word／Excel／PPT／PDF）、全域禁止下載連動與全螢幕獨立編輯頁（`#/onlyoffice/:docId/:fileId`）**：限定已登入非 `guest` 使用者存取（嚴禁公開分享頁）；維持點擊原檔開啟既有快速內建預覽，並提供 `ONLYOFFICE_EDITABLE_TYPES` 四類勾選開關（預設全勾：Word `.docx/.odt`、Excel `.xlsx/.ods/.csv`、PowerPoint `.pptx/.odp`、PDF `.pdf` 限 OnlyOffice 8.1+ 含 `fillForms`），未勾選類型隱藏「線上編輯」且後端拒絕編輯（`400 OnlyOfficeFormatEditDisabled`），Office 格式（含 `.doc/.xls/.ppt`）保留次要「以 OnlyOffice 檢視」，而 `.pdf` 維持內建 PDF.js 預覽（未勾選 PDF 編輯時完全不顯示 OnlyOffice 按鈕）；測試連線失敗自動切回停用，編輯器內 `download`／`print`／`copy` 精準連動既有 `canDownload` 權限，自動同步語系與深淺色主題，並於瀏覽器尚未信任外部自簽憑證時提供一鍵前往信任憑證與重試引導。
  - **多人協作、顯式「儲存／Ctrl+S」進版（`status = 6`）、防 SSRF 存檔與 Docker Compose 選配 Profile**：同一最新版核發一致 `document.key` 並採顯式存檔模式（`autosave: false`、`forcesave: true`、`coEditing: strict`）搭配檔案卡片「線上編輯中 (N)」即時徽章（支援前景輕量自動刷新，背景分頁零請求）；`GET /api/onlyoffice/download/{id}` 以單檔短效簽章 Token 支援加密儲存即時解密串流，`POST /api/onlyoffice/callback` 強制雙重驗簽（單檔 Token ＋ OnlyOffice HS256 JWT），**僅於使用者主動按儲存／`Ctrl+S`（`status = 6, forcesavetype = 1`）才寫入版本**（同場開啟會話內連按多次儲存以 `FileUtil.swapFile` 原地合併為單一新版不爆碎片版，未按儲存直接關閉 `status = 2`/`4` 僅清場絕不進版），同時自動將 `public_url` 改寫為 `internal_url` 並施以嚴格 SSRF 主機白名單與備份／還原期間拒寫保護，新版本歸屬原檔案擁有者且於 Audit Log 記錄所有實際協作者，並於併發手動上傳時自動順接最新版本号避免覆蓋；同步於 `docker-compose.yml` 與 `docker-compose.postgres.yml` 新增預設不啟動之 `profiles: ["onlyoffice"]` 範本。
- **零新增依賴線上檔案版本差異比對（`ConfigType.java`、`ConfigUtil.java`、`MyersDiffUtil.java`、`FileDiffExtractors.java`、`XlsxStreamingDiffExtractor.java`、`FileDiffService.java`、`AppResource.java`、`FileResource.java`、`SettingsConfigView.vue`、`FileVersionsDialog.vue`、`FileDiffModal.vue`、`fileDiff.ts`、`FileDiffConfigTest.java`、`MyersDiffUtilTest.java`、`FileDiffEngineTest.java`、`TestFileDiffResource.java`、`fileDiff.spec.ts`、16 國語系）**：
  - **系統組態總開關與四類格式細分控制（`FILE_DIFF_ENABLED`、`FILE_DIFF_TYPES`）**：於 `T_CONFIG` 新增預設關閉（`false`）之總開關與四類格式核取方塊（Word `.docx`/`.odt`、Excel `.xlsx`/`.csv`、純文字 `.txt`/`.md`/`.json`/程式碼、PDF `.pdf`，全取消持久存為 `NONE`），透過 `GET/POST /api/app/file_diff` 與「設定 → 系統組態」由 `ADMIN` 統一控管。
  - **零新增依賴串流差異比對引擎（`GET /api/file/diff`）**：純 Java 實作 Myers `O(ND)` 差異演算法與 Unicode 行內字元高亮、SHA-256 秒判相同快路徑、`poi-ooxml` SAX 串流兩段式 Excel 引擎（`XSSFReader` ＋ `XSSFSheetXMLHandler`，僅比對快取顯示值忽略公式差異、Row LCS 列對齊＋逐格比對、自動配對 `.csv` ↔ `.xlsx` 首表、上限 **200 工作表**與單張 **10,000 列 × 100 欄**）、保留段落與表格原序之 `.docx`/`.odt` 抽取器（上限 **20,000 段**）、自動相容 UTF-8 BOM 與台灣 Windows `MS950`/Big5 之純文字／CSV 編碼偵測（上限 **10 MB**），以及 `PDFBox` `setupMixed(50MB)` 逐頁內嵌文字抽取（上限 **500 頁**、不觸發即時 OCR、掃描無文字層明確回報 `SCANNED_PDF_NO_TEXT`）；搭配單檔 50 MB 上限、`Semaphore(2)` 併發限流保護 `-Xmx1g` 容器、`>70%` 大幅異動警告先收合、2,000 筆差異截斷與跨類別／舊版／密碼保護檔案 Metadata 降級摘要。
  - **超大比對彈窗與嚴格防外洩連動（`FileVersionsDialog.vue`、`FileDiffModal.vue`）**：嚴格限已登入非 `guest` 且具文件編輯（`WRITE`）權限使用者比對同 `versionId` 版本鏈（唯讀使用者不顯示比對入口、絕不暴露於公開分享頁、不洗版 Audit Log、透明支援檔案加密儲存解密）；於「版本紀錄」開啟 `95vw × 90vh` 彈窗支援任選兩版與一鍵交換、並排／單欄與僅看差異上下文切換、Excel 左側可搜尋有變更工作表清單與按需載入快取、全程純線上檢視無匯出功能，並於 `canDownload == false` 強制禁選取複製及同步疊加系統預覽浮水印。
- **維護模式 Restic 快照單顆／批次刪除與獨立空間清理（`ResticBackupService.java`、`BackupResource.java`、`settings.ts`、`SettingsBackupView.vue`、`ResticBackupServiceTest.java`、`TestBackupResource.java`、`BACKUP_GUIDE*.md`、16 國語系）**：
  - **最高等級維護門檻與非同步 `forget`／`prune` 端點**：新增 `POST /api/backup/restic/snapshots/delete`（單顆與批次 1～100 筆去重、嚴格 hex 格式與倉庫存在性同步前置檢核、背景非同步執行 `restic forget` 不帶 `--prune`）與 `POST /api/backup/restic/prune`（背景非同步執行 `restic prune`、3600 秒逾時且絕不自動 `unlock`），皆強制限定直屬 `ADMIN` ＋ `<data>/server.properties` `maintenance.mode=true`（非維護模式一律回 `403 MaintenanceModeRequired`，空白機初始化精靈永不暴露），以 Restic `RUNNING` 鎖互斥執行且**不踢出線上使用者、不鎖全站唯讀**，並完整寫入系統 `AuditLog`。
  - **本機倉庫佔用快取、防誤刪分級確認與清空紅警**：擴充 `GET /api/backup/restic/status` 回傳記憶體快取之本機倉庫磁碟佔用 `repo_size_bytes`（輪詢期間零磁碟走訪，於作業完成或手動重整時更新）、`prune_recommended`、`last_deleted_count`、`last_reclaimed_bytes` 與清理前後容量；前端提供僅限當前分頁之多選勾選（切換分頁／搜尋自動清空）、單顆輸入快照短 ID 確認、批次列清單輸入 `DELETE` 確認、刪光全部快照至 0 顆之醒目紅色警告，以及獨立「清理空間 (Prune)」按鈕並於完成橫幅回報實際釋放空間與前後大小。

### 修復 (Fixed)
- **修復 PostgreSQL 啟動遷移因 HikariCP 預設 `autoCommit=true` 中斷導致缺少 `TAG_BLOCK_DOWNLOAD_B` 欄位，並移除頁尾舊版 `3.03-SNAPSHOT` 預設字串（`EMF.java`、`DbOpenHelper.java`、`DbOpenHelperAutoCommitTest.java`、`AppFooter.vue`、`index.html`、`AppLayout.vue`、`ShareView.vue`、`.github/workflows/build-deploy.yml`）**：
  - **PostgreSQL 啟動遷移強制關閉 `autoCommit` 與交易防呆**：於 `EMF.buildBootstrapMigrationProperties()` 明確設定 `hibernate.hikari.autoCommit=false` 與 `hibernate.connection.autocommit=false`，並於 `DbOpenHelper.open()` 取得 JDBC 連線後立即強制切換 `setAutoCommit(false)` 及為所有 `commit()`／`rollback()` 加上 `!connection.getAutoCommit()` 防呆。先前切換至 HikariCP（預設 `autoCommit=true`）後，H2 驅動會忽略該狀態下的 `commit()`，但 PostgreSQL JDBC 驅動會嚴格拋出 `Cannot commit when autoCommit is enabled`，導致查完 `DB_VERSION` 後即中止升級流程、跳過 `dbupdate-073-0.sql`（`T_TAG.TAG_BLOCK_DOWNLOAD_B`），引發 `/api/app` 回傳 500 並連鎖觸發背景重建索引錯誤。同步新增 `DbOpenHelperAutoCommitTest`（以嚴格模擬 PostgreSQL `PgConnection` 行為之 JDBC Proxy）永久防範回歸。
  - **前端頁尾預設版本、Logo 參數與 CI 產物清理**：移除 `AppFooter.vue` 殘留寫死的 `'3.03-SNAPSHOT'`（改為有後端資料時顯示 `v<current_version>`，否則顯示 `VBear Docs`）、更新 `index.html`／`AppLayout.vue`／`ShareView.vue` 之 `?v=3.03` 為 `?v=4.0.0`、將 `ShareView.vue` 頁首字樣對齊為 `VBear`，並將 `docs-web-*-vbear-tray.jar` 納入 GitHub Actions 建置產物上傳清單。
- **消除 CodeQL 安全性警訊 #62（`GET /api/file/{id}/data` 之 `CWE-22` 路徑注入靜態汙點誤報）（`FileResource.java`）**：
  - 將 `@QueryParam("size")` 原本之 Guava `Lists.newArrayList(...).contains(size)` 檢查改寫為直接映射編譯期固定常數字串（`safeSize` → `"_web"`／`"_thumb"` 與 `"/image/file-web.png"`／`"/image/file-thumb.png"`），於原始碼層級徹底切斷汙點流向 `Files.newInputStream(storedFile)` 並省去每次請求額外集合配置。
- **全面切換為單一 HikariCP 正式級資料庫連線池、堵死 `EntityManager` 洩漏並提前釋放慢速 I/O 連線（`pom.xml`、`docs-core/pom.xml`、`EMF.java`、`TransactionUtil.java`、`RequestContextFilter.java`、`DocumentDeletedAsyncListener.java`、`FileDeletedAsyncListener.java`、`FileResource.java`、`AppResource.java`、`app.ts`、`SettingsMonitoringView.vue`、`docker-compose.postgres.yml`、`HikariPoolTest.java`、16 國語系）**：
  - **導入單一 HikariCP 正式連線池（`org.hibernate.orm:hibernate-hikaricp:7.4.18.Final`）**：取代原 Hibernate 內建測試用 `DriverManagerConnectionProvider`（預設上限僅 `10` 且 `0ms` 不排隊直接拋出 `The internal connection pool has reached its maximum size`），改以單一 `VBear-HikariPool` 服務全站（預設 `DATABASE_POOL_SIZE=30`，安全夾限 `5`～`100`、`30 秒` 排隊等待、`180 秒` 連線佔用過久 WARN 偵測並支援 `DATABASE_LEAK_DETECTION_MS` 調整，同步更新 `docker-compose.postgres.yml`）；啟動遷移用臨時單連線 Registry 於 `DbOpenHelper.open()` 後立即釋放，且 `EMF.obtainConnection()`／`releaseConnection()` 統一走單一 HikariCP 連線池。
  - **徹底堵死連線洩漏與慢速下載／轉檔提前歸還連線**：將 `TransactionUtil.handle()` 與 `RequestContextFilter.doFilter()` 之 `tx.begin()` 全面納入 `try / catch / finally`，確保任何 `HibernateException`、`IOException`、提交失敗或 `Error` 皆必定關閉 `EntityManager` 並清理 `ThreadLocalContext`；新增 `TransactionUtil.commitAndCloseEarly()`，讓 `GET /api/file/{id}/pdf`（進入最長 120 秒 OnlyOffice／本機轉檔前）與 `GET /api/file/{id}/data`（寫完下載稽核後、開始串流前）立即歸還 DB 連線；同步移除 `DocumentDeletedAsyncListener` 與 `FileDeletedAsyncListener` 純 Lucene 刪索引之無謂 DB 交易。
  - **系統監控即時連線池狀態**：`GET /api/app` 僅對 `ADMIN` 回傳即時 `db_pool`（使用中／閒置／已建立／等待中／上限），並於「設定 → 系統監控」新增 16 國語系資料庫連線池監控卡片。
- **修復 CodeQL 安全性警訊 #60（`CWE-22` 路徑注入）與 #61（`CWE-614` 不安全 Cookie）（`FileResource.java`、`SecurityFilter.java`、`TokenBasedSecurityFilter.java`、`TestFileResource.java`、`TestDelegationResource.java`）**：
  - **路徑正規化與根目錄邊界防呆（`CWE-22`，CodeQL `java/path-injection`）**：強化 `POST /api/file/{id}`（`FileResource.update`）於轉掛文件時僅採用資料庫查回之 `DocumentDto.getId()`（不直接寫入原始 `document_id` 表單值），並於檔案搬移改名段及補跑內容萃取／索引段（`Files.exists`）前加入以不可變儲存根目錄 `DirectoryUtil.getStorageDirectory(null)` 為基準的 `.toAbsolutePath().normalize().startsWith(...)` 雙重邊界驗證，越界即回 `403 Forbidden`。
  - **補齊代理撤銷清除 Cookie 之 `Secure`／`HttpOnly` 屬性與撤銷交易即時提交（`CWE-614`，CodeQL `java/insecure-cookie`）**：為 `SecurityFilter.doFilter()` 於 `401 DelegationExpired` 送出之 `MaxAge=0` 清除用 `auth_token` Cookie 補上 `setHttpOnly(true)` 與 `setSecure(true)`，並於 `TokenBasedSecurityFilter.handleExpiredToken()` 補上 `TransactionUtil.commit()`，確保撤銷／過期 Token 之刪除不會因 `RequestContextFilter` 的 `4xx` 交易回滾而還原（杜絕純 HTTP 內網環境觸發重複 `401` 迴圈）。
- **限制檔案歷史版本檢視與舊版存取須具備 `WRITE` 權限（`DocumentViewContent.vue`、`TagEditView.vue`、`FileResource.java`、`TagZipExportService.java`、`TestFileResource.java`）**：
  - 前端文件卡片與列表模式在 `!document.writable` 時隱藏歷史版本（`pi-history`）按鈕並停用 `FileVersionsDialog`；標籤頁於 `!tag.writable` 時隱藏「下載含歷史版本 ZIP」選單選項。
  - 後端 `GET /api/file/{id}/versions` 與 `FileResource.checkFileAccessible()`（非最新歷史版本 `!file.isLatestVersion()`）強制檢核 **`PermType.WRITE`**（對唯讀使用者與公開分享連結一律回傳 `403 Forbidden`），且 `TagZipExportService` 即使帶入 `include_versions=true` 亦僅對具備 `WRITE` 權限的文件打包歷史版本。
- **修復大批次匯入 OOM、暫存檔掛載重複跑兩次 OCR、Lucene `AlreadyClosedException` 停擺並調升預設 JVM Heap 至 `-Xmx4g`（`FileEvent.java`、`FileUtil.java`、`FileProcessingAsyncListener.java`、`FileResource.java`、`AppContext.java`、`ThreadLocalContext.java`、`PdfFormatHandler.java`、`FileService.java`、`LuceneIndexingHandler.java`、`FileImporter.java`、`Dockerfile`、`docker-compose*.yml`、`scripts/templates/*`、`README*.md`、`tools/file-importer/README*.md`）**：
  - **消除「暫存檔上傳 → 掛載」重複跑兩次 OCR／文字萃取**：孤兒暫存檔（`documentId == null`）上傳時改標記 `extractContent=false`（僅生成預覽縮圖，完整相容 `testOrphanFile`），待 `POST /file/{id}/attach`（或 `POST /file/{id}` 指定 `document_id` 轉掛）取得正式文件語系時才沿用既有縮圖執行單次文字萃取／OCR 與索引；於 `FileProcessingAsyncListener` 加入 per-`fileId` 分段鎖杜絕同檔並發重入、寫縮圖前重查最新儲存目錄避免未加密模式搬移競態、於 `finally` 釋放 `web`／`thumbnail` 圖片緩衝，並將 `FileUtil` 處理中追蹤改為 `ConcurrentHashMap<String, AtomicInteger>` 計數。
  - **獨立有界背景檔案處理池、壓低 PDF／OCR 記憶體峰值與暫存回收執行緒安全**：將 `FileProcessingAsyncListener` 獨立至專屬有界 `fileProcessingEventBus`（預設 `2` 條執行緒，可透過 `DOCS_FILE_PROCESSING_CONCURRENCY` 設 `1`～`8`），避免慢速 AI OCR 拖垮輕量文件／刪除事件或撐爆記憶體；將 `PdfFormatHandler` 之 PDFBox 主記憶體緩衝由 `50 MB` 調降至 `16 MB`、AI Vision OCR（Ollama／OpenAI，送出前本會縮至 `1536px`）渲染改採 `200 DPI`（單頁 Heap 降幅 >55%，Tesseract 維持 `300 DPI`），並將 `FileService.referenceSet` 改為 `ConcurrentHashMap.newKeySet()`。
  - **Lucene `IndexWriter` 異常關閉自動重開復原**：強化 `LuceneIndexingHandler.handle()` 偵測 `!indexWriter.isOpen()` 或捕捉 `AlreadyClosedException` 時以同步鎖自動重開 `IndexWriter` 並重試寫入一次，避免一次瞬時 OOM 讓後續全文搜尋索引永久失效直到重啟容器。
  - **`FileImporter` 批次匯入韌性升級與預設 `-Xmx4g`**：未指定 `--lang` 時自動讀取 `GET /api/app` 的 `default_language`（不再誤套 `eng`）；針對 HTTP `500/502/503/504` 與網路瞬斷自動退避重試最多 3 次（`2s → 5s → 10s`，上傳重試前先比對孤兒清單防重複），並新增選用節流參數 `--delay-ms` 與重新打包 `file-importer.jar`；同步將 `JAVA_OPTIONS="-Dfile.encoding=UTF-8 -Xmx4g"` 寫入 `Dockerfile`、`docker-compose.yml`、`docker-compose.postgres.yml`、Portable 啟動／Demo 腳本與相關部署／匯入文件。
- **修復全新 PostgreSQL 資料庫初始化失敗導致全部資料表回滾清空之致命錯誤（`dbupdate-067-0.sql`、`DialectUtil.java`、`DbOpenHelper.java`、`BackupService.java`、`DialectUtilTest.java`）**：
  - 將 `dbupdate-067-0.sql` 中 `T_ROUTE_MODEL_VERSION` 誤用之 H2 專屬 `clob` 型別修正為跨資料庫標準 `longvarchar`，並於 `DialectUtil.transformToPostgresql()` 補上不區分大小寫的防禦性 `clob → text` 與方言關鍵字轉換；先前該語法錯誤會導致 PostgreSQL 在全新建庫時中止整筆交易並將 `000`～`066` 全部回滾，造成啟動後出現 `ERROR: relation "t_file" does not exist` 而無法登入。
  - 強化 `DbOpenHelper.java` 改以明確 `UTF-8` 讀取腳本、每個遷移版本完成後獨立 `commit`，並於 PostgreSQL 遇到語法錯誤時立即中止拋錯而非持續執行於 aborted 交易；同步修正 `BackupService.java` 還原尾段誤用不合法引號值 `SET LOCAL session_replication_role = 'DEFAULT'` 為 PostgreSQL 標準 `'origin'`、擴充還原資料表順序並以 `Savepoint` 保護 `session_replication_role = 'replica'`（相容非 superuser 帳號，必要時自動降級 `TRUNCATE ... CASCADE`），並新增 `DialectUtilTest` 自動掃描全部 70 支遷移腳本防範回歸。

---

## [v3.0.3]

### 新增與優化 (Added & Improved)
- **工作流程主表單欄位關卡填寫權限、嚴格機密遮蔽與設計器版面優化（`WorkflowFormUtil.java`、`RouteResource.java`、`DocumentResource.java`、`RouteModelResource.java`、`WorkflowForm.js`、`settings.workflow.edit.html`、`SettingsWorkflowEdit.js`、`Workflow.js`、`DocumentViewWorkflow.js`、`document.view.html`、`DocumentView.js`、`TestWorkflowFieldStagePermissions.java`、16 國語系）**：
  - **主表單欄位關卡可編輯設定（`editable_by`）與簽核卡片即時編輯**：於流程設計器主表單欄位新增 `editable_by`（預設 `僅發起人`、`全部皆可編輯` 或 `指定關卡` 複選 `INITIATOR` / `STEP:k`）；發起畫面與外部 `/api-spec` 僅顯示發起人可填欄位；文件右側簽核卡片自動預填顯示該關卡可編輯的 `editable_route_fields`（遇 `GRID` 欄位提供一鍵 **「放大編輯表格」** Modal），僅在非駁回／非退回送出時針對當關可編輯之必填欄位檢核防呆，並由後端嚴格白名單合併寫入 `T_ROUTE.RTE_FORMDATA_C`（保留未改動欄位、過濾竄改欄位），供後續條件路由即時讀取最新值。
  - **嚴格機密可見性控制（`visible_to`）涵蓋 API 與 PDF 匯出**：新增 `visible_to`（預設 `全部顯示`、`僅可編輯對象顯示（嚴格機密）` 或 `指定關卡`）；於 Java 後端對 `GET /api/route`、`GET /api/route/{id}/detail`、工作流程列表摘要 `summary_fields`、`GET /api/route/records` 及 PDF 匯出（含免登入 `shareToken` PDF）全面剔除無權檢視之欄位定義與值，僅 `ADMIN`、工作流程管理員與命中可見關卡之當事人可見。
  - **流程設計器版面精簡**：將較少使用的 **「外部 API 觸發」** 與 **「Webhook 主動回呼」** 設定區移至流程設計器最下方發起權限（ACL）面板之下並附上獨立儲存鈕，讓表單與關卡設計更聚焦。
- **首次系統初始化精靈（加密＋預設語系）與 16 國語系內建範例工作流程（`docs-core/src/main/resources/workflows/`、`BuiltInWorkflowTemplateLoader.java`、`ManualSeedService.java`、`AppResource.java`、`Navigation.js`、`TestInitialSetupResource.java`、16 國語系）**：
  - **3 個 16 國語系內建範例資料夾（共 48 支 JSON）**：將 3 支實用內建範例工作流程整理為獨立資料夾（`leave-request/`、`document-review/`、`internal-memo/`），各資料夾內建全部 16 國語系 JSON（缺檔自動回退 `en.json`），保留英文固定 `id`、`api_slug`、欄位 `key` 與群組代碼確保跨語系 API 相容；於 `document-review` 內建實用 **7 欄「修訂變更明細表（`revision_items`，選填 `GRID`）」** 涵蓋全 6 種 Grid 子欄型別並移除 `default-purchase-requisition`。
  - **強制首次初始化精靈（`POST /api/app/initial_setup`、`Navigation.js`）**：以單頁不可點背景／ESC 略過之初始化精靈取代原加密提示框，要求 `ADMIN` 首次登入時同時選擇 **「系統預設語系」**（支援即時預覽切換並自動對應寫入 ISO-639-3「新文件預設語言 `DEFAULT_LANGUAGE`」，如 `zh_TW → chi_tra`、`zh_CN → chi_sim`、`ja → jpn`、`vi → vie`）與 **「檔案儲存加密模式」**（不預選、須明確勾選）；一次原子鎖定加密、設定預設語言、播種內建外掛與手冊並匯入對應語系 3 支範例流程（自動保護已有單據之範本）；未完成前下次登入將再次強制跳出，老資料庫已鎖定加密者自動略過。
- **工作流程動態表單 `GRID` 明細表格元件（ERP 主從單身對接）、DB v65 長文字擴容、自動橫式 PDF 與內建採購請購範例流程（`dbupdate-065-0.sql`、`WorkflowFormUtil.java`、`Route*.java`、`RouteModel*.java`、`RouteStep*.java`、`WorkflowPdfExportService.java`、`ManualSeedService.java`、`WorkflowForm.js`、`SettingsWorkflowEdit.js`、`main.less`、`AI_INTEGRATION_SPEC.md`、`WORKFLOW_API_GUIDE*.md`、`TestWorkflowGridResource.java`、16 國語系）**：
  - **DB v65 `CLOB`/`TEXT` 欄位擴容與 Clob 安全讀取（`dbupdate-065-0.sql`）**：將 `RTE_FORMDATA_C`、`RTE_FORMFIELDS_C`、`RTP_FORMDATA_C`、`RTP_FORMFIELDS_C`、`RTM_FORMFIELDS_C` 升級為 H2 `clob`／PostgreSQL `text`（`form_data` 上限擴充至 1,000,000 字元、`form_fields` 擴充至 200,000 字元），所有原生 SQL 查詢全面改用 `WorkflowFormUtil.clobToString(...)` 安全轉換。
  - **第 12 種動態表單元件 `GRID` 與即時 `/api-spec`**：支援於流程設計器設定 1–20 個固定子欄（支援 `TEXT`、`TEXTAREA`、`NUMBER`、`DATE`、`SELECT`、`CHECKBOX` 六種型別）與 `max_rows`（預設 `200`、上限 `500`）；API 送單時自動靜默過濾 ERP 多傳之未知 key，流程列表摘要顯示 `共 N 筆` / `N rows`，`/api-spec` 與 OpenAPI 3.0.3 即時輸出 `columns`、範例列與 `array of object` Schema。
  - **雙主題凍結表頭捲動表格、防注入 CSV 匯出、自動橫式 PDF 與內建範例**：網頁編輯（增刪改列）與唯讀模式均具水平／垂直捲軸（`max-height: 360px`）、凍結表頭（`position: sticky`）與完整淺色／深色雙主題樣式；唯讀模式內建一鍵 **匯出 CSV**（UTF-8 BOM ＋ Excel 公式注入防呆）；匯出 PDF 偵測任一 `GRID` 超過 **6 欄** 即自動切換原生 **A4 橫式（`842 × 595 pt`）** 並跨頁重複表頭；冪等內建可編輯之 **`Purchase Requisition (ERP Grid)`（`default-purchase-requisition`）** 範例流程；同步修復 `zh_TW` `"no"`（`否`）翻譯鍵與流程設計器選取群組關卡之 `step.target` 存檔正規化。
- **工作流程 Webhook 主動回呼（結案／簽核進度推播）、SSRF 防護、集中式投遞紀錄分頁與 Java 21 內建驗簽接收器（`dbupdate-064-0.sql`、`ConfigType.java`、`RouteModel*.java`、`Route.java`、`RouteDao.java`、`WebhookDelivery.java`、`WebhookDeliveryDao.java`、`WebhookUrlValidator.java`、`WebhookDeliveryService.java`、`AppContext.java`、`WebhookResource.java`、`RouteModelResource.java`、`RouteResource.java`、`AppResource.java`、`settings.config.html`、`SettingsConfig.js`、`settings.workflow.edit.html`、`SettingsWorkflowEdit.js`、`workflow.html`、`Workflow.js`、`tools/workflow-api-client/`、`WORKFLOW_API_GUIDE.md`、`WORKFLOW_API_GUIDE.zh-TW.md`、`TestWebhookResource.java`、16 國語系）**：
  - **流程級 Webhook 設定與外部單號 `external_ref` 追蹤（DB v64）**：`T_ROUTE_MODEL` 新增 `webhook_url`、`webhook_secret`（不隨流程 JSON 匯出，匯入一律清空防誤打正式系統）、訂閱事件 `webhook_events`（預設 `ROUTE_COMPLETED`、`ROUTE_REJECTED`、`ROUTE_CANCELLED`，可加選 `STEP_PROGRESS`）與 `webhook_api_only` 開關（預設全部單據皆回呼，可改僅外部 API 發起才回呼）；`T_ROUTE` 新增 `RTE_EXTERNALREF_C` 與 `RTE_TRIGGERSOURCE_C`（`WEB`/`API`），外部觸發攜帶的 `external_ref` 於單筆明細與所有回呼中完整帶回。
  - **企業級 SSRF 防護、HMAC-SHA256 簽章與非同步指數退避重試（`WebhookUrlValidator`、`WebhookDeliveryService`）**：透過 DNS 解析全部 IP 永遠封鎖雲端 Metadata（`169.254.x.x`／Link-Local）、Multicast 與未指定位址，停用 HTTP 重導向（`Redirect.NEVER`），回應讀取上限 `2 KB` 防 OOM；預設允許企業內網 ERP、預設禁止 Loopback（可由管理員於 **設定 → 系統組態** 開啟 `POST /api/app/config_webhook`）；簽核／結案／駁回／取消後非同步推送完整快照 JSON 與 `X-FormosaBearV-Signature: sha256=<hex>`，失敗自動重試 3 次（10s → 60s → 300s）絕不阻塞簽核，並完整相容 H2（`Clob` 轉換）與 PostgreSQL（`DialectUtil`）。
  - **集中式「Webhook 投遞紀錄」分頁、測試發送與 Java 21 接收驗證器**：於工作流程中心新增管理員／流程管理員專屬 **「Webhook 投遞紀錄」** 分頁，對接後端真分頁 `GET /api/webhook/deliveries`（狀態／事件／分類／流程／關鍵字篩選＋Payload 展開＋一鍵重送 `POST /api/webhook/deliveries/{id}/retry`），於流程設計器提供即時 **「測試發送 Webhook」**（`POST /api/routemodel/{id}/webhook/test`）並完整保留既有文件 Webhook `/api/webhook`；同步升級 `FormosaBearWorkflowClient.java` 支援 `--external-ref` 與純 JDK 21 內建 `--webhook-receiver`（自動驗證 HMAC-SHA256 簽章），並更新 `AI_INTEGRATION_SPEC.md`、`README.md` 與雙語 `WORKFLOW_API_GUIDE`。
- **外部工作流程觸發 API、獨立個人 API Key、即時「API 整合」彈窗與獨立 Java 21 CLI/SDK 工具（`dbupdate-063-0.sql`、`ApiKey.java`、`ApiKeyDao.java`、`ApiKeyResource.java`、`UserPrincipal.java`、`TokenBasedSecurityFilter.java`、`BaseResource.java`、`UserResource.java`、`RouteModel*.java`、`RouteModelResource.java`、`RouteResource.java`、`SettingsSecurity.js`、`settings.security.html`、`SettingsUserEdit.js`、`settings.user.edit.html`、`settings.workflow.html`、`settings.workflow.edit.html`、`SettingsWorkflowEdit.js`、`settings.workflow.apiguide.html`、`tools/workflow-api-client/`、`WORKFLOW_API_GUIDE.md`、`WORKFLOW_API_GUIDE.zh-TW.md`、`TestApiKeyResource.java`、`TestWorkflowTriggerApiResource.java`、16 國語系）**：
  - **獨立個人 API Key 與安全隔離（DB v63，`T_API_KEY`，`GET/POST/DELETE /api/apikey`）**：新增 `fbv_<48-hex>` Bearer API 金鑰（資料庫僅存 SHA-256 雜湊、建立時一次性顯示明文、每人有效上限 20 把、選填到期日與節流記錄 `last_used_date`，支援於「設定 → 安全性」自行管理及管理員於「設定 → 使用者」檢視／強制撤銷）；以 API Key 認證時嚴格封鎖修改密碼、啟停 2FA、刪除帳號、變身及 API Key 管理（回 `403 ApiKeyActionForbidden`），且管理者變身期間亦封鎖 API Key 操作（回 `403 ImpersonationActionForbidden`）。
  - **工作流程外部 API 開關、穩定 `api_slug` 與即存即生效 `/api-spec`（`RTM_APIENABLED_B`、`RTM_APISLUG_C`）**：每支流程支援獨立 `api_enabled` 開關（預設 `false`）與唯一小寫識別代碼 `api_slug`（JSON 匯入自動重置為關閉並偵測衝突）；新增 `GET /api/routemodel?apiOnly=true[&initiator=]` 與動態 `GET /api/routemodel/{idOrSlug}/api-spec`（支援 `?format=openapi` 產出 OpenAPI 3.0.3 JSON），流程設計器儲存後立即更新免重啟。
  - **原子化外部觸發端點（`POST /api/route/trigger/{idOrSlug}`）**：同路徑支援純 `application/json`（可帶既有 `file_ids`）與單次 `multipart/form-data`（`payload` JSON ＋ 1～N 個實體附件），所有表單欄位、`require_files`、多部門（支援部門 UUID 或群組代碼 `name`）與目標帳號空間配額檢核皆於建文件／落盤前完成（失敗零孤兒檔案）；開放 `ADMIN` 與工作流程管理群組透過 `initiator_username` 代其他啟用非訪客帳號發起（動態主管、配額與「我發起的」歸屬被代發起人並完整寫入稽核紀錄）。
  - **即時「API 整合」彈窗與獨立 Java 21 工具／AI 規格書**：於工作流程管理與設計器新增 `API` 徽章與即時 **「API 整合」彈窗**（即時欄位表、本人／代發起與 JSON／Multipart 切換、一鍵複製 `cURL`／`Java`／`Python`／`JavaScript` 範例與 OpenAPI 3.0 下載，完整支援 16 國語系）；新增純 JDK 21 零第三方相依工具 `tools/workflow-api-client/FormosaBearWorkflowClient.java`（`--list-workflows`、`--inspect`、`--trigger`、`--records`、`--verify`）、可直接執行的多檔測試樣本 `tools/workflow-api-client/samples/`、專供 AI 自動生成工作流程 UI 的完整規格書 `tools/workflow-api-client/AI_INTEGRATION_SPEC.md`，並同步更新中英文 `WORKFLOW_API_GUIDE`。
- **五大高危清單分頁與即時搜尋擴展性升級（`AuditLogCriteria.java`、`AuditLogDao.java`、`AuditLogResource.java`、`TestAuditLogResource.java`、`AuditLog.js`、`directive.auditlog.html`、`DocumentDefault.js`、`document.default.html`、`DocumentViewActivity.js`、`document.view.activity.html`、`Trash.js`、`trash.html`、`SettingsShare.js`、`settings.share.html`、`SettingsMonitoring.js`、`settings.monitoring.html`、`Tag.js`、`tag.html`、`tag.admin.html`、16 國語系）**：
  - **稽核紀錄後端真分頁與操作類型篩選（`GET /api/auditlog`）**：新增 `limit`（預設 `20`、上限 `100`）、`offset` 與選填 `type`（`CREATE`/`UPDATE`/`DELETE`/`DOWNLOAD`/`RESTORE`，非法值回 `400 ValidationError`），打破既有寫死僅回傳最新 20 筆之限制；共用 `<audit-log>` 指令與兩處呼叫頁（文件首頁最新活動、文件活動分頁）同步升級為操作類型篩選＋後端真分頁。
  - **系統監控伺服器日誌後端真分頁與完整性掃描分頁（`SettingsMonitoring`）**：伺服器日誌完整對接 `GET /api/app/log` 之 `level`/`message`/`limit`/`offset`，新增等級篩選（全部／`INFO+`／`WARN+`／`ERROR+`）、關鍵字搜尋、`20/50/100` 筆切換與後端分頁；儲存完整性掃描 3 類結果表格同步加上 `360px` 獨立捲動與每頁 20 筆分頁，並維持「全選／全不選」作用於該分類全部項目。
  - **回收桶與已分享連結分頁升級（`Trash`、`SettingsShare`）**：回收桶雙頁籤新增獨立分頁＋`20/50/100` 筆切換與搜尋清除鈕；已分享連結修復原 `ng-if` 包住 `searchQuery` 造成的子作用域遮蔽問題（改為 `filters.searchQuery`），並為文件分享與工作流程 PDF 分享雙頁籤加上每頁 20 筆分頁。
  - **標籤樹側欄即時搜尋與捲動上限（`#/tag`、`#/tagadmin`）**：於標籤瀏覽與標籤管理樹上方新增標籤名稱／說明即時搜尋框（命中自動展開祖先路徑、附清除鈕與空結果提示）與 `68vh` 獨立捲動容器，完整保留既有拖曳排序、Focus 模式與文件懶載入機制。
- **帳號與群組「組織通訊錄」樹狀圖與「人員清單」雙分頁改版（`UserResource.java`、`UserGroup.js`、`usergroup.html`、16 國語系）**：
  - **組織通訊錄可展開成員樹與人員清單分頁（`#/user`）**：將「帳號與群組」左側面板整合為雙分頁（預設 **組織通訊錄**｜**人員清單**）；`GET /api/user/list` 以單次查詢同步回傳使用者直屬可見群組 `group_ids` 與組織群組 `org_group_ids`，讓「組織通訊錄」以可收合樹狀呈現組織架構（公司→處→部門→課）、功能／角色群組與未歸屬組織（預設全收合），展開群組即同時列出子群組與直屬成員（附人數徽章、職稱與懸停提示），並支援群組＋人員統一搜尋（自動展開命中分支）與全部展開／收合；「人員清單」保留扁平搜尋、條件式公司篩選與每頁 20 筆分頁，完整延續 `OrgScopeUtil` 跨公司隔離與配額隱私保護。
- **工作流程 JSON 單筆匯出／匯入與工作流程管理權限一覽／分頁（`RouteModelResource.java`、`SettingsWorkflow.js`、`settings.workflow.html`、`SettingsWorkflowEdit.js`、`settings.workflow.edit.html`、`TestRouteModelResource.java`、16 國語系）**：
  - **工作流程 JSON 單筆匯出與匯入預檢（`GET /api/routemodel/{id}/export`、`POST /api/routemodel/import/preview`）**：開放 `ADMIN` 與工作流程管理群組（`canManageWorkflows()`）一鍵匯出 `schema_version: 1` 完整流程 JSON（不含 ACL 發起權限，避免測試機權限誤帶入正式機），匯入一律建立為**新流程**（上限 `1 MB`、同名自動調整為 `... (Imported)` 不覆蓋原流程）；直接預填至流程設計器，若目標環境缺少靜態指定帳號或群組，即於頂部與對應關卡標紅提醒，並提供 **「新分頁新增帳號／群組（`target="_blank"`）」** 與 **「重新檢查對象」** 按鈕，補齊對象後免重傳 JSON、草稿不遺失即可存檔。
  - **工作流程管理清單權限膠囊、權限搜尋與分頁**：`GET /api/routemodel`（管理員／流程管理員視角）以單次批次 SQL 附帶每筆流程之 `READ` 發起權限（含多語系群組名與帳號顯示名），於清單每筆流程下方顯示精簡權限膠囊（超過 3 個以 `+N` 與懸停提示呈現，無開放顯示「僅管理者」），支援以權限群組／帳號名稱即時反查並新增每頁 20 筆分頁。
- **管理者變身特定帳號、多公司「帳號與群組」隔離與配額隱私、必填顯示名稱與純名稱 PDF、以及企業級 LDAP 強化（`dbupdate-060-0.sql`～`dbupdate-062-0.sql`、`AuthenticationToken.java`、`LdapConfig*.java`、`ConfigType.java`、`LdapAuthenticationHandler.java`、`OrgScopeUtil.java`、`WorkflowPdfExportService.java`、`UserResource.java`、`GroupResource.java`、`AppResource.java`、`index.html`、`Navigation.js`、`settings.user*.html`、`SettingsUser*.js`、`settings.account.html`、`settings.security.html`、`settings.ldap.html`、`SettingsLdap.js`、`usergroup.html`、`UserGroup.js`、`user.profile.html`、`TestUserResource.java`、`TestAppResource.java`、16 國語系）**：
  - **後端驗證式管理者變身（DB v60，`T_AUTHENTICATION_TOKEN.AUT_IMPERSONATORID_C`）**：新增 `POST /api/user/{username}/impersonate` 與 `POST /api/user/impersonate/revert`，嚴格限定非變身中之 `ADMIN` 僅可變身啟用中之一般非管理員帳號（禁自變、禁 `guest`、禁巢狀變身），簽發單次 Session 權杖並記錄 Audit Log；`GET /api/user` 回傳 `impersonating` / `impersonator`，前端於「設定 → 使用者」提供唯一變身入口、變身期間頂部顯示醒目橘黃橫幅與一鍵「變回原帳號」，且前後端同步封鎖修改密碼、啟用／停用 2FA 與刪除帳號（回 `403 ImpersonationActionForbidden`）。
  - **帳號顯示名稱必填、懸停提示與純名稱工作流程 PDF**：新增帳號（`PUT /api/user`、`settings.user.edit.html`）強制填寫顯示名稱（`1..100` 字元，LDAP 自動建帳無值時退回帳號）；全站介面統一優先顯示名稱並於滑鼠懸停顯示 `帳號 (名稱)`，且工作流程匯出 PDF 改為純顯示名稱（不印出帳號與職稱，僅未設名稱時退回帳號）。
  - **使用者管理升級與「帳號與群組」跨公司隔離／隱私保護（`OrgScopeUtil.java`）**：「設定 → 使用者」新增即時搜尋（名稱／帳號／Email／單位）、狀態頁籤（預設「啟用中」／「已停用」／「全部」與即時筆數）、停用刪除線＋紅色 `已停用` 標籤、每頁 20 筆分頁，以及僅於存在公司等級群組（`L4`）時顯示的階層式「公司／組織篩選下拉」與淡灰單位小字；「帳號與群組（`#/user`）」同步升級多語系組織樹、條件式公司篩選與分頁，並對一般帳號實施**同公司隔離**（跨公司檢視帳號／群組回 `403`）與**他人空間配額隱私遮蔽**（`can_view_storage` 僅本人或管理員可見）。
  - **企業級 LDAP／LLDAP／Windows Server 2025 AD 強化（DB v61、v62）**：啟用 LDAP 時強制檢核「預設姓名屬性（`default_name_attribute`）」必填，同時將「備援電子郵件（`default_email`）」改為選填（LDAP 帳號無 `mail` 時自動備援 `<username>@ldap.local`）；新增「略過 SSL/TLS 憑證驗證（信任自簽憑證，預設開啟）」開關（採用 `X509ExtendedTrustManager` 完整相容內網以 IP 連線之自簽 LDAPS／STARTTLS）；新增 **LLDAP（`kafeiou.pw`）** 與 **Windows AD 2025（`LDAPS 636`）** 一鍵套用範例按鈕並精簡過濾條件標籤與 placeholder；明確請求 LDAP Operational 屬性（`["*", groupAttr]`）、支援多值 `memberOf` 自動解析 DN 之 `CN=`，並提供每台伺服器獨立的 **群組同步模式（`FIRST_LOGIN`／`ADD_ONLY`／`FULL_SYNC`）**（僅對應本系統已存在同名群組，且 `FULL_SYNC` 自動保護 `administrators` 及所有 `org_level=0` 功能角色群組）。
- **工作流程條件路由（換人／略過）、多選人員部門元件 (`TARGET_PICKER`) 與平行／動態串簽會簽引擎（`dbupdate-059-0.sql`、`WorkflowRoutingRuleEvaluator.java`、`WorkflowFormUtil.java`、`RouteStep*.java`、`RouteDao.java`、`RoutingUtil.java`、`WorkflowPdfExportService.java`、`ManualSeedService.java`、`RouteModelResource.java`、`RouteResource.java`、`DocumentResource.java`、`FileResource.java`、`WorkflowForm.js`、`SettingsWorkflowEdit.js`、`settings.workflow.edit.html`、`DocumentView.js`、`document.view.html`、`DocumentViewWorkflow.js`、`document.view.workflow.html`、`app.js`、`TestWorkflowRoutingRuleEvaluator.java`、`TestRouteResource.java`、16 國語系）**：
  - **條件路由引擎（`step_condition` 條件略過 ＋ `target_rules` 條件換人）**：每個關卡新增折疊式條件規則設計器，支援 **AND／OR 多條件組合**（`EQ`、`NEQ`、`GT`、`GTE`、`LT`、`LTE`、`CONTAINS`、`NOT_CONTAINS`、`IS_EMPTY`、`IS_NOT_EMPTY`，並對 `DATE_RANGE`/`DATETIME_RANGE` 自動計算天數）；條件不符時自動標記 `SKIPPED`（`AUTO_SKIPPED_CONDITION`，附全關卡不符 `400 NoExecutableSteps` 防呆），條件換人由上而下首條命中覆蓋簽核對象；規則快照存於 `T_ROUTE_STEP.RTP_ROUTINGRULES_C`，推進至後續關卡時合併起始表單與已完成前關步驟表單動態重算。
  - **多選元件 (`TARGET_PICKER`) 與平行／動態串簽會簽（`RTP_PARALLELGROUP_C`、`RTP_PARALLELMODE_C`）**：表單新增第 11 種元件 **`TARGET_PICKER`**（多選人員與部門群組，上限 30 個、排除 `guest`），關卡新增 **`FORM_TARGETS`** 模式，部門展開僅支援 **送部門主管 (`GROUP_MANAGER`)** 與 **送群組任一人 (`GROUP`)** 並自動去重防爆量；每關可切換 **平行會簽 (`PARALLEL`，預設，支援 `ALL` 全部同意或 `ANY` 任一同意自動 `AUTO_SKIPPED_PARALLEL_ANY` 略過同批)** 或 **動態串簽 (`SEQUENTIAL`)**，任一人駁回／退回即時將同批未簽標記 `CANCELLED` 杜絕孤兒待辦；支援 `route_steps` 平行切換與管理者指定 `stepId` 代簽，並冪等內建 **「內部聯絡單（`default-internal-memo`）」** 示範範本（`common` 群組可發起）。
- **工作流程管理移至工作流程中心、管理者代簽關卡與工作流程 PDF 分享一覽表（`DocumentDao.java`、`RouteDao.java`、`DocumentResource.java`、`FileResource.java`、`RouteResource.java`、`app.js`、`index.html`、`workflow.html`、`Workflow.js`、`settings.html`、`settings.workflow.html`、`SettingsWorkflow.js`、`SettingsWorkflowEdit.js`、`document.view.html`、`DocumentView.js`、`WorkflowForm.js`、`settings.share.html`、`SettingsShare.js`、`TestRouteResource.java`、16 國語系）**：
  - **工作流程管理獨立分頁（`#/workflow/manage`）**：將「設置 → 工作流程」移至上方「工作流程」頁面的「全部流程 (管理員)」旁作為全寬分頁（左 3／右 9 寬版配置），移除設定左側舊項目並保留 `#/settings/workflow*` 自動導轉以維持舊連結相容。
  - **管理者代簽關卡（`is_proxy`、`400 ProxyCommentRequired`）**：開放 `ADMIN` 與工作流程管理群組（`canManageWorkflows()`）可直接代簽任何進行中關卡（包含 `待指派 UNASSIGNED` 關卡）並於 `allow_upload` 關卡代上傳附件；強制填寫代簽原因並於簽核歷程與匯出 PDF 自動標註 `[Proxy: 原簽核對象]`，代簽時不觸發後續關卡之「同人自動略過」防誤略過；文件右側簽核卡新增黃色「管理者代簽模式」警示，並於「全部流程 (管理員)」進行中項目提供「檢視／代簽」快捷鈕。
  - **工作流程 PDF 分享一覽表（`GET /api/route/share/list`）**：將「設置 → 已分享連結」升級為雙頁籤（**文件分享連結**｜**工作流程 PDF 分享**），附即時筆數徽章、關鍵字搜尋、我的／全部切換（管理員與工作流程管理員）、一鍵複製連結、新分頁開啟 PDF 與即時撤銷功能。
- **多層級組織架構（L0～L4）、個人職稱與 1～10 職等、群組多語系顯示名稱、可自訂層級／職等標籤與進階動態簽核路由（`dbupdate-058-0.sql`、`ConfigType.java`、`Group*.java`、`User*.java`、`Route*.java`、`RouteModelDao.java`、`RoutingUtil.java`、`WorkflowPdfExportService.java`、`GroupResource.java`、`UserResource.java`、`AclResource.java`、`AppResource.java`、`RouteModelResource.java`、`RouteResource.java`、`app.js`、`Acl.js`、`UserTargetPicker.js`、`settings.group*.html`、`SettingsGroupEdit.js`、`settings.user.edit.html`、`SettingsUserEdit.js`、`settings.config.html`、`SettingsConfig.js`、`settings.workflow.edit.html`、`SettingsWorkflowEdit.js`、`document.view.workflow.html`、`Workflow.js`、`WORKFLOW_API_GUIDE.md`、`WORKFLOW_API_GUIDE.zh-TW.md`、`docs-manuals/` 16 國 PDF 手冊、`TestGroupResource.java`、`TestRouteResource.java`、16 國語系）**：
  - **群組組織層級（DB v58，`GRP_ORGLEVEL_N`）與嚴格階層防呆**：將群組升級為 5 層級（`0` 功能／角色群組供權限與 ACL 使用；`1` 課／組、`2` 部／部門、`3` 處／事業部、`4` 公司／總部），既有 `is_department=true` 群組（如 `HR`）無縫升級為 `org_level=2`，內建 `DCC` 預設改為 `org_level=0`（功能／角色群組）以避免兼任文管人員被誤判為多部門，並同步維護 `is_department`；實作嚴格父子層級防護（`400 InvalidOrgHierarchy`：`L4` 禁設父群組、`parent.org_level > child.org_level`、禁止降級至 `<= 子群組層級`）。
  - **群組多語系顯示名稱（`GRP_DISPLAYNAMES_C`）**：新增選填多語系 JSON 名稱（內建 `HR`、`DCC`、`common` 預填 16 國名稱），`GRP_NAME_C` 維持穩定系統代碼；全站介面、選擇器、工作流程與匯出 PDF 依語系自動顯示（未設退回代碼），`/api/acl/target/search` 支援跨語系搜尋。
  - **個人職稱與 1～10 職等（`USE_JOBTITLE_C`、`USE_JOBRANK_N`）**：使用者管理新增選填「職稱（最長 100 字）」與「1～10 職等（越界回 `400 ValidationError`）」，於人員選擇器、帳號檢視與匯出 PDF 完整顯示。
  - **可自訂多語系層級、職等與預設職稱（`ConfigType.ORG_LEVELS`、`ConfigType.JOB_RANKS`、`ConfigType.JOB_RANK_TITLES`）**：新增管理者專屬 `GET/POST /api/app/config_org_labels`（同步由 `GET /api/app` 回傳）與「設定 → 系統組態」雙頁籤彈窗，可逐語系覆寫 L1～L4 名稱、1～10 職等名稱與各職等預設職稱（使用者編輯切換職等時自動帶入且不覆蓋已客製職稱）並支援一鍵還原 16 國預設。
  - **工作流程中心分頁升級、分類篩選修復、群組雙分區組織樹與視覺優化（`workflow.html`、`Workflow.js`、`settings.group.html`、`SettingsGroup.js`、`SettingsGroupEdit.js`、`app.js`、`main.less`）**：將工作流程中心升級為上下雙向分頁條（含每頁 `20/50/100/200` 筆切換、智慧頁碼與快速跳頁框）；修復分類下拉選單因 AngularJS `ng-if` 子作用域未生效之問題（改繫結 `filters.category`）、修復「我審查過的」頁籤圖示（`fa-check-circle`）並提升深色模式分頁計數對比度；將「設定 → 群組管理」改版為左 5／右 7 雙分區可收合組織架構樹（上方「組織架構」呈現 `L4→L3→L2→L1` 與掛載於部門下之 `L0` 角色、下方「功能／角色群組」呈現獨立 `L0` 群組），預設全部收合，支援跨語系即時搜尋、全部展開／收合與 `L2–L4` 節點快捷 `+` 新增下屬單位。
  - **進階動態簽核對象與智慧底層單位去重（`RTE_IDDEPTGROUP_C`）**：流程設計器新增 **`ORG_MANAGER`（L1～L4，向下相容 `DEPARTMENT_MANAGER` → `L2`）**、**`RANK_MANAGER`（1～10 職等）** 與 **`GROUP_MANAGER`（指定群組主管，支援父層遞補與刪除保護 `400 GroupUsedInRouteModel`）**；動態主管關卡新增選填 **`skip_if_unassigned`（找不到符合條件主管時自動略過）**，於不對稱組織分支缺少該層級時自動標記 `SKIPPED`（`AUTO_SKIPPED_NO_TARGET`）並推進下一關（附全關卡皆略過防呆，強制保留最後一關為 `UNASSIGNED`）；新增智慧底層單位去重，若發起人同時隸屬子單位與上層單位，自動收斂保留最底層單位，不重複跳出部門選單。已通過 `TestAppResource`、`TestGroupResource`、`TestUserResource`、`TestAclResource`、`TestRouteModelResource` 與 `TestRouteResource` 全部 **43/43** 項測試。
- **工作流程關卡駁回退回指定關卡、簽核人轉派（個人／群組）、發起必含檔案與 `DCC` 部門、嚴格取消稽核、移除訪客存取與可搜尋管理群組選擇器（`dbupdate-057-0.sql`、`RouteModel*.java`、`Route*.java`、`RouteStep*.java`、`ManualSeedService.java`、`RouteModelResource.java`、`RouteResource.java`、`AppResource.java`、`UserResource.java`、`AclResource.java`、`settings.config.html`、`SettingsConfig.js`、`login.html`、`settings.workflow.edit.html`、`SettingsWorkflowEdit.js`、`document.view.html`、`DocumentView.js`、`document.view.workflow.html`、`DocumentViewWorkflow.js`、`Workflow.js`、`WorkflowForm.js`、`main.less`、`docs-manuals/` 16 國 PDF 手冊、`TestAppResource.java`、`TestGroupResource.java`、`TestRouteModelResource.java`、`TestRouteResource.java`、16 國語系）**：
  - **關卡「允許駁回」與動態選擇退回指定關卡（DB v57，`RTP_ALLOWREJECT_B`）**：僅 `APPROVE` 關卡可切換 `allow_reject`（預設開啟；`VALIDATE` 固定關閉）；點擊「駁回」一律彈出確認視窗且強制填寫駁回原因（空白回 `400 ValidationError`），可動態選擇 **直接退件終止整筆流程** 或 **退回當前輪次前面已走過的指定關卡**（`returnToStepId`，禁退對象為本人的 `USER` 關卡回 `400 ReturnToSelfNotAllowed`，`GROUP` 關卡允許退回），完整保留歷次簽核／駁回稽核紀錄，重簽全數核准後正確結案為 `COMPLETED`。
  - **關卡「允許簽核人轉派（個人或群組）」（`RTP_ALLOWREASSIGN_B`）**：開啟後，該關卡當下的待簽核人（個人或目標群組成員）可透過 `<user-target-picker allow-groups="true">` 將待辦轉派給其他啟用中的 **人員或群組**（須填寫必填原因，支援連續轉派並完整留痕）；管理者與工作流程管理群組既有特權不受限制。
  - **發起必含檔案（`RTM_REQUIREFILES_B`）、內建 `DCC` 部門與升級 `Document review`**：新增流程層級 `require_files` 防呆（0 檔發起回 `400 RouteFilesRequired`）；保留 `HR` 部門與請假單，冪等新增 **`DCC`（Document Control Center）** 部門群組，並將內建 `default-document-review` 升級為必含檔案、分類 `DCC`、表單含 `Document Type`（`ISO9001` / `ISO13485`）與 3 關動態簽核（直屬主管 → 部門主管［同人自動略過］→ `DCC` 核准）。
  - **嚴格取消權限與必填原因稽核（`RTE_IDCREATOR_C`、`RTE_CANCELREASON_C`、`RTE_CANCELUSER_C`）**：`DELETE /api/route` 限縮為僅限 **發起人本人**、`ADMIN` 與工作流程管理群組可執行（其餘具文件 `WRITE` 權限者不可取消），且強制填寫取消原因留存稽核。
  - **永久停用訪客（`guest`）與 `common` 群組預設流程權限**：後端全面封鎖 `guest` 登入與 `/api/app/guest_login`（回 `403`）、`/api/acl/target/search`、`/api/user/list` 與 `PUT /api/acl` 全面排除 `guest` 並清除舊 `guest` ACL；前端移除系統設定「訪客存取」區塊與登入頁訪客按鈕；內建 `default-leave-request` 與 `default-document-review` 改由 `common` 群組具備 `READ`（可發起）權限。
  - **工作流程管理群組改版為可搜尋標籤選擇器**：於「設定 → 系統設定」以可移除膠囊標籤＋可搜尋下拉清單（前 25 筆命中，支援淺／深色模式）取代平鋪核取方塊。已通過 `TestAppResource`、`TestGroupResource`、`TestRouteModelResource` 與 `TestRouteResource` 全部 **31/31** 項測試。
- **組織部門與部門主管動態簽核、統一待指派巡檢、同人自動略過、管理者取消流程與多語系手冊升級（`dbupdate-056-0.sql`、`Group*.java`、`Route*.java`、`RouteStep*.java`、`RouteStepTransition.java`、`RoutingUtil.java`、`WorkflowPdfExportService.java`、`GroupResource.java`、`UserResource.java`、`RouteModelResource.java`、`RouteResource.java`、`settings.group*.html`、`SettingsGroupEdit.js`、`settings.workflow.edit.html`、`SettingsWorkflowEdit.js`、`AclEdit.js`、`directive.acledit.html`、`Navigation.js`、`index.html`、`Workflow.js`、`workflow.html`、`DocumentViewWorkflow.js`、`document.view.workflow.html`、`document.view.html`、`main.less`、`WORKFLOW_API_GUIDE.md`、`WORKFLOW_API_GUIDE.zh-TW.md`、`docs-manuals/` 16 國 PDF 手冊、`TestRouteResource.java`、`TestGroupResource.java`、16 國語系）**：
  - **公司部門群組屬性與預設 `HR` 部門（DB v56）**：`T_GROUP` 新增 `GRP_ISDEPARTMENT_B` 與 `GRP_IDMANAGER_C`（部門主管不強制為群組成員，以 `<user-target-picker>` 選取）；新增父群組環狀階層防護（`400 GroupCycleNotAllowed`），並將群組名稱前端最小長度放寬為 1 字元以完整支援 `HR`/`IT`/`RD` 等 2 字元部門代碼；冪等建立預設 `HR` 部門群組，並將內建 `default-leave-request` 升級為 4 關示範流程（代理人確認 → 直屬主管審核 → 部門主管審核［同人自動略過］→ `HR` 確認）。
  - **一人多部門選擇（方案 C）、沿部門樹往上找主管與統一 `UNASSIGNED` 待指派機制**：`GET /api/user` 回傳使用者直接加入（`recursive=false`）之啟用部門清單；發起含 `DEPARTMENT_MANAGER` 流程時，`N=1` 無感自動帶入、`N>=2` 顯示必填「申請部門」下拉選單並快照於 `T_ROUTE.RTE_DEPTNAME_C`、`N=0` 或一路往上找不到非本人之有效主管（與 `DIRECT_MANAGER` 一致化）皆放行發起並標記為 **`UNASSIGNED`（⚠ 待指派）**（不發 ACL、不寄信，全站與 PDF 完整翻譯）；`GET /api/route/summary` 為管理者與工作流程管理群組併計 `unassigned_count` 至頂部導覽列紅點，並於工作流程中心「全部流程」提供橘色徽章與「僅看待指派」篩選（待我審查為 0 且有待指派時自動切換）。
  - **同人自動略過（`RTP_SKIPIFSAME_B`、`RouteStepTransition.SKIPPED`）**：非第 1 關可勾選「若與前一關同人則自動略過」，於前一關核准／驗證通過當下動態比對實際簽核人與下一關目標使用者，符合即自動標記為 **`SKIPPED`** 並完整保留於詳情、文件卡片與匯出 PDF。
  - **管理者取消流程、介面優化、Bug 修復與 16 國手冊更新**：開放 `ADMIN` 與工作流程管理群組於工作流程詳情彈窗及文件頁取消任一進行中流程；將「更改簽核人員」改為醒目有框文字按鈕（未結案且未簽核關卡可重複改派）；放大 PDF（`11pt`/`9.5pt`）與網頁（`15px`/`13.5px`）檔頭／檔尾字體；流程設計器儲存後停留原頁並顯示「✓ 已儲存」；唯讀文件（如系統手冊）隱藏發起表單並顯示唯讀提示；簡化流程模型權限編輯器（`read-only-mode="true"`）隱藏易混淆之修改選項；修復 `DocumentViewWorkflow` 簽核後即時同步、`RouteModelResource` 步驟白名單、深色模式對比度及 `RoutingUtil` 刪除帳號／群組遇動態對象噴 HTTP 500 之問題；補齊離職權限移轉（`POST /api/user/{username}/transfer`）後接任者可於「我發起的」檢視繼承之 0 檔流程並管理已結案單據 PDF 分享開關；更新雙語 `WORKFLOW_API_GUIDE` 與全部 16 國使用手冊 PDF（新增第 8 章工作流程與權限說明）。已通過 `TestRouteResource`、`TestRouteModelResource`、`TestAppResource` 與 `TestGroupResource` 全部 **30/30** 項測試。
- **工作流程免登入 PDF 分享連結、檔頭／檔尾與 PDF 每頁頁首頁尾、委派工作流程管理群組與進行中當前關卡醒目標示（`dbupdate-055-0.sql`、`ConfigType.java`、`RouteModel*.java`、`Route*.java`、`WorkflowPdfExportService.java`、`BaseResource.java`、`UserResource.java`、`AppResource.java`、`AclResource.java`、`RouteModelResource.java`、`RouteResource.java`、`settings.html`、`settings.config.html`、`SettingsConfig.js`、`settings.workflow.edit.html`、`SettingsWorkflowEdit.js`、`Workflow.js`、`workflow.html`、`DocumentViewWorkflow.js`、`document.view.workflow.html`、`main.less`、`WORKFLOW_API_GUIDE.md`、`WORKFLOW_API_GUIDE.zh-TW.md`、`TestRouteResource.java`、16 國語系）**：
  - **逐筆結案簽單免登入 PDF 專屬分享連結（DB v55，`RTE_SHARETOKEN_C`）**：新增 `POST /api/route/{routeId}/share`（`enabled=true|false`），僅限發起人、`ADMIN` 或工作流程管理群組成員於流程**已結案**（`COMPLETED`/`REJECTED`/`CANCELLED`；進行中回傳 `400 RouteNotFinished`）後切換；開啟即產生 32 碼隨機 hex token，外部可免登入存取 `GET /api/route/export?shareToken=<token>` 直接於瀏覽器內嵌預覽（`inline`）PDF，關閉則立即失效（`404`）；於流程明細視窗與文件流程卡片提供分享開關、唯讀連結框與一鍵複製按鈕。
  - **工作流程模型檔頭與檔尾及 PDF 每頁重複頁首／頁尾與頁碼（`RTM_HEADER_C`/`RTM_FOOTER_C` → `RTE_HEADER_C`/`RTE_FOOTER_C`）**：支援各最多 500 字多行純文字，啟動時自動快照至該輪不隨後續模型異動；同步顯示於發起表單、詳情視窗與文件卡片頂部／底部，並透過 OpenPDF `HeaderFooterPageEvent` 於每頁上方置中列印檔頭＋分隔線、每頁下方靠左列印檔尾＋分隔線＋右側 `目前頁 / 總頁數` 頁碼（完整支援 CJK 字型）。
  - **系統級委派「工作流程管理群組」（`ConfigType.WORKFLOW_MANAGER_GROUPS`）**：新增管理者專屬 `GET/POST /api/app/config_workflow_managers` 與「設定 → 系統設定」群組複選設定；成員（含巢狀子群組）自動取得 `GET /api/user` 之 `can_manage_workflows: true`，可進入「設定 → 工作流程」管理模型與模型權限（ACL）、檢視工作流程中心「全部流程（`scope=all`）」、查閱任意流程明細／PDF、開關已結案分享連結及改派未完成關卡簽核對象（`POST /api/route/step/{stepId}/reassign`），同時不開放其他系統管理設定。
  - **進行中流程「目前關卡」醒目標示**：`GET /api/route/list` 補上 `current_step_target`（目前待簽人員／群組），工作流程中心所有分頁統一顯示「關卡」欄並對未結案／未取消（`PENDING`）流程以高亮膠囊顯示 **`▶ 關卡名稱 (待簽對象)`**；流程詳情視窗與文件頁卡片（含折疊標題列）精準高亮第一個未結束關卡整列並附 `目前關卡` 標籤（完整支援亮／深色模式）。已通過 `TestRouteResource`、`TestRouteModelResource` 與 `TestAppResource` 全部 **26/26** 項測試。
- **企業級工作流程全面升級：動態表單元件、直屬主管與動態簽核對象、輕量分類與兩步驟目錄選擇器、管理者改派留痕、可搜尋人員選擇器、清單重點摘要與外部整合 API（`dbupdate-050-0.sql`～`dbupdate-054-0.sql`、`WorkflowFormUtil.java`、`RouteModel*.java`、`Route*.java`、`RouteStep*.java`、`User*.java`、`AclResource.java`、`TokenBasedSecurityFilter.java`、`WorkflowPdfExportService.java`、`WorkflowForm.js`、`WorkflowPicker.js`、`UserTargetPicker.js`、`Workflow.js`、`workflow.html`、`DocumentView*.js`、`document.view.workflow.html`、`SettingsWorkflow*.js`、`SettingsUserEdit.js`、`settings.user.edit.html`、`Login.js`、`Navigation.js`、`DocumentDefault.js`、`main.less`、`WORKFLOW_API_GUIDE.md`、`WORKFLOW_API_GUIDE.zh-TW.md`、`TestRouteResource.java`、`TestRouteModelResource.java`、16 國語系）**：
  - **動態工作流程表單元件與內建請假單範例（DB v50、v54）**：支援 10 種發起與各關卡表單元件（單行／多行文字、數字含單位與上下限、日期、起訖日期、起訖日期時間［拆分為原生日期＋30 分鐘時間下拉確保選完立即收合］、單選下拉、多選核取、單一核取、人員選擇器），啟動時完整快照結構與資料於 `T_ROUTE` / `T_ROUTE_STEP`；具發起表單元件時「說明」改為選填、退件（`REJECTED`）永不被關卡必填阻擋、開啟具進行中流程之文件自動切換至「工作流程」分頁、完整輸出至簽核 PDF，並內建全體員工可見之英文請假範例 `Leave Request`（`default-leave-request`，分類 `HR`，預設勾選假別與起訖時間顯示於清單摘要）。
  - **使用者直屬主管與動態關卡對象（DB v51）**：`T_USER` 新增 `USE_IDMANAGER_C`，管理員設定直屬主管時嚴格阻擋自指與多層循環（`A → B → A` 回傳 `400`），個人帳戶頁唯讀顯示；流程設計器支援「發起人直屬主管（`DIRECT_MANAGER`，未設／停用回 `400 ManagerNotConfigured`）」與「發起表單人員欄位（`FORM_USER`，禁止指派自己回 `400 SelfAssignmentNotAllowed`）」，並將 `default-leave-request` 升級為 3 關示範流程（代理人確認 → 直屬主管審批［可上傳附件］→ 人資確認）。
  - **輕量流程分類與兩步驟左右兩欄選擇器（DB v52）**：`T_ROUTE_MODEL` 新增 `RTM_CATEGORY_C`（上限 100 字元，後台 `<datalist>` 自動補齊隨打即用，並於設定清單、工作流程中心與 `/api/route/records` 支援分類與 `__uncategorized__` 篩選）；以共用 `<workflow-picker>` 取代平面下拉，採用單一畫面兩步驟（Step 1：頂部跨分類即時搜尋＋左側分類目錄與 `localStorage` 星號常用／最近 5 筆，絕不一次倒出數百筆流程；Step 2：精簡標題列＋固定頁首頁尾與內部捲動＋110px 緊湊說明框）。
  - **管理者更改進行中關卡簽核對象與強制稽核留痕（DB v53）**：新增 `POST /api/route/step/{stepId}/reassign`（限 `ADMIN`、僅限未完成關卡、改派原因必填 1～500 字元、鎖定已完成／取消關卡回 `400 StepAlreadyCompleted`、禁止同對象回 `400 SameTargetNotAllowed`、自動補發新對象文件 `READ` 權限、若為目前關卡立即通知並即時轉移待審計數），改派歷程以 JSON 陣列累加儲存於 `T_ROUTE_STEP.RTP_REASSIGNLOG_C`，於工作流程明細彈窗、文件工作流程分頁與匯出 PDF 完整呈現。
  - **全站共用可搜尋人員／群組選擇器與重點欄位摘要**：`GET /api/acl/target/search` 支援 Email 搜尋並以單次批次 SQL 附帶 `email` 與排除 `common` 後之部門群組；新增 `<user-target-picker>`（每次渲染前 25 筆命中項目，新增／異動帳號或群組自動清快取）統一套用於表單 `USER_PICKER`、管理者變更簽核對象與直屬主管（排除本人）；發起表單元件新增「顯示於清單摘要（`show_in_summary`）」，於工作流程中心與文件工作流程折疊卡片標題列直接顯示最多 4 項重點摘要膠囊。
  - **外部整合 API 與雙語說明文件**：`TokenBasedSecurityFilter` 支援標準 `Authorization: Bearer <TOKEN>`；新增結構化查詢 API `GET /api/route/records`（支援 `routeModelId`、`category`、`status`、`dateFrom`/`dateTo`、`q`、`fieldKey`+`fieldValue`）與依帳號／Email 查詢待處理數 API `GET /api/route/pending_count`，完整收錄於雙語 `WORKFLOW_API_GUIDE.md` / `WORKFLOW_API_GUIDE.zh-TW.md`。
  - **16 國錯誤翻譯、深色模式全面補強與首次登入體驗優化**：新增 `WorkflowFormService.translateError` 將全部工作流程後端錯誤翻譯為 16 國語系；全面補齊深色模式樣式（`color-scheme: dark` 修正原生月曆黑壓壓問題、`<workflow-picker>` / `<user-target-picker>`、首次導覽 `.onboarding-popover`、Bootstrap 表格狀態列 `tr.success`/`tr.danger`/`tr.warning`/`tr.info` 與全站 `.alert-*`）；新增使用者密碼欄改用 `autocomplete="new-password"` 防止瀏覽器誤填；首次登入自動導向「文件搜尋」完成導覽，並將管理者一次性檔案加密彈窗與首次導覽依序錯開不重疊。已通過 `TestRouteResource`、`TestRouteModelResource` 與 `TestAppResource` 全部 **25/25** 項測試。
- **直接發起工作流程、關卡範圍內上傳檔案、必填富文本發起說明與介面優化（`dbupdate-049-0.sql`、`Document.java`、`DocumentDao.java`、`Route.java`、`RouteDto.java`、`RouteDao.java`、`RouteStep.java`、`RouteStepDto.java`、`RouteStepDao.java`、`LuceneIndexingHandler.java`、`TagDao.java`、`RouteModelResource.java`、`RouteResource.java`、`FileResource.java`、`WorkflowPdfExportService.java`、`SettingsWorkflowEdit.js`、`settings.workflow.edit.html`、`Workflow.js`、`workflow.html`、`DocumentView.js`、`document.view.html`、`DocumentViewContent.js`、`DocumentViewWorkflow.js`、`document.view.workflow.html`、`Tag.js`、`TestRouteResource.java`、16 國語系）**：
  - 新增**直接發起工作流程**（`POST /api/route/quick_start`）與工作流程中心 **「+ 發起工作流程」** 彈窗：預設 0 檔即可直接發起（選擇流程模型、填寫主旨、必填 `<pell-editor>` 富文本說明、選填附件，以及須先上傳檔案才解鎖的選填分類標籤＋`i` 提示）；0 檔直接發起之容器標記為 `DOC_WORKFLOWONLY_B = true`（DB 版本升至 `49`），於未上傳檔案前完全不干擾「文件庫」與「標籤文件管理／未貼標籤區」，待任一關卡或發起時上傳檔案即自動轉為正式文件顯示。
  - 新增**關卡層級上傳權限與強制上傳檢核**（`T_ROUTE_STEP` 新增 `RTP_ALLOWUPLOAD_B` / `RTP_REQUIREUPLOAD_B` 並於啟動流程時快照）：流程範本編輯器可為各關卡設定「允許本關卡對象上傳檔案」與「必須至少有 1 份檔案才能送出核准／驗證」；進行中 `allow_upload` 關卡之僅具 `READ` 權限審核者可透過文件右側簽核面板內嵌「上傳檔案」按鈕呼叫 `PUT /api/file` 補件／更新版本，同時嚴格維持 `DELETE /api/file/{id}` 需 `WRITE` 權限且關卡結束立即收回上傳權限；`require_upload` 於 0 檔時阻擋核准／驗證（`400 UploadRequired`）但永不阻擋退件（`REJECTED`）。
  - 強制**發起／開始工作流程必填富文本「說明」**（`T_ROUTE.RTE_DESCRIPTION_C`，`POST /api/route/start` 與 `POST /api/route/quick_start` 前後端皆驗證去除 HTML 標籤後不可為空）：「工作流程中心發起彈窗」與「文件頁開始工作流程」均採用內建 `<pell-editor>` 編輯器，於明細彈窗、文件歷程卡片與**簽核流程 PDF 匯出**完整顯示（PDF 自動將 `<br>`/`<p>`/`<div>`/`<li>` 轉為正確換行與項目符號 `• `）。
  - 優化**工作流程與標籤管理體驗**：文件「工作流程」分頁多輪歷程改為**預設收合卡片**（點選標題列才展開），各輪卡片標題列新增單筆 **`PDF`** 匯出按鈕（右上方按鈕維持匯出整份文件全部輪次，工作流程中心每列匯出該筆單輪）；工作流程中心欄位重排為 **日期 → 工作流程 → 主旨/文件 → 目前關卡 → 發起人 → 狀態 → 操作**（16 國語系同步將「文件標題」改為「主旨/文件」）；修復標籤文件管理（`Tag.js`）「未貼標籤的文件」計數延遲 Bug，進入頁面即預載顯示 `(N)` 並於標籤異動時即時同步。已通過 `TestRouteResource`、`TestRouteModelResource` 與 `TestAppResource` 全部 19 項整合測試。
- **工作流程中心、流程範本版號、不可變簽核歷史區、簽核流程 PDF 匯出與 Email 通知開關（`dbupdate-048-0.sql`、`RouteModel.java`、`Route.java`、`RouteStepTransition.java`、`RouteDao.java`、`RouteResource.java`、`WorkflowPdfExportService.java`、`RoutingUtil.java`、`AppResource.java`、`Workflow.js`、`workflow.html`、`Navigation.js`、`DocumentViewWorkflow.js`、`index.html`、`settings.config.html`、16 國語系）**：
  - 新增**工作流程範本版號控管**（`RTM_VERSION_N` / `RTE_VERSION_N`，DB 版本升至 `48`）：每次修改流程範本自動遞增版號（`v1 → v2`），啟動流程時快照步驟與版號，確保進行中的流程不受後續範本修改影響。
  - 建立**不可變簽核歷史區**：取消進行中流程（支援選填取消原因）或於 `APPROVE` 關卡按下「駁回（`REJECTED`）」時，皆立即中止本輪並將後續未跑關卡標記為 `CANCELLED` 永久凍結進歷史區（不再軟刪除抹除紀錄與留言）；已結束／已取消輪次不可刪除重跑，文件可於補件後發起全新一輪（Round #2、#3…）。
  - 頂部導覽列新增**「工作流程」**入口（`#/workflow`）與即時**紅色待審數字徽章**（登入、審查／取消後立即刷新，並搭配每 60 秒背景輕量輪詢，`guest` 隱藏）；全新**工作流程中心**提供「待我審查」、「我發起的」、「我審查過的」（以工作流程輪次去重精簡呈現，不再展開冗長關卡列）及管理員專屬「全部流程」四大頁籤，支援**單日／日期區間查詢**與關鍵字篩選（`GET /api/route/summary`、`GET /api/route/list`）；點擊任一筆參與過的流程即可彈出**「簽核明細」**視窗（`GET /api/route/{routeId}/detail`，嚴格限制僅參與者／具權限者可查），完整檢視該輪所有他人簽核結果、時間與留言。
  - 新增**簽核流程 PDF 匯出**（`GET /api/route/export?documentId=...`，採用 OpenPDF ＋ 內建 `Noto Sans CJK TC` 字型，依使用者語系呈現）：頁首附上文件標題與目前附件檔名及版本標籤（`version_label`），依序完整印出歷次輪次（進行中／已完成／已駁回／已取消）、範本版號、每關簽核人、時間、結果與完整多行留言；文件「工作流程」分頁與工作流程中心皆可一鍵下載。
  - 於「設定 → 郵件伺服器（SMTP）」新增系統級**「啟用工作流程 Email 通知」開關**（`ConfigType.WORKFLOW_EMAIL_ENABLED`，**預設關閉**），徹底避免大量簽核造成信件轟炸；已通過 `TestRouteResource`、`TestRouteModelResource` 與 `TestAppResource` 全部 18 項整合測試。
- **將「垃圾桶」移入「設定 → 個人設定」（`index.html`、`settings.html`、`app.js`、`trash.html`）**：
  - 將使用頻率較低的「垃圾桶」由頂部導覽列移至 **「設定 → 個人設定」**（位於「共用」正下方，`#/settings/trash`），讓頂部導覽列更精簡以容納官方外掛入口；同步對齊設定頁原生標頭版面，並保留舊網址 `#/trash` 自動導向 `#/settings/trash`。
- **官方內建 OpenProject 例行任務排程與原生看板外掛（`openproject-scheduler` v1.0.7、`docs-plugins/openproject-scheduler/`、`OpenProjectPluginHandler.java`、`OpenProjectClient.java`、`PerennialCalendarGenerator.java`、`OpenProjectSchedulerService.java`、`PluginHandler.java`、`PluginResult.java`、`PluginResource.java`、`SettingsPlugins.js`、`index.html`、16 國語系與雙語說明文件）**：
  - 升級 **OpenProject 例行任務排程外掛** 至 **v1.0.7**：使用者端與管理員端執行專案封存／翻新期間，按鈕即時切換為「處理中...」並顯示置中半透明載入遮罩（旋轉 Spinner ＋ 請稍候提示，防止重複點擊），作業完成後自動關閉遮罩並隨即跳出結果視窗（同步更新 16 國語系）。
  - 升級 **OpenProject 例行任務排程外掛** 至 **v1.0.6**：使用者與管理員執行專案封存／翻新後，無論成功或失敗皆立即跳出視窗（`window.alert`）明確回報執行結果（封存專案名、翻新後新專案名、重建工作項目筆數或 16 國語系失敗原因），避免捲動頁面時漏看頂部提示。
  - 升級 **OpenProject 例行任務排程外掛** 至 **v1.0.5**：管理員後台「代使用者封存／翻新專案」新增 `GET admin_op_users`，改為直接列出 **OpenProject 所有非停用（非 `locked`）使用者**（即使尚未於 VBear-Docs 授權綁定亦可操作；若有綁定仍自動同步排程專案），並強化 `listUserPrivateProjectsByAdmin` 同時涵蓋 **OpenProject 群組（Group）成員**與 **OpenProject 系統管理員**權限。
  - 升級 **OpenProject 例行任務排程外掛** 至 **v1.0.4**：乾淨翻新改為**一律以 `copyWorkPackages: false`** 複製零殘留空白專案，勾選「保留原專案的工作項目清單」時改以逐筆重建非例行工作項目（自動略過舊年度 `YYYY-W/M/Q` 與 `Y{YYYY}` 例行任務，保留名稱、類型與父子階層，並加上 `?notify=false` 避免通知轟炸），透過 `POST /work_packages/form` 僅為必填欄位自動補齊預設值、確保所有選填下拉與自訂欄位 100% 清空並於前端顯示實際重建筆數；同步強制使用者端「**4. 專案封存與乾淨翻新**」須完成 OAuth2 登入才顯示專案並允許執行（未登入時清空選單與停用按鈕，後端回傳 `401`），管理員後台則維持免 OAuth2 登入。
  - 升級 **OpenProject 例行任務排程外掛** 至 **v1.0.3**，新增 **「專案封存與乾淨翻新」**（支援授權使用者操作自身私人專案，並支援管理員選擇任一已綁定使用者代為列出與操作其私人專案）：將原專案更名為 `archive_{當年度}_{原專案名稱}`（可自訂）且維持 `active = true` 方便隨時查閱歷史，可選擇是否透過 OpenProject 原生 `POST /api/v3/projects/{id}/copy`（含非同步 `JobStatus` 輪詢與失敗自動還原原名）複製出全新乾淨專案（保留成員權限、可選保留工作項目清單不含留言，清空所有附件／舊看板／查詢／Wiki／論壇），自動建立新年度看板與 `opened / closed` 檢視並無縫切換／移除排程目標。
  - 修復主系統頂部導覽列同時啟用多個官方外掛時所有外掛頁籤一起反藍的 Bug（`index.html` 移除衝突之 `ui-sref-active="{ active: 'plugin' }"`，改由 `$state.is('plugin', { id: p.id })` 精準比對）。
  - 升級 **OpenProject 例行任務排程外掛** 至 **v1.0.2**：為已選專案加上個別 `×` 移除與「清空已選專案」功能（後端支援 `explicit_clear` 真正清空，並自動標示 OpenProject 已刪除之無效專案為「已不存在」）；勾選／移除專案立即自動儲存並於按鈕旁清楚回報已儲存成功與生效專案名稱；按鈕精簡更名為「儲存」（同步 16 國語系）；移除「我的個人例行清單」與管理員額外新增／刪除範本表單（聚焦標準 W / M / Q / Y 四大週期）。
  - 完整實測驗證相容 **OpenProject 16.6.3**（API v3：`POST /api/v3/queries`、`POST /api/v3/grids`、`POST /api/v3/views/work_packages_table`、`GET /api/v3/views?pageSize=200`、`POST /api/v3/projects/{id}/work_packages`），並隨附雙語外掛說明文件（`README.md` / `README.zh-TW.md`），詳述 OAuth2 做法 A（推薦，Public + PKCE）與做法 B（Confidential + PKCE）設定注意事項，以及每位員工與主管共用單一私人專案之設計假設。
  - 擴充外掛平台核心：新增導覽列群組權限過濾（`PluginHandler.isVisibleTo`）、OAuth2 回呼 HTML 支援（`PluginResult.html`）以及停用徹底清空強化警告機制（`purge_on_disable: true` 搭配 16 國主語系紅色警告彈窗）。
  - 實作 **OpenProject 例行任務排程外掛（`v1.0.1`）**：最高管理員設定 OpenProject 網址、AES-256-GCM 加密儲存之 Admin API Token 與 OAuth2 Client（內建阻擋瀏覽器密碼自動填入防呆與即時已設定狀態徽章），透過單一授權群組 `OpenProjectUsers` 批次授權並依相同帳號（不分大小寫）自動預先綁定 OpenProject User ID；支援**群組共用範本**（預設自動套用，員工可個別取消）與**個人例行清單**並存。
  - 已授權員工透過 **OAuth2 Authorization Code + PKCE (S256)** 登入 OpenProject 挑選個人參與之私人專案（具備清楚的三態 OAuth2 登入／排程狀態徽章，未手動勾選則自動挑選最近建立的私人專案；點擊預覽或立即刷入前自動儲存未存檔之專案與範本勾選）。
  - 嚴格遵守 **「先建看板 → 再刷任務」**：每次執行皆即時冪等校驗並自動建立掛名年份的 **OpenProject 原生 4 欄未完成看板**（如 `2026 年度例行清單看板`，以 `status="o"` ＋ 主旨前綴 `subject ~ "2026-W|M|Q|Y2026"` 篩選，任務描述保持純淨零標記殘留），同步於專案左側「工作套件」建立 **`{year} opened`**（開啟中）與 **`{year} closed`**（已關閉）雙年度檢視，並於每年 **12 月（12/01～12/31）** 自動提前預建隔年（`Y+1`）看板與雙檢視。
  - 新增每日背景排程服務 `OpenProjectSchedulerService`（預設 `01:00` 執行，主機關機自動補跑，嚴格僅處理 `OpenProjectUsers` 群組中曾完成 OAuth2 登入之啟用帳號），刷入**自帶年份前綴防撞名之當期任務**（每週 ISO `2026-W01~W52/W53` 週一～週六、每月 `2026-M01~M12` 至月底、每季 `2026-Q01~Q04` 至季底、每年 `Y2026` 至年底），以**全部狀態（`status="*"`，含已關閉）**比對去重避免已結案任務重刷，並透過近 2 年滾動式 `dispatched_keys` 實現「每日背景排程不復活已刪任務、手動立即刷入可救回誤刪」分流保護。
  - 停用外掛時徹底清空所有 `T_PLUGIN_DATA` 資料、保護標籤與外掛專屬群組 `OpenProjectUsers`（不更動 OpenProject 端資料），並已通過 `TestPerennialCalendarGenerator` 與內建模擬 OpenProject 16.6.3 API v3 伺服器之 `TestOpenProjectPlugin` 完整回歸測試。
- **系統帳號統一小寫建立與登入不分大小寫（`UserDao.java`、`UserResource.java`、`TestUserResource.java`）**：
  - 本機建帳與 LDAP 首次登入自動建帳一律將帳號正規化為小寫儲存，登入與查詢皆改為不分大小寫比對（`LOWER(username)`），密碼仍維持嚴格區分大小寫，徹底避免工號大小寫不同（如 `A12345` 與 `a12345`）造成無法登入或產生重複帳號。
- **線上考試外掛 v1.3.7 與 Moodle 匯出／匯入工具 v1.2.0（`docs-plugins/online-exam/`、`ExamPluginHandler.java`、`TestOnlineExamPlugin.java`、`MoodleExamExporter.java`、`tools/moodle-exporter/moodle-exporter.jar`）**：
  - 升級 **線上考試外掛** 至 **v1.3.7**：停用外掛（`ExamPluginHandler.onDisabled`）時同步軟刪除專屬群組 `ExamTeachers` 與 `ExamStudents`，並 100% 保留 `T_PLUGIN_DATA` 內所有考卷與學生作答／成績資料；重新啟用時自動重建兩群組並清理過期群組 ID。
  - 補齊導覽列群組權限過濾與 API 防呆（`ExamPluginHandler.isVisibleTo` 與 `handleAction` `403 Forbidden` 閘道）：非系統管理員且不屬於 `ExamTeachers`、`ExamStudents`、自訂教師授權、任一考卷授權群組／人員或既有歷史作答紀錄之帳號，導覽列將完全隱藏「線上考試」並拒絕直接呼叫。
  - 放寬線上考試主容器（`.exam-shell`）為全螢幕滿版寬度（與垃圾桶頁面一致）。
  - 精簡「**我的考卷**」介面：移除獨立「狀態」欄位／標籤，改以「**代號 / 版號**」徽章顏色直接標示考卷狀態（啟用綠／停用灰／作廢紅，並附滑鼠提示文字）；移除「空白 PDF」按鈕（保留於考卷管理）；並將「作答 PDF（浮水印）」更名為「**下載**」（同步更新 16 國語系）。
  - 強化「**成績紀錄**」單一關鍵字搜尋框：同步比對考卷代號／版號／名稱、出題來源、帳號、**姓名**與 **Email**，後端即時從 `T_USER` 補齊 `email`（未認領之 Moodle 歷史成績則保留匯入的 `email`）。
  - 升級 `MoodleExamExporter` 至 **v1.2.0** 並隨附預編譯之三合一 `tools/moodle-exporter/moodle-exporter.jar`（內建 MariaDB/MySQL、PostgreSQL 與 H2 三大 JDBC Driver）供 GitHub 直接下載：同時支援從 MySQL/MariaDB/PostgreSQL 匯出（`--db-type`）與直接匯入 SQL 至 H2/PostgreSQL/MariaDB（`--import-sql` + `--h2-path`，具 Transaction 原子保護，免另找 `h2-*.jar` 或 `psql`）；匯出帳號統一轉小寫、完整匯出 Moodle 逐題作答明細（`answers`、`results` 與去答案之 `questions_snapshot`）、匯出 `email` 並內建超過 24 字元帳號之 `mu:<md5>`（35 字元）防呆（`ExamPluginHandler` 登入時自動認領）。
- **官方內建外掛平台重構（`PluginService.java`、`PluginHandler.java`、`PluginSeedService.java`、`PluginResource.java`、`SettingsPlugins.js`、`settings.plugins.html`、16 國語系、規格與手冊）**：
  - 移除第三方 ZIP 外掛上傳（`POST /api/plugin/upload`）與解除安裝按鈕，改於 `#/settings/plugins` 直接提供**官方內建外掛目錄**（新增外掛一律透過 PR 提交由官方審查合併發佈）。
  - 實作**首次啟用才註冊**（未啟用前資料庫與標籤零污染）、**停用刪除保護標籤（方式 B）**（停用前彈窗明確警告並同步透過 `PluginHandler.onDisabled` 清理範例教材文件與空標籤，保留既有業務資料與歷史紀錄；重新啟用自動重建），以及**管理員手動升版**（`POST /api/plugin/{id}/upgrade` 與 `PluginHandler.onUpgraded` 生命週期掛鉤）。
  - 官方 **線上考試外掛** 升版至 **v1.3.4**：簡化範例教材標籤為單層 `OnlineExamMaterials` 直接掛載教材文件（移除多餘的 `SecurityFundamentals` 子標籤），並實作 `onDisabled()` 於停用時自動移除範例教材文件與空的 `OnlineExamMaterials`／遺留 `SecurityFundamentals` 標籤。
  - 停止系統啟動自動建立 `plugins` 標籤與 `plugins` 文件，並於啟動時安全清理舊環境中僅含 `plugin-*.zip` 的遺留 `plugins` 文件與空標籤（若含其他非外掛檔案則自動保留）。
  - 同步更新 `.agents/AGENTS.md` 與 `docs-plugins/AGENTS.md` 官方外掛必升版與遷移鐵律、OpenSpec 規格、README 與 16 國使用手冊 PDF。
- **Moodle 4.x / 5.x 考題與歷史成績匯出工具暨自動認領機制（`tools/moodle-exporter/`、`ExamPluginHandler.java`、`TestOnlineExamPlugin.java`、`docs-web/pom.xml`、`Dockerfile`、`package-portable.*`、`build-deploy.yml`）**：
  - 新增獨立 Java 21 匯出 CLI 工具（`tools/moodle-exporter/MoodleExamExporter.java` 與使用說明 `README.md`），由 Maven 自動打包為內含 MariaDB Connector/J（LGPL-2.1，同時相容 MySQL 與 MariaDB）的單一可執行 fat JAR `docs-web-*-moodle-exporter.jar`，並同步隨附於 Docker 映像檔、Jetty 可攜版與 CI 建置產物的 `tools/moodle-exporter/` 目錄。
  - 支援 Moodle 4.0 ～ 4.5 / 5.x 版本化題庫結構、`--dry-run` 預檢、自動偵測資料表前綴、`ready`/`hidden` 題庫版本回退、跨語系是非題判定（`question_truefalse.trueanswer`）、含 `(停用)` / `(舊)` 或較舊版號考卷自動標記為 `disabled`、選用 `--allowed-group` 權限指派，一鍵產出 `gift/*.gift` 題庫、UTF-8 BOM 核對表與可重複執行的 PostgreSQL / H2 匯入腳本（`import_postgres.sql`、`import_h2.sql`）。
  - 於 `ExamPluginHandler` 新增歷史成績自動認領機制（`claimPendingMoodleAttempts`）：日後補建帳號之員工一進入線上考試，系統自動將 `moodle-user:<帳號>` 的歷史成績綁定至真實 `USE_ID_C`；若該員工已在 FormosaBearV 重考過同一份考卷，則保留新版作答不覆蓋並清理過期佔位列（已於 `TestOnlineExamPlugin` 新增回歸測試）。
- **左側標籤樹滑鼠拖曳調整階層與排序（標籤與文件，`Tag.js`、`tag.admin.html`、`main.less`、16 國語系）**：
  - 於 `#/tagadmin` 左側樹狀目錄新增原生 HTML5 拖放功能（同步移除標籤列與樹狀文件列原有的 `▲` / `▼` 按鈕精簡介面），前端依 `canManageTags`、`!tag.is_container`、`tag.writable` 與 `doc.writable` 嚴格防呆（無權限或唯讀項目完全禁止拖曳，後端亦獨立驗證 `WRITE` ACL）。
  - 標籤拖曳支援高對比上／中／下三段式落點指示（前後插入為 `3px` 發光實線搭配左側圓點錨頭、放入子層為實線外框高亮，同步支援淺色與深色模式）、頂部根標籤落點區、懸停收合父節點 600ms 自動展開與防循環階層檢查；同層排序即時生效，跨父層移動跳出確認視窗提醒權限繼承變動；文件拖曳支援同標籤內排序，跨標籤拖放強制彈窗詢問「搬移至此標籤」或「同時加掛此標籤」。
  - 保留滑鼠懸停顯示標籤／文件「建立者與說明」提示框功能，但於按下、點擊或開始拖曳時零延遲立即隱藏（且拖曳途中滑過其他節點亦不誤觸顯示），避免遮擋操作。
  - 修正跨多標籤下已收合標籤之樹狀文件快取失效（`Tag.js`）與同文件內檔案更名後即時同步左側樹副檔名圖示（`DocumentViewContent.js`）。
- **標籤樹、標籤檔案卡片與文件頁彩色檔案類型圖示（`TagResource.java`、`app.js`、`tag.admin.html`、`tag.view.html`、`document.view.content.html`、`main.less`）**：
  - 採用內建 Font Awesome Free（CC BY 4.0 / SIL OFL 1.1 / MIT 授權）於標籤瀏覽區與文件檢視頁（卡片與列表）顯示彩色檔案類型 Icon（PDF 紅、Word 藍、Excel 綠、PPT 橘、壓縮檔紫、圖片青、影音／程式碼／純文字等），無原生縮圖的檔案改以大型彩色類型 Icon 呈現。
  - `GET /api/tag/{id}/documents` 與 `GET /api/tag/untagged/documents` 以單次批次查詢補充回傳 `primary_file_name` 與 `primary_file_mimetype`，使左側標籤樹中的單檔文件直接顯示對應的彩色副檔名圖示（0 檔與多檔文件維持書本圖示）。
- **檔案／目錄批次匯入 CLI 工具（`tools/file-importer/`、`docs-web/pom.xml`、`Dockerfile`、`package-portable.*`、`build-deploy.yml`）**：
  - 新增零外部相依 Java 21 檔案／目錄批次匯入工具（`tools/file-importer/FileImporter.java`、16 國語系檔 `tools/file-importer/i18n/` 與隨附預編譯 `tools/file-importer/file-importer.jar`），直接呼叫既有 REST API（不改後端），並驗證登入帳號須具備 `tag_editor`、`administrators` 或 `ADMIN` 權限。
  - 支援指定目錄與多層子目錄建立父子標籤階層（沿用同父層既有標籤、支援 `--parent-tag`、保留空目錄與 `--sanitize-tags` 將空白／冒號等特殊字元自動轉為 `_`）、文件名稱自動去除副檔名、預設壓縮／文件／圖片副檔名白名單（可透過 `--ext` 覆寫）、自動略過 0 KB 空檔案（`[SKIP_EMPTY]`）、重複檔名沿用最早文件補掛標籤、全目錄預檢（Pre-flight）與中途錯誤自動還原（Rollback）；全程輸出帶時間戳記與明確結論（可匯入／不可匯入／匯入成功／匯入失敗）之 UTF-8 Log，並依執行環境語系自動切換（16 國語系，不支援回退英文）。
  - Maven 建置 WAR 時同步編譯封裝內含 16 國語系的單一可執行檔 `docs-web-*-file-importer.jar`，並自動隨附於 Docker 映像檔（`/app/tools/file-importer/file-importer.jar`）、Jetty 可攜版（`tools/file-importer/file-importer.jar`）與 GitHub Actions 建置產物中。
- **線上考試外掛 v1.3.3 優化（`ExamPluginHandler.java`、`docs-plugins/online-exam/`）**：
  - 調整「出題與考卷管理」表單順序，將 `.gift` / `.txt` 檔案上傳、語法檢查、GIFT 編輯區與即時預覽移至「綁定參考文件」上方。
  - 新增考卷三態狀態（`enabled` 啟用中 / `disabled` 已停用 / `voided` 已作廢，相容既有 `enabled` 欄位），「考卷管理列表」預設篩選改為**啟用中**並提供列內狀態下拉切換。
  - 「我的考卷」新增**列表（預設）／卡片**檢視切換（以 `localStorage` 記憶偏好）、列表表頭點擊升降冪排序（代號／版號、考卷名稱、出題來源、題數／總分、狀態、分數），並提供雙重預設篩選與優先排序（考卷狀態預設**啟用中**、作答狀態預設**尚未作答**）；同步補齊 16 國語系並重新封裝 `plugin-online-exam.zip`。
- **標籤報表匯出版面調整（`TagReportService.java`、`tag_report.ftl`）**：
  - PDF 與 HTML 報表的標籤標題移除 `[1]` / `[1.1]` 編號，改以階層路徑呈現（如 `資訊部`、`資訊部->確效`）。
  - PDF 與 HTML 報表的文件標題由 `[#1] 標題` 改為依語系顯示 `文件-標題` / `文档-標題` / `Document-Title`。

### 修復與安全性強化 (Fixed & Hardened)
- **DOCX 轉 PDF 中文字型回退、行距重疊與 PDF.js 清晰度修正（`PdfUtil.java`、`DocxFormatHandler.java`、`Dockerfile`、`FileModalView.js`、`file.view.html`、`TestDocxFormatHandler.java`）**：
  - 修正 `.docx` 內文混用純英文字型（如 `Arial`、`Calibri`）導致轉 PDF 預覽時中文字消失的問題：`DocxFormatHandler` 自動偵測文件是否含 CJK 字元，`PdfUtil.getFontProvider(boolean)` 強制驗證字型包含 CJK 字形後才採用，否則回退內建 `Noto Sans CJK TC`；非 CJK 文件依序回退 `DejaVu Sans` / `Liberation Sans` / `Arial` / `Noto Sans CJK TC`，並於 `Dockerfile` 加入 `fonts-dejavu-core` 涵蓋全 16 國語系。
  - 修正 `xdocreport` 遇到未顯式指定 `w:line` 的中文 Word 段落時行高塌陷、文字上下重疊擠成一團的問題（`DocxFormatHandler.normalizeParagraphLineSpacing()` 自動補上 1.2 倍自動行距，保留原檔自訂行距）。
  - 優化 PDF.js 預覽清晰度：移除 `#pdf-canvas` 的 `max-width: 100%` 強制壓扁樣式、於一般 100% 縮放螢幕啟用 2 倍超取樣渲染（上限 4096px），並修正 `fitPdfWidth()` 寬度捨入避免模糊重採樣。
- **內建外掛套件自動升版（`PluginSeedService.java`、`TestPluginResource.java`）**：
  - 修正 `PluginSeedService` 改以 `檔名@版本號`（例如 `plugin-online-exam.zip@1.3.2`）紀錄於 `PLUGINS_SEEDED`，當升級新版 image 包含更新版內建外掛時，自動將新版 `.zip` 上傳為既有 `plugins` 文件的新版本並寫入 `version_label`（若管理員已刪除 `plugins` 文件則不重生），並於 `TestPluginResource` 新增升版回歸測試。
- **標籤報表匯出 — 修正未設版本標籤時誤顯示 `v1.0`（`TagReportService.java`、`TestTagReportService.java`）**：
  - 修正 `TagReportService` 在檔案未設定 `version_label` 時自動補上 `v1.0` 的問題，改為與文件／標籤檢視頁一致維持空白（PDF、HTML、Excel 同步生效）。
- **全文搜尋補強 — 英數編號子字串比對（`LuceneIndexingHandler.java`）**：
  - 於 `LuceneIndexingHandler.buildFieldQuery()` 為一般英數搜尋詞（長度 ≥ 2）補上查詢階段的 `WildcardQuery("*詞彙*")` 比對（完整保留既有 `SimpleQueryParser` 查詢語法、中文單字搜尋與紅字高亮），無需重建索引即可讓輸入 `QP`、`0502`、`P05` 等片段詞彙命中含 `QP0502` 的文件標題、檔名、中繼資料與內文，並新增 `TestDocumentResource#testAlphanumericSubstringSearch` 回歸測試。

---

## [v3.0.2] - 2026-11-30

### 新增功能 (Added)
- **內建 16 國語系 3.0 版使用手冊 PDF 與預設 `common` 群組（`docs-manuals/`、`ManualSeedService.java`、`UserDao.java`、`GroupResource.java`）**：
  - 撰寫精簡、無 Emoji／裝飾圖示之全 16 國語系 FormosaBearV 3.0 使用手冊原始檔與批次轉檔腳本（`docs-manuals/src/`、`docs-manuals/build-manuals.ps1`），於 `docs-manuals/dist/` 產出各語系精簡檔名 PDF（如 `繁體使用手冊.pdf`、`简体使用手册.pdf`、`User Manual.pdf` 等）並於 Maven 建置時自動封裝至 `docs-core`（`classpath:manuals/`）。
  - 新增受保護的系統預設 **`common`** 群組（禁止改名與刪除），開機自動確保建立並將既有與所有新增之非訪客使用者自動加入 `common` 群組（`UserDao.create()`）。
  - 新增 `ManualSeedService`（比照 `PluginSeedService`，於首次啟動鎖定儲存加密模式後執行，並以 `T_CONFIG` 的 `MANUALS_SEEDED` 紀錄語系代碼避免重複匯入），自動建立預設可見的 `manuals` 標籤（授權 `common` 群組讀取）與 **`User Manual`** 文件，將全部 16 份 PDF 附掛於其中，並補齊 `TestManualSeedResource` 整合測試。
- **重複檔名上傳定位視窗與防卡死復原（`FileResource.java`、`file.duplicate.modal.html`、`DocumentEdit.js`、`DocumentViewContent.js`）**：
  - HTTP 403 `FileNameDuplicate` 回應新增回傳 `file_name` 與 `duplicates`（含 `file_id`、`file_name`、`document_id`、`document_title`、`tags`、`create_date`），前端於 16 國語系下彈出視窗顯示完整重複檔名、標籤與可點擊開啟之既有文件連結。
  - 改善上傳失敗後的互動流程：多檔批次上傳遇單一失敗會繼續上傳其餘合法檔案；新增文件頁於關閉重複視窗後自動清空 `$scope.newFiles` 並跳轉進入剛建立的文件（避免停留原表單誤建重複文件）；文件檢視頁失敗時自動移除失效的佔位進度卡片。
- **依標籤階層結構一鍵打包下載 ZIP（含歷史版本選項與清單，`GET /api/tag/{id}/zip`、`#/tag/:id`）**：
  - 於標籤瀏覽頁頂部標題列新增「**打包下載 ZIP**」下拉選單（同步移除旁側易造成誤導的單層文件數顯示），提供「**僅下載最新版**」（預設）與「**含歷史版本**」（`?include_versions=true`），由 `FileDao.getAllVersionsByDocumentsIds`、`TagZipExportService` 與 `TagResource.downloadTagZip` 提供支援。
  - 以純唯讀串流方式將所選標籤與所有可讀子標籤下允許下載的檔案，依 `標籤/子標籤/文件標題/檔名` 目錄結構打包為 UTF-8 ZIP（相容未加密與加密模式、嚴格遵守全域下載總開關與文件個別 `allow_download` 權限，並完整保留標籤／文件／檔案自訂順序）；僅有單一版本時維持原檔名，含多版本時同層命名為 `檔名_#1_1.0.副檔名`（有設定版本標籤）或 `檔名_#2.副檔名`（未設定版本標籤）。
  - 根目錄固定附帶 UTF-8 BOM 的 `_manifest.txt`，包含匯出摘要標頭與等寬對齊的 `[O]` / `[X]` 完整清單（含禁止下載或遺失而略過之可讀檔案），同步補齊 16 國語系與 `TestTagResource` 整合測試。
- **資料一致性檢查與選擇性清理（`GET /api/app/integrity/scan`、`POST /api/app/integrity/clean`、`#/settings/monitoring`）**：
  - 於「**設定 → 監控**」新增限管理員使用的兩階段「**先掃描預覽 → 勾選確認 → 徹底清理**」工具（`StorageIntegrityService`、`AppResource`、`settings.monitoring.html`、`SettingsMonitoring.js`），可偵測三類不匹配項目：**孤兒歷史版本**（`latest_version = false` 且已無有效最新版）、**缺實體檔的資料庫紀錄**（最新版預設不勾選並顯示警示）、以及 **`storage/` 磁碟孤兒殘留檔**。
  - 選擇性清理會徹底移除勾選的資料庫異常紀錄（軟刪除、移出 Lucene 索引、刪除殘留衍生檔與校正配額，不進垃圾桶）並具路徑遍歷防呆（CWE-22）清理磁碟孤兒檔；同步更新 `RebuildIndexAsyncListener.reprocessOcr()` 跳過非最新版歷史紀錄，並補齊 16 國語系與 `TestAppResource` 整合測試。
- **標籤區同畫面雙分頁文件檢視與編輯（`#/tag/:tagId/document/:id`）**：
  - 於標籤瀏覽區新增 `tag.document` 巢狀子路由（`.view`、`.content`、`.content.file`、`.workflow`、`.permissions`、`.activity`、`.edit`）與右側頂部雙分頁（「**文件列表**」｜「**文件檢視與檔案**」），點選文件標題或「開啟」預設直接於右側檢視文件，全程保留左側標籤樹高亮與 `?focus` 聚焦模式。
  - 切回「文件列表」時保留同標籤下最後檢視的文件分頁以便來回切換，切換至左側其他標籤時自動清除記憶；編輯、儲存、取消、刪除、檔案預覽彈窗及檔案上傳／刪除皆停留於 `#/tag` 內不跳離，並補齊 16 國語系翻譯。
- **標籤管理同畫面文件檢視／編輯、書本圖示配色與建立者提示（`#/tagadmin`）**：
  - 於 `#/tagadmin/document/:id` 右側頂部新增「**標籤管理**」與「**文件檢視與檔案**」雙分頁及巢狀子路由（`tagadmin.document.view.*`、`tagadmin.document.edit`），可在不跳離標籤管理頁且不收合左側標籤樹的情況下直接檢視文件、開啟檔案預覽彈窗、操作簽核／權限／活動與編輯文件；點選左側其他文件時自動維持目前所處模式（`getTagAdminDocHref`），編輯儲存或刪除後同步刷新快速貼標頁籤與左側樹狀列表。
  - 左側標籤樹的文件改以書本圖示呈現（`fas fa-book`，淺色預設 `#8b5a2b`、深色預設 `#d4a373`），並於「**設定 → 個人帳號**」（`#/settings/account`）新增淺色／深色獨立調色盤、即時預覽與重設按鈕（儲存於 `localStorage`）。
  - `GET /api/tag/{id}/documents` 與 `GET /api/tag/untagged/documents` 新增回傳 `creator` 與 `file_count` 欄位（同步補齊 `TestTagResource` 整合測試），左側標籤樹內的一般文件與未貼標籤文件皆於標題後方以括號顯示檔案數（`標題 (N)`），滑鼠移至文件時顯示建立者提示，並完成全部 16 國語系翻譯。
- **標籤管理樹狀文件檢視、快速勾選貼標與樹內排序（`#/tagadmin`）**：
  - 左側標籤樹新增「**顯示／隱藏文件**」開關（預設開啟）、展開標籤時延遲載入直接關聯文件（`GET /api/tag/{id}/documents`，每批 20 筆＋載入更多）、`GET /api/tag/list` 回傳 `direct_document_count`、樹內文件 `▲ / ▼` 上下排序（與 `POST /api/tag/{id}/document/reorder` 及標籤瀏覽頁完全同步），並於樹狀最下方新增「**未貼標籤的文件**」虛擬資料夾（`GET /api/tag/untagged/documents`）。
  - 點選左樹任一文件即於右側開啟「**快速管理文件標籤**」面板（`#/tagadmin/document/:id`），提供已勾選標籤徽章與可搜尋之階層標籤勾選樹（自動排除系統隱藏標籤）；按下儲存呼叫新增的專屬端點 `POST /api/document/{id}/tags`（僅更新標籤並自動保留既有系統隱藏標籤，儲存後同步刷新左樹），補齊 16 國語系與 `TestTagResource` 整合測試。
- **Apache Lucene 升級至 `10.6.0` 與索引重建維護鎖定**：
  - 將 Apache Lucene 由 `8.7.0` 升級至 **`10.6.0`**（原生支援 JDK 21；依賴更名為 `lucene-analysis-common`、`RAMDirectory` 改用 `ByteBuffersDirectory`、`IndexSearcher.doc(...)` 改用 `storedFields().document(...)`，並於開機自動清理舊版 Lucene 8 索引前先安全關閉檔案控制代碼以避開 Windows 鎖檔）。
  - 新增雙層索引重建維護鎖定機制：開機自動升級重建期間全面阻擋所有登入與既有連線（`503 ReindexingInProgress`），管理員手動重建期間僅阻擋一般使用者與訪客並放行管理員檢視監控進度。
  - `GET /api/app` 回傳不含敏感檔名之公開重建進度（`running`、`startup_maintenance`、`percent`、`processed`、`total`），前端加入 16 國語系全域維護遮罩與登入頁進度條，每 3 秒自動輪詢並於完成後自動恢復正常。
- **已分享連結總覽（`GET /api/share/list`、`#/settings/share`）**：
  - 於「**設定 → 個人設定 → 已分享連結**」新增分享總覽頁，所有非訪客使用者皆可檢視、篩選、一鍵複製、開啟文件、即時切換允許下載／僅限預覽與撤銷所有自己具備 `WRITE` 權限文件上的有效分享連結（包含離職移轉接手的文件）。
  - 管理員可於同頁切換「**我的分享／全部使用者的分享**」（`scope=all`），稽核並直接管理全站所有使用者的分享連結（`POST` / `DELETE /api/share/{id}` 同步開放 `ADMIN` 權限）。
  - 補齊 16 國語系與 `TestShareResource` 整合測試（含離職移轉後接手人管理原分享連結驗證）。
- **搜尋引擎收錄／網站公開性設定（`ROBOTS_INDEXING_ENABLED`、動態 `/robots.txt` 與 `X-Robots-Tag`）**：
  - 新增 `RobotsFilter`（掛載於 `/*`）、`ConfigType.ROBOTS_INDEXING_ENABLED`（預設 `false`：不公開）、`POST /api/app/config_robots` 與「**設定 → 系統設定 → 搜尋引擎收錄（網站公開性）**」介面（含 16 國語系與檢視 `robots.txt` 按鈕）。
  - 不公開模式回傳 `Disallow: /` 並對所有回應加上 `X-Robots-Tag: noindex, nofollow, noarchive`；公開模式回傳 `Allow: /` 並一律排除 `/api/` 與 `/share.html`（`share.html` 另加上 `<meta name="robots" content="noindex, nofollow, noarchive">` 雙重保護分享連結）。

### 介面調整 (Changed)
- **合併「標籤（`#/tag`）」與「標籤文件管理（`#/tagadmin`）」為單一主工作區（`index.html`、`app.js`、`Tag.js`、`tag.admin.html`、`tag.edit.html`、`tag.admin.document.html`、`Main.js`、`Login.js`）**：
  - 頂部導覽列合併為單一入口「**標籤文件管理**」（`#/tagadmin`）並開放包含 `guest` 在內的所有角色使用；左上角 Logo 與登入後首頁同步指向 `#/tagadmin`，所有舊 `#/tag/...` 連結自動重導向至對應 `#/tagadmin/...` 並保留 `?focus=` 參數。
  - 將**專注模式**（`?focus=<tagId>`，檢視文件時亦可一鍵「顯示全部」退出專注，並含「新分頁專注開啟」）與**匯出報表**（`ModalTagExport`）整合進左側緊湊工具列；專注與訪客模式自動隱藏「未貼標籤的文件」虛擬資料夾，且文件檢視／編輯／刪除／檔案預覽與歷史版本切換全程保留 `focus` 狀態（`DocumentEdit.js`、`DocumentView.js`、`DocumentViewContent.js`、`ModalFileVersions.js`）。
  - 於 `tag.edit.html` 標題列右上角加入所有具讀權使用者皆可使用的「**打包下載 ZIP**」下拉選單（僅下載最新版／含歷史版本）；一般使用者與 `guest` 顯示精簡標籤摘要卡（不顯示 ACL 權限名單與編輯表單）；所有人（含管理者）點選左樹文件預設開啟「**文件檢視與檔案**」（若已位於「標籤管理」分頁再點其他文件則維持連續貼標），且僅標籤管理者載入 `include_hidden=true`。
- **系統設定語意一致化（`settings.config.html`、16 國語系）**：
  - 將「**重複檔案名稱上傳 (`file.duplicate`)**」與「**查看非自己所屬群組的成員**」兩項設定的標題、操作按鈕與狀態徽章由原本的「已啟用／未啟用」調整為語意更精準的「**允許／不允許**」，同步更新全部 16 國語系。
- **「文件搜尋（`#/document`）」與「標籤文件管理（`#/tagadmin`）」工作區重新定位**：
  - 將 `#/document` 更名為「**文件搜尋**」（放大鏡圖示 `fa-search`），移除新增文件按鈕、重複的資料夾導覽／匯出工具列與易生誤會的「檔案快速上傳（`#quick-upload-zone`）」區塊，並同步調整 16 國語系的 `onboarding.step3.description` 導覽文案。
  - 將 `#/tagadmin` 更名為「**標籤文件管理**」並開放所有非訪客使用者進入：左側頂部改為等寬等高並排的「**＋ 新增標籤**」（可收合，僅標籤管理者可見）與「**＋ 新增文件**」（同畫面 `#/tagadmin/document-add`、含匯入 EML、自動預選目前可寫入標籤，建立完成後自動展開左樹對應標籤或「未貼標籤的文件」並平滑捲動聚焦，右側直接進入「文件檢視與檔案」）；合併「全部展開／全部收合」為單一切換按鈕（同步套用於 `tag.html` 與 `tag.admin.html`）、統一第二排按鈕配色，並讓無標籤管理權限的一般使用者點選文件時智慧預設開啟「文件檢視與檔案」。
  - 系統內建 `plugins` 標籤預設改為隱藏（`PluginSeedService` `hidden = true`，同步更新 `TestPluginResource`），管理員可直接於「標籤文件管理」展開檢視並下載外掛 `.zip`。
- **搜尋命中關鍵字深淺色紅字粗體高亮（`document.html`、`main.less`）**：
  - 將文件列表全文搜尋命中摘要（`document.highlight`）中的關鍵字改為淺色模式深紅粗體（`#c62828`）、深色模式亮珊瑚紅粗體（`#ff6b6b`），提升辨識度與深淺主題對比度。
- **文件管理與標籤區文件列表精簡顯示（`#/document`、`#/tag`）**：
  - 移除文件管理左側清單（`document.html`）與標籤瀏覽區右側文件卡片（`tag.view.html`）中每筆文件下方的標籤徽章區塊，讓文件列表更簡潔易讀；文件詳細頁、資料夾導覽與進階搜尋的標籤篩選維持不變。

### 修復與安全性強化 (Fixed & Hardened)
- **非同步事件匯流排修復 — 防止執行緒池殘留 `EntityManager` 引發 `TransactionRequiredException`（`ThreadLocalContext.java`、`TransactionUtil.java`）**：
  - 於 `ThreadLocalContext.getEntityManager()` 僅在交易為 `isActive()` 時才執行 `flush()`，並於 `TransactionUtil.handle()` 補上殘留無交易 `EntityManager` 清理與 `finally` 強制關閉／`ThreadLocalContext.cleanup()`，避免大量併發非同步事件下污染背景執行緒池。
- **加密模式修復 — 上傳同名檔案新版本撞檔失敗（`DirectoryUtil.java`、`FileUtil.java`、`StorageIntegrityService.java`、`TagZipExportService.java`、`FileResource.java`、`DocumentViewContent.js`）**：
  - 修正檔案加密模式（`file.encrypt = true`）下對既有檔案上傳同名新版本（如 `test.txt`）時，因平鋪寫入 `storage/test.txt` 觸發 `FileAlreadyExistsException` 導致「上傳失敗」的問題；新增 `DirectoryUtil.getCreateStorageDirectory()` 將加密模式新建檔案／新版本獨立存放於 `storage/{fileId}/`，同時完整向下相容既有的舊平鋪檔案，且完全不影響非加密模式邏輯。
  - 同步更新 `StorageIntegrityService` 與 `TagZipExportService` 唯讀路徑解析、於 `FileResource.add()` 正規化空字串 `previousFileId`、於 `DocumentViewContent.js` 補上 `uploadNewVersion` 失敗還原快照防呆，並新增 `TestFileResource#testEncryptedNewVersionSameFilename` 整合測試。
- **權限強化 — 貼附與移除標籤強制檢查 `WRITE` 權限（`DocumentResource`、`TagResource`、`SelectTag`、`TagAdminDocument`）**：
  - `GET /api/tag/list` 新增回傳各標籤之 `writable` 欄位（支援上層 ACL 繼承判斷）；於 `PUT /api/document`、`POST /api/document/{id}` 與 `POST /api/document/{id}/tags` 強制驗證：新增貼附或移除任何可見標籤皆須具備該標籤之 **`PermType.WRITE`** 權限（僅具 `READ` 唯讀權限者回傳 `403 Forbidden`，未更動的唯讀標籤與隱藏標籤則自動保留）。
  - 新增／編輯文件表單的 `select-tag`（`writable-only="true"`）僅列出可寫入標籤並鎖定既有唯讀標籤徽章（不影響文件搜尋的進階篩選）；「標籤文件管理」快速貼標樹保留階層顯示但鎖定唯讀標籤勾選框並顯示鎖頭，同步補齊 `TestTagResource` 整合測試。
- **重大修復 — 未加密模式下執行「重建索引＋補跑 OCR」誤刪原始檔案（`RebuildIndexAsyncListener.java`）**：
  - 修正當系統設定為未加密儲存模式（`file_encrypt = false`）時，執行「重建索引並補跑 OCR（`MISSING` / `ALL`）」因 `EncryptionUtil.decryptFile()` 直接回傳原始檔案路徑，導致 `finally` 區塊誤刪磁碟原始檔案的嚴重問題。
  - 比照 `PdfUtil.java` 加入雙重保護：僅於 `ConfigUtil.isFileEncrypt()` 為 `true` 時才產生暫存解密檔，且刪除前強制檢查加密模式與正規化絕對路徑不等於原始檔案路徑。
- **標籤管理區新增／刪除／移動檔案後即時刷新左樹檔案數（`DocumentViewContent.js`、`Tag.js`）**：
  - 修正於 `#/tagadmin/document/:id` 內上傳、刪除、移動檔案或變更版本時誤呼叫文件管理專屬 `$scope.viewDocument()` / `$scope.loadDocuments()` 的問題，改發送 `tagAdminDocumentFilesUpdated` 事件由 `Tag.js` 即時重刷左側已展開標籤與未貼標籤資料夾的檔案數 `(N)`（且不收合樹狀結構）。
- **修正文件檔案數統計誤計入歷史版本問題（`TagDao.java`、`DocumentDao.java`）**：
  - 於 `TagDao.findDirectDocumentsByTag()`、`TagDao.findUntaggedDocuments()` 與 `DocumentDao.getDocument()` 的 `file_count` 子查詢補上 `FIL_LATESTVERSION_B = true` 條件，避免非最新版的歷史檔案紀錄被重複計入，與文件列表統計完全一致。
- **修復標籤管理未儲存即提前更動左樹問題（`TagEdit.js`）**：
  - 移除載入標籤詳情時覆蓋 `$scope.tags` 陣列參考的行為，確保在右側修改上層標籤、名稱、顏色或說明時，於點擊「儲存」前不再提前變動左側標籤樹。
- **資安強化 — 本地 Tesseract 指令注入防禦（`CWE-78` / `CWE-88`，CodeQL #35）**：
  - 於 `TesseractOcrProvider` 新增嚴格白名單驗證 `validateTesseractCommand()`，在 `checkAvailability()` 與 `extractText()` 呼叫 `ProcessBuilder` 前強制檢查：僅允許空值（自動偵測）、硬編碼字面常數 `"tesseract"` / `"tesseract.exe"`，或正規化絕對路徑且檔名嚴格為 `tesseract` / `tesseract.exe` 之一般檔案。
- **可攜版 Demo 自動重啟防卡死與 Maven `clean` 檔案鎖清理**：
  - 更新 `scripts/templates/demo.bat` 與 `demo.sh`：改用 Jetty `--stop --stop-wait=30`、輪詢確認 Jetty 程序完全結束（逾時自動強制終止）、重試刪除 `data` 後再還原 `data.bak`、移除無人值守 `pause`，並支援啟動後中途補建 `data.bak` 於下個週期自動生效。
  - 更新 `scripts/templates/README.txt` 5 國語系說明（補齊 `[port] [hours]` 與 `RESET_SECONDS` 用法）。
  - 於 `pom.xml`（`pre-clean` 階段）與 `package-portable.sh` 加入跨平台（Windows / Linux / macOS）殘留 Jetty 自動停止防呆，解決 `mvn clean` 因 `start.jar` 被鎖住而失敗的問題。
- **GitHub Actions 抗 Maven Central HTTP 429 限流強化**：
  - 於 `.github/workflows/dast.yml`、`build-deploy.yml` 與 `codeql.yml` 設定 Google Maven Central 鏡像、降低併發（`-Daether.connector.basic.threads=2`）與 3 次退避重試（第 3 次自動回退原版 Maven Central）。

---

## [v3.01] - 2026-11-20

> **基準點**: `v2.09`（`v2` 分支）➜ `v3.01`（`master` 正式版）

### 新增功能 (Added)
- **標籤說明（`T_TAG.TAG_DESCRIPTION_C`，DB v47）**：
  - `T_TAG` 新增選填單行欄位 `TAG_DESCRIPTION_C VARCHAR(200)`（`dbupdate-047-0.sql`），於 `PUT /api/tag` 與 `POST /api/tag/{id}` 支援換行正規化、去除前後空白與空字串清空（`GET /api/tag/list`、`GET /api/tag/{id}` 與文件標籤欄位皆同步回傳）。
  - 更新全域 `$rootScope.getTagTooltip(tag)` 與 `.tooltip-inner`（`white-space: pre-line; text-align: left`），滑鼠移至全站任一標籤時兩行靠左顯示「建立者」與「說明」（無說明時僅顯示建立者）。
  - 於標籤管理新增區（`tag.admin.html`）與標籤編輯頁（`tag.edit.html`，含 `0 / 200` 字數提示）新增單行輸入框、於標籤瀏覽頁（`tag.view.html`）標題下方直接顯示說明，同步補齊 16 國語系與 `TestTagResource` 整合測試。
- **可攜版 Demo 定時重置腳本（`scripts/templates/demo.bat` 與 `demo.sh`）**：
  - 於 `start.bat` / `start.sh` 同目錄新增 `demo.bat [port] [hours]` 與 `demo.sh [port] [hours]`，支援每 24 小時自動優雅停機、刪除 `data`、從 `data.bak` 還原並重啟（若尚未建立 `data.bak`，則輸出英文提示並正常啟動不重置）。
- **本地 Tesseract OCR 檢查按鈕與 Windows 路徑防呆**：
  - 新增管理員端點 `POST /api/app/ocr/test-tesseract` 與「**設定 → 系統設定**」中的「**檢查 Tesseract**」按鈕，可即時驗證本機或自動偵測的 Tesseract 執行檔，回報版本、實際解析路徑與已安裝語言包清單。
  - 強化 `TesseractOcrProvider.resolveTesseractCommand()`：自動去除前後雙引號（相容 Windows 檔案總管「複製為路徑」），貼上資料夾路徑時自動補上 `tesseract.exe` / `tesseract`。
- **執行期軟體組成清單（SBOM，限管理員存取）**：
  - 新增獨立「**設定 → 軟體組成 (SBOM)**」（`#/settings/sbom`）頁籤與管理員專屬端點（`GET /api/app/sbom[?refresh=true]`、`GET /api/app/sbom/export?format=cyclonedx|csv`），首次自動掃描並持久化存檔（`sbom-cache.json` 含快照產生時間），後續檢視與匯出皆直接讀取快取，僅於按下「重新整理」時才重新掃描。
  - 全程於行程內動態盤點（不呼叫外部 CLI 子行程）：執行環境與伺服器（系統版本、OS、Java/JVM、Servlet 容器 / Jetty、資料庫引擎與 JDBC Driver、OCR 引擎設定）、已安裝外掛（`PluginDao`）、實際載入的後端 Java 套件（`WEB-INF/lib/*.jar`）與建置期掃描的前端函式庫（`dist/sbom-frontend.json`）。
  - 提供可展開／收合面板、關鍵字即時篩選、標準 **CycloneDX 1.5 JSON**（含 Maven `purl`）與 UTF-8 BOM **CSV** 匯出；同步自公開頁尾與 `GET /api/app` 移除 Jetty／Java 版本資訊以強化資安。
- **群組描述（`T_GROUP.GRP_DESCRIPTION_C`，DB v46）**：
  - `T_GROUP` 新增選填欄位 `GRP_DESCRIPTION_C VARCHAR(200)`（`dbupdate-046-0.sql`），新增與編輯群組（含內建 `administrators`、`tag_editor` 群組）皆支援設定描述。
  - 於群組管理（列表、編輯表單、上層群組下拉）、使用者與群組頁、文件／標籤／簽核 ACL 選擇器與權限徽章（`<acl>` 含 tooltip）及線上考試外掛權限彈窗全面顯示（並為 `ExamTeachers` 與 `ExamStudents` 提供預設英文描述），搜尋維持只比對群組名稱。
- **監控頁索引重建即時進度與補跑 OCR**：
  - 新增執行緒安全的後端進度追蹤器 `ReindexProgress` 與 `GET /api/app/batch/reindex/status`，管理者切換分頁再回到「監控」依然可即時檢視進度條、目前處理項目與 OCR 失敗檔案原因明細。
  - `POST /api/app/batch/reindex` 新增 `ocr_mode`（`NONE` / `MISSING` / `ALL`），可針對空白文字檔案批次補跑 OCR（自動略過 `.zip` 等不支援格式）。
- **Dockerfile 自動抓取最新 Jetty 12 穩定版**：
  - 將 `Dockerfile` 改為 `ARG JETTY_VERSION=latest`，建置時自動由 Maven Central 取得最新 Jetty 12 穩定版（並支援 `--build-arg JETTY_VERSION=...` 鎖定特定版本）。
- **外掛平台底座 (`plugin-platform`、DB v44–45)**：
  - 新增 `T_PLUGIN`、`T_PLUGIN_TAG`、`T_PLUGIN_DATA` 資料表（`dbupdate-044-0.sql`）與 `T_TAG.TAG_HIDDEN_B` 隱藏標籤欄位（`dbupdate-045-0.sql`），全面相容 H2 2.3 與 PostgreSQL。
  - 支援 `.zip` 外掛上傳安裝（`POST /api/plugin/upload`）、`plugin.json` 解析（`id`、`version`、`entry`、`nav_label_i18n`、`default_locale`、`handler`、`protected_tags`）、Zip Slip 路徑遍歷防呆、免重啟啟用/停用/解除安裝、`PluginHandler.onEnabled(installerUserId)` 首次啟用資源建置掛鉤、頂部導覽列動態選單、`#/settings/plugins` 管理頁與 `#/plugin/:id` 沙箱 `iframe` 容器。
  - 新增**配合加密鎖定之內建外掛自動植入機制（`PluginSeedService`、`ConfigType.PLUGINS_SEEDED`）**：將 `docs-plugins/dist/plugin-*.zip` 打包入 `docs-core`（`classpath:plugins/`）；全新系統等待管理員確認檔案加密設定（`POST /api/app/file_encrypt`，含前端轉圈處理中提示與 `$state.reload()` 自動重新整理列表）後，立即建立僅 `admin` 可見的 `plugins` 標籤（`hidden = false`）與 `plugins` 文件（含 16 語系 HTML `<ul><li>` 條列說明與 `.zip` 附件），重啟或升級時自動冪等比對補入。
  - 新增通用 JSON 儲存端點（`/api/plugin/{id}/data/{collection}/{key}`，對非管理員自動遞迴遮罩 `_`、`secret_`、`correct_` 機密欄位）與後端擴充 `PluginHandler` SPI（`/api/plugin/{id}/action/{action}`）。
  - 新增**隱藏標籤 (`hidden` 與母子連帶隱藏 `effective_hidden`)** 屬性：隱藏標籤及其子孫標籤於一般文件側邊欄與標籤選擇器隱藏，僅於「標籤管理 (`#/tagadmin`)」顯示供設定權限。
  - 雙層標籤防誤刪與防改名機制：外掛安裝期間（啟用或停用）禁止刪除、更名或變更固定保護標籤可見性（`ProtectedPluginTag`）；透過 `PluginHandler.findTagReferenceReason` 通用檢查，凡被外掛資料引用的標籤亦禁止刪除（`TagInUseByPlugin`）。
  - 建立**外掛多語系標準規範**（`locale/<lang>.json`、`nav_label_i18n` 與 `$rootScope.$on('$translateChangeSuccess')` 即時刷新外掛語系）及外掛靜態資源嚴格 CSP / `X-Content-Type-Options: nosniff` 安全標頭。
  - 新增含 Mermaid 架構與序列圖之 AI 外掛開發鐵律與指南：`docs-plugins/AGENTS.md`、`docs-plugins/PLUGIN_GUIDE.md`、`docs-plugins/PLUGIN_GUIDE.zh-TW.md`。
- **線上考試示範外掛 (`online-exam` v1.3.1、`docs-plugins/dist/plugin-online-exam.zip`)**：
  - 實作 `ExamPluginHandler`、`GiftParser` 與 `ExamPdfExporter`（採用內建 `Noto Sans CJK TC` 字型）。
  - **首次啟用自動建置展示環境 (`onEnabled`)**：首次啟用外掛時自動建立無特權群組（`ExamTeachers`、`ExamStudents` 含英文描述）、英文階層標籤（`OnlineExamMaterials` -> `SecurityFundamentals`）、內含**全部 16 國語系專屬檔名與內容之 PDF 講義**的教材文件 `Security Fundamentals Guide`（支援點擊「眼睛」檢視純文字與 Lucene 全文檢索），以及綁定該教材之 16 語系考卷 `SEC-001`（`Security Fundamentals Assessment`）。
  - **分頁、排序與搜尋之多份參考文件綁定（嚴格權限模式）**：出題老師可透過分頁（單頁上限 100 筆）、名稱／建立日期排序（預設最新優先）與搜尋勾選具備 `READ` 權限的參考文件（自動排除系統 `plugins` 與隱藏標籤文件）；考生僅會看到具備 `PermType.READ` 權限的參考文件連結。
  - **全三頁籤統一搜尋、篩選、排序與分頁**：「我的考卷」、「成績紀錄」與「出題與考卷管理」皆提供搜尋、狀態篩選、欄位排序與每頁筆數切換（`10 / 20 / 50 / 100`）；建立考卷表單預設收合，並將「解析預覽」統一更名為「語法檢查」（16 語系同步）。
  - **三層權限架構**：最高管理員（`ADMIN` 或具備 `Online Exam Admin` 標籤）> 各科出題老師（由最高管理員指派啟用中帳號/群組，如 `ExamTeachers`，跨科別嚴格隔離）> 應試學生（依考卷勾選之啟用中帳號/群組授權）。
  - **Moodle GIFT 匯入與 100 分均分批改**：支援單選（`=`/`~`）、多選（`~%...%`）、是非題（`{TRUE}`/`{FALSE}`），內建 512 KB / 500 題 DoS 防護、考卷代號/版號、停用/啟用切換、刪除考卷前已應試人數警告且刪除後保留歷史成績快照，以及後端批改不洩漏正解與漏答送出提醒。
  - **互動可填寫空白考卷 PDF 與 16 語系 PDF 匯出**：空白考卷 PDF 採用標準 **AcroForm** 表單（可填寫姓名／日期文字欄、單選／是非圓鈕群組、多選核取方塊，並簡化表頭移除「空白考卷」字樣）；已作答考卷 PDF 維持唯讀與考試時間斜角半透明浮水印（無正解）；橫向成績總覽彙總表 PDF 支援 16 語系動態輸出。
  - **完整 16 國語系與專屬樣板手冊**：提供系統全部 16 國慣用語翻譯與完整架構拆解手冊（`docs-plugins/online-exam/README.md` / `README.zh-TW.md`）。

### 修復 (Fixed)
- **可攜版打包腳本優化（`scripts/package-portable.ps1` 與 `package-portable.sh`）**：不再寫死 `jetty-home-12.1.14.zip`，改為自動以版本號排序選取 `tools/jetty/` 目錄下最新版本的 `jetty-home-*.zip`；若該目錄為空，則自動連線至 `https://jetty.org/download.html`（含 Maven Central 備援）抓取並下載最新版 Jetty 12。
- **Maven 版本號與頁尾顯示修正 (`v3.01`)**：將 `pom.xml`、`docs-core/pom.xml`、`docs-web-common/pom.xml` 與 `docs-web/pom.xml` 的 `<version>` 統一更新為 `3.01`，使頁尾正確顯示 `v3.01`。
- **16 國語系翻譯完整性修復**：修正 `zh_CN.json`（`download`、`rename`、`yes`、`tag.created_by`、`document.edit.allow_download_help`）與 `zh_TW.json`（`yes`、`group_used_*`、`base_dn`）殘留英文之項目，補齊全部 16 國語系的外掛管理與隱藏標籤翻譯，並將 `document.view.content.html` 檔案清單模式表頭（`Filename`、`Type`、`Size`、`Version`）改為多語系變數。
- **頁尾巴西葡萄牙語 (`pt_BR`) 顯示修復**：於 `index.html` 語系選單補上 `<span ng-switch-when="pt_BR">Português (Brasil)</span>`，解決切換後只剩倒三角形、語言名稱消失的問題。

---

## [v2.08] - 2026-11-17

> **基準點**: `v2.07` (`34b41713`) ➜ `v2.08`

### 新增功能 (Added)
- **單一標籤專注檢視模式（`#/tag/:id?focus`）**：
  - 於 `tag.html` 左側標籤樹工具列「匯出報表」左邊新增 **「專注此標籤／顯示全部」** 切換按鈕與 **「於新分頁專注開啟」** 連結，支援透過 `?focus=<tagId>` 在專注子樹內自由瀏覽子標籤、文件與預覽檔案。
- **可擴充 AI 視覺辨識 OCR 與 PDF 逐頁智慧偵測（`OcrService`、`OllamaOcrProvider`、`OpenAiCompatibleOcrProvider`、`TesseractOcrProvider`）**：
  - 將 `FileUtil.ocrFile` 重構為策略模式（`OcrProvider`／`OcrService`），未來新增其他 AI 或雲端辨識服務時無須修改文件與圖片處理核心。
  - 內建支援 **Ollama Vision**（`/api/chat` 與 `/api/tags`）與 **OpenAI 相容 Vision API**（`/v1/chat/completions` 與 `/v1/models`，支援 Bearer API Key，可對接 vLLM、LM Studio、llama.cpp、OpenAI、Gemini 等），送圖長邊自動縮放至 ≤1536px 以降低 VRAM／記憶體消耗並預防 OOM。
  - 強化 `TesseractOcrProvider`，於 Windows 環境未將 `tesseract` 加入 `PATH` 時自動偵測預設安裝路徑（Linux／Docker 維持直接走系統 `PATH`），並支援自訂執行檔路徑。
  - 升級 `PdfFormatHandler` 為**逐頁文字品質偵測**（自動剔除空白頁、純頁碼雜訊與 `\uFFFD` 亂碼頁），乾淨的內嵌文字頁直接沿用、無效或純圖頁自動送交 OCR；另提供「強制所有 PDF 頁面使用 AI OCR」開關，並在 AI OCR 失敗（如 Ollama OOM）時依序自動降級為 Tesseract 與 PDF 內嵌文字提取雙重保底。
  - 修復在「新增文件」尚未存檔前上傳檔案（`language == null`）時 `FileResource.add`／`PdfFormatHandler`／`ImageFormatHandler` 跳過 OCR 的問題，改以 `ConfigType.DEFAULT_LANGUAGE` 補位。
  - 於「一般設定」新增 OCR 引擎切換、測試連線／讀取模型清單（`POST /api/app/ocr/config`、`POST /api/app/ocr/test`）與完整 16 國語系翻譯。
- **巴西葡萄牙語（`pt_BR`）介面語系** — 參照上游議題 [`sismics/docs#779`](https://github.com/sismics/docs/issues/779)：
  - 新增符合巴西葡萄牙語語法與慣用詞彙的 `pt_BR.json` 及地區格式 `angular-locale_pt_BR.js`，於 `docs/app.js`、`share/app.js` 與 `LocaleUtil.java` 註冊，並於語系切換選單加入 `Português (Brasil)`。
- **停用帳號搜尋權限過濾與管理者刪除線顯示**：
  - 更新 `UserCriteria`／`UserDao.findByCriteria`、`UserResource.list` 與 `AclResource.targetList`，非管理員無法搜尋或列出已停用帳號；管理員仍可檢索並於 `usergroup.html`、`Acl.js`、`settings.group.edit.html` 與 `document.html` 以刪除線樣式區別標示。
- **FormosaBearV 台灣黑熊吉祥物 Logo 改版與設計理念（`logo.png`、`title.png`、`icons/*`）**：
  - **設計理念**：為擺脫市面上常見扁平大頭黑熊圖示容易撞臉的問題，重新將品牌核心「台灣意象 × 知識典藏與檢索」融入視覺敘事——描繪一隻戴著金色圓框老學究眼鏡的**台灣黑熊**側影（保留胸前標誌性白色 V 字），正踏上木梯從書架高處取下一本亮橘黃色書籍。同時考量 32×32～64×64 導覽列與 PWA 小圖示的可讀性，刻意將構圖極簡化為「單條書架橫線、單本亮色書、兩階粗木梯與放大比例的黑熊主體」，兼顧故事性與小尺寸辨識度。
- **頁尾版本號與專案連結優化**：
  - 移除 `index.html` 與 `share.html` 頁尾 `API 說明文件` 連結，並將 `v{{ app.current_version }}` 設為連往 `https://github.com/kafeiou/VBear-Docs` 的外部連結。
- **垃圾桶功能（`#/trash` 與 `/api/trash`）**：
  - 將系統軟刪除暫存機制（`ConfigType.FILE_DELETE` / `delete/storage/`）與全新「垃圾桶」管理介面（`#/trash`）及 REST API（`TrashResource`）完整打通。
  - 支援分頁檢視「已刪除的文件」與「已刪除的檔案」（單獨被刪除的附件或歷史版本），提供一鍵還原、單筆永久刪除與「清空垃圾桶」（`DELETE /api/trash/empty`），並支援管理員切換檢視全系統所有使用者的垃圾桶項目。
  - 內建還原防呆機制：檢查儲存空間配額（`QuotaReached`）、重複檔名限制（`FileNameDuplicate`）、母文件是否仍在垃圾桶中（`ParentDocumentInTrash`），以及自動重整檔案版本序列。
  - 新增 `AuditLogType.RESTORE` 稽核類型，還原文件或檔案時於最新動態顯示「文件 還原」／「檔案 還原」。
  - 調整頂部導覽列順序為：**「標籤」 -> 「標籤管理」 -> 「文件管理」 -> 「垃圾桶」**。
- **`.txt`、`.md`、`.html` 原生預覽與防偽浮水印 + 巨型檔案記憶體保護機制**：
  - 新增視窗內分段串流預覽 API（`GET /api/file/{id}/text`），支援 Markdown（`.md` 排版渲染）、HTML（`.html` 透過無腳本 `sandbox=""` 安全沙盒渲染，阻絕 XSS）與純文字（`.txt` / `.csv`）視窗內直接預覽、超大檔案分頁翻閱、排版／原始碼／擷取文字視圖切換、依下載權限連動文字選取複製限制，以及全程覆蓋防偽浮水印。
  - 更新 `TextPlainFormatHandler` 採用內建 `Noto Sans CJK TC` 中文字型與 4 KB 邊界讀取產生第 1 頁縮圖，並透過 `Jsoup` 擷取 HTML 純文字供全文檢索。
  - 更新 `PdfFormatHandler` 與 `PdfUtil` 全面採用 `MemoryUsageSetting.setupMixed(50MB)` 磁碟暫存緩衝，確保上千頁巨型 PDF 預覽與處理不會耗盡 JVM 記憶體。
- **群組可見範圍控管與自我權限移除防呆（`GroupResource`, `AclResource`, `ConfigType.GROUP_VIEW_ALL`）**：
  - 新增自我鎖定防呆：禁止使用者於群組移除自己（`CannotRemoveSelfFromGroup`）、禁止更名或刪除內建系統群組 `administrators` 與 `tag_editor`（`ProtectedGroupName`），並禁止非系統管理員在標籤／文件 ACL 中誤刪自己帳號或自己所屬群組的權限（`CannotRemoveOwnAcl`）。
  - 限制 `GET /api/group` 與 `GET /api/group/{name}`：永遠禁止 `guest` 訪客查看群組與成員，一般使用者預設僅能查看自己所屬群組與成員。
  - 於「設定 ➜ 一般設定」新增全域開關（`POST /api/app/group_view_all`），管理員可依需求開啟「允許查看非自己所屬群組的成員」。

### 安全性修正 (Security)
- **修復 `tag_editor` 群組誤授 `ADMIN` 權限之提權漏洞（`dbupdate-043-0.sql`）**：
  - 移除 `tag_editor` 群組原本錯誤綁定的 `GRP_IDROLE_C = 'admin'` 角色，確保僅加入 `tag_editor` 的一般帳號不會再繼承 `BaseFunction.ADMIN` 最高系統管理員權限（可編輯 `administrators` 或修改系統設定），同時保留其原有的「標籤管理」與「檔案靜默抽換」權限，並於 `GroupResource` 明確保護 `tag_editor` 不被刪除。

### 問題修正 (Fixed)
- **修復暫存檔清理 `NoSuchFileException` 例外（`FileService.deleteTemporaryFiles`）**：
  - 改用 `Files.deleteIfExists` 並將 `referenceSet.remove(ref)` 置於 `finally` 區塊，避免 OCR 或檔案處理器提早刪除暫存檔時造成背景排程噴錯。

---

## [v2.07] - 2026-11-15

> **基準點**: `v2.06` (`f52d698f`) ➜ `v2.07`

### 新增功能 (Added)
- **使用者顯示名稱（`name`）與 LDAP 姓名屬性整合（`dbupdate-042-0.sql`）**：
  - `T_USER` 新增選填顯示名稱欄位（`USE_NAME_C`，最長 100 字元），支援管理員於「設定 ➜ 使用者」及所有登入使用者（含 LDAP 帳號）於「設定 ➜ 個人帳號」自行維護。
  - `T_LDAP_CONFIG` 新增可自訂之預設姓名屬性（`LDC_DEFAULT_NAMEATTR_C`，預設 `cn`），LDAP 登入時依序讀取 `設定屬性 -> displayName -> cn`，並僅於首次建帳或目前 `name` 為空時填入。
  - 導覽列、文件／標籤建立者、協編者、留言、已授權 ACL／群組、Audit Log 顯示乾淨的 `name` 並搭配 `uib-tooltip` 即時氣泡顯示帳號代號；標籤與文件建立者氣泡、人員挑選選單（支援以姓名或代號雙向搜尋）與預覽浮水印則顯示 `name (username)`。
  - 於「設定 ➜ 個人帳號」新增文件建立時間格式自訂選項（預設 `yyyy-MM-dd HH:mm`、可切換 `yyyy-MM-dd` 或相對時間）。
  - 補齊並完成全部 15 種支援語系之翻譯。

### 安全性修正 (Security)
- **修復分享 ID 偽造漏洞 (`CVE-2026-50885` / `CWE-284`)** — 參照上游議題 [`sismics/docs#792`](https://github.com/sismics/docs/issues/792)（由 `@vmario89` 回報）：
  - 更新 `BaseResource.getTargetIdList(String shareId)`，在將 `shareId` 加入 ACL 目標清單前先透過 `ShareDao.getActiveById(shareId)` 驗證分享是否存在且有效，防止偽造 `share` 參數繞過文件與檔案讀取權限檢查。
  - 新增回歸測試 `TestShareResource.testShareSpoofingBlocked`。
- **強制檔案更新與刪除需具備 `WRITE` 權限 (`CVE-2025-11853` / `CWE-266`, `CWE-284`)** — 參照上游議題 [`sismics/docs#792`](https://github.com/sismics/docs/issues/792)（由 `@vmario89` 回報）：
  - 更新 `FileResource.delete`（`DELETE /api/file/{id}`），刪除關聯至文件之檔案時強制檢查所屬文件的 `PermType.WRITE` 權限。
  - 更新 `FileResource.update`（`POST /api/file/{id}`），將檔案附加或移動至其他 `document_id` 時強制檢查目標文件的 `PermType.WRITE` 權限。
  - 新增回歸測試 `TestFileResource.testFileWritePermissionEnforced`。
- **安全政策與自動化靜態／動態掃描**：
  - 新增 `SECURITY.md`，說明支援版本（`2.07+`）與 GitHub 私人漏洞回報管道。
  - 新增 `.github/workflows/codeql.yml`，啟用 GitHub CodeQL（`java-kotlin` 與 `javascript-typescript`）靜態安全掃描。
  - 新增 `.github/workflows/dast.yml`，排程／手動對 Jetty 實例執行 OWASP ZAP Baseline DAST 動態基準掃描。

### 問題修正 (Fixed)
- **標籤管理父標籤下拉選單自動收合與過濾修正（`Tag.js`、`tag.admin.html`、`TagEdit.js`、`tag.edit.html`）**：
  - 改用物件屬性（`parentSelector.open`、`parentSelector.search` 與 `editParentSelector`）修正 AngularJS `ng-if` 子作用域遮蔽問題，點選第二層等父標籤後選單會自動收合，不再遮擋下方的「新增」按鈕；同時修正 `| filter:` 多餘參數衝突以維持樹狀過濾正常運作。

---

## [v2.06] - 2026-11-14

> **基準版本**: `v2.05` (`5559ea20`) ➜ `v2.06`

### ✨ 新增功能與系統改進 (New Features & System Improvements)
- **階層式標籤報表與歸檔匯出**：
  - 新增 [TagReportService.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/service/TagReportService.java)、[tag_report.ftl](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/resources/tag_report.ftl) 及 [TagResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/TagResource.java) 匯出端點（`GET /api/tag/{id}/export`、`/export/preview`），支援匯出 PDF、HTML、Excel（`.xlsx`）與 JSON ZIP 壓縮歸檔（ZIP 內附英文 `README.md`）。
  - 新增標籤匯出對話框（[ModalTagExport.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/tag/ModalTagExport.js)、[tag.export.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/docs/tag.export.html)），支援選擇英文（`en`）、繁體中文（`zh_TW`）或簡體中文（`zh_CN`）報表語系。
- **公開分享匯出控制與文件 PDF 匯出權限控管 (DB v40)**：
  - 透過 [dbupdate-040-0.sql](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/resources/db/update/dbupdate-040-0.sql) 於 `T_SHARE` 新增 `SHA_ALLOW_EXPORT_B`（`allow_export`）欄位，並整合至 [ShareResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/ShareResource.java)、[DocumentModalShare.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/document/DocumentModalShare.js) 與 [share.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/share/share.html)。
  - 於 [DocumentResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/DocumentResource.java)（`GET /api/document/{id}/pdf`）與 [FileResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/FileResource.java) 強制檢查下載／匯出授權。
- **LDAP 支援 STARTTLS / LDAPS 協定與連線測試功能 (DB v41)**（上游 Issue [sismics/docs#788](https://github.com/sismics/docs/issues/788)、[sismics/docs#789](https://github.com/sismics/docs/issues/789)，感謝 [@Strongleong](https://github.com/Strongleong) 與 [@Iweisc](https://github.com/Iweisc)）：
  - 透過 [dbupdate-041-0.sql](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/resources/db/update/dbupdate-041-0.sql) 於 `T_LDAP_CONFIG` 新增 `LDC_PROTOCOL_C` 欄位，並更新 [LdapAuthenticationHandler.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/util/authentication/LdapAuthenticationHandler.java) 支援 `LDAP`、`LDAPS` 與 `STARTTLS`。
  - 於 [AppResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/AppResource.java) 新增 `POST /api/app/config_ldap/test` 端點，並於 [SettingsLdap.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/settings/SettingsLdap.js) / [settings.ldap.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/docs/settings.ldap.html) 提供一鍵連線測試按鈕。
- **可攜版打包腳本版本自動偵測**：
  - 更新 [package-portable.ps1](file:///W:/developer/project/github/VBear-Docs/scripts/package-portable.ps1) 自動從根目錄 `pom.xml` 讀取 `<version>`，不再寫死版本號。
- **新增塞爾維亞語（`sr`）完整語系與 OCR 支援**（上游 Issue [sismics/docs#790](https://github.com/sismics/docs/issues/790)，感謝 [@MilosQL](https://github.com/MilosQL) 貢獻）：
  - 匯入塞爾維亞語系檔（[sr.json](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/locale/sr.json)、[angular-locale_sr.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/locale/angular-locale_sr.js)）並補齊 FormosaBearV 全部翻譯鍵值（與 `en.json` 100% 對齊），同時於 [angular.timeago.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/lib/angular.timeago.js) 新增 `sr` 相對時間字典。
  - 於 [app.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/app.js)、[share/app.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/share/app.js)、[index.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/index.html) 與 [share.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/share.html) 註冊 `sr` 語系選單，並於 [Constants.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/constant/Constants.java)、[LocaleUtil.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/util/LocaleUtil.java) 與 [Dockerfile](file:///W:/developer/project/github/VBear-Docs/Dockerfile) 補上 `srp` / `srp_latn`（`tesseract-ocr-srp`、`tesseract-ocr-srp-latn`）OCR 支援。

### 🐛 錯誤修復 (Bug Fixes)
- **修復 PostgreSQL 環境啟用 `HeaderBasedSecurityFilter` 時因 `null` Token 導致 `/api/user` 崩潰問題**（上游 Issue [sismics/docs#786](https://github.com/sismics/docs/issues/786)，感謝 [@fmaass](https://github.com/fmaass) 回報）：
  - 於 [AuthenticationTokenDao.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/dao/AuthenticationTokenDao.java) 之 `updateLastConnectionDate(String id)` 與 `deleteByUserId(String userId, String id)` 加入 `null`／空字串防呆檢查，避免在 PostgreSQL 執行原生 SQL 時傳入未定型 `null`（`bytea`）參數引發 `PSQLException: ERROR: operator does not exist: character varying = bytea`。
  - 於 [UserResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/UserResource.java) 的 `GET /api/user` 與 `DELETE /api/user/session` 補上檢查：當請求未攜帶 `auth_token` Cookie（例如使用 `HeaderBasedSecurityFilter` 驗證）時，跳過 `updateLastConnectionDate` 並改呼叫單參數 `deleteByUserId(principal.getId())`。
  - 於 [TestAuthenticationTokenDao.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/test/java/com/sismics/docs/core/dao/TestAuthenticationTokenDao.java) 與 [TestSecurity.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/test/java/com/sismics/docs/rest/TestSecurity.java) 補上對應單元測試與 REST 迴歸測試。
- **修復文件日期搜尋條件之客戶端時區偏移問題**（上游 Issue [sismics/docs#803](https://github.com/sismics/docs/issues/803)）：
  - 更新 [DocumentSearchCriteriaUtil.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/util/DocumentSearchCriteriaUtil.java) 與 [Document.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/document/Document.js)，於 `at:` / `after:` / `before:` 日期篩選條件中套用客戶端時區偏移量（`tz_offset`）。
- **修復 PostgreSQL 環境下 `/api/tag/list` `SELECT DISTINCT` 排序語法錯誤**：
  - 於 [TagDao.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/dao/TagDao.java) 的 `findByCriteria` 中，將 `coalesce(t.TAG_ORDER_N, 999999999) as c8` 補入 `SELECT DISTINCT` 清單，修復 PostgreSQL 執行標籤列表查詢時報錯 `ERROR: for SELECT DISTINCT, ORDER BY expressions must appear in select list`（連帶導致前端標籤管理無法顯示新增標籤區塊）的問題。

---

## [v2.05] - 2026-11-12

> **基準版本**: `v2.04` (`3462d002`) ➜ `v2.05`

### ✨ 新增功能與系統改進 (New Features & System Improvements)
- **多組 LDAP 企業目錄驗證與優先順序自動備援 (`T_LDAP_CONFIG`, DB v39)**：
  - 透過 [dbupdate-039-0.sql](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/resources/db/update/dbupdate-039-0.sql) 建立 `T_LDAP_CONFIG` 資料表，並新增 [LdapConfig.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/model/jpa/LdapConfig.java) 實體與 [LdapConfigDao.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/dao/LdapConfigDao.java)；升級時自動將 `T_CONFIG` 既有單一 LDAP 設定無縫遷移至 `T_LDAP_CONFIG`，同時納入 [BackupService.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/service/BackupService.java) 完整系統備份與還原流程。
  - 重構 [LdapAuthenticationHandler.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/util/authentication/LdapAuthenticationHandler.java) 支援依優先順序（`LDC_ORDER_N`）逐一對已啟用的 LDAP 伺服器進行連線與驗證；當特定伺服器查無帳號、密碼不符或連線逾時，自動切換至下一順位的 LDAP 伺服器繼續嘗試，同時完整保留 RFC 4515 特殊字元轉義防護與停用帳號攔截機制。
  - 擴充 [AppResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/AppResource.java) 之 `GET /api/app/config_ldap` 與 `POST /api/app/config_ldap`，支援多組伺服器陣列（`servers` / `servers_json`）讀寫，並向下相容舊版單一伺服器表單參數。
  - 全新設計「設定 > LDAP 驗證」管理介面（[settings.ldap.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/docs/settings.ldap.html)、[SettingsLdap.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/settings/SettingsLdap.js)），支援新增、編輯、獨立啟用／停用、上下調整驗證優先順序（`#1`、`#2`…）及刪除多組 LDAP 伺服器。
- **文件線上預覽動態浮水印覆蓋層與可配置英文日期格式 (`PREVIEW_WATERMARK_ENABLED` & `PREVIEW_WATERMARK_DATE_FORMAT`)**：
  - 於 [ConfigType.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/constant/ConfigType.java) 與 [ConfigUtil.java](file:///W:/developer/project/github/VBear-Docs/docs-core/src/main/java/com/sismics/docs/core/util/ConfigUtil.java) 新增浮水印啟用開關與日期格式設定，並於 [AppResource.java](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/java/com/sismics/docs/rest/resource/AppResource.java) 擴充 `GET /api/app` 回傳欄位與 `POST /api/app/config_watermark` 管理端點。
  - 於內部預覽與外部公開分享預覽頁面（[FileModalView.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/document/FileModalView.js)、[file.view.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/docs/file.view.html)）的 PDF 互動式逐頁畫布與圖片預覽上方，疊加不阻擋滑鼠操作（`pointer-events: none`）的半透明斜向重複平鋪 SVG 浮水印覆蓋層。
  - 浮水印內容自動顯示「當前登入使用者帳號 + 英文格式日期」（未登入之公開分享頁面顯示 `Guest`），無論瀏覽器語系為何，日期與月份名稱一律強制以英文（`en-US`）格式化輸出；並於「設定 > 一般設定」（[settings.config.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/docs/settings.config.html)、[SettingsConfig.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/settings/SettingsConfig.js)）提供開關切換、常用英文日期格式快速套用按鈕（如 `dd MMM yyyy`、`MMM dd, yyyy`、`yyyy-MM-dd`、`dd MMMM yyyy HH:mm`）與即時預覽。
- **新增日文（`ja`）與越南文（`vi`）完整語系支援**：
  - 新增日文（[ja.json](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/locale/ja.json)、[angular-locale_ja.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/locale/angular-locale_ja.js)）與越南文（[vi.json](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/locale/vi.json)、[angular-locale_vi.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/locale/angular-locale_vi.js)）全翻譯語系包，達成 100% 翻譯鍵值覆蓋（共 723 個鍵值，零缺漏）。
  - 於前端主程式與公開分享頁面（[app.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/app.js)、[share/app.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/share/app.js)）註冊 `ja` 與 `vi` 可用語系鍵及瀏覽器語系自動偵測對應規則。
  - 於登入頁面與分享頁面（[index.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/index.html)、[share.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/share.html)）之語言切換選單新增「日本語」與「Tiếng Việt」。
  - 於 [angular.timeago.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/lib/angular.timeago.js) 擴充日文與越南文相對時間字串對應字典。
- **頁尾超連結品牌網址與台灣玉山登入背景圖片更新**：
  - 更新全數 14 個語系檔中的 `footer_sismics` 屬性，超連結網址全面替換為 `https://kafeiou.pw`。
  - 將預設登入頁面背景圖片（[background.jpg](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/resources/image/background.jpg)）替換為台灣玉山北峰實景風景照（作品：*Deep blue sky over Yushan North Peak.jpg*，攝影：Moran Tsai；出處：[Wikimedia Commons](https://commons.wikimedia.org/wiki/File:Deep_blue_sky_over_Yushan_North_Peak.jpg)／[Flickr](https://www.flickr.com/photos/moran1029/48890432256/)，授權：[CC0 1.0 通用公眾領域貢獻宣告](https://creativecommons.org/publicdomain/zero/1.0/)）。
- **維護與專案清理**：
  - 移除已無使用的快照建置產物 `build/docs-NoFileEncrypt_1.12-SNAPSHOT.war`。

### 🐛 錯誤修復 (Bug Fixes)
- **個人帳號與使用者管理密碼修改修復**：
  - 修復 [SettingsAccount.js](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/app/docs/controller/settings/SettingsAccount.js) 未初始化 `$scope.user = {}`，導致表單被 `ng-if` 包裹時建立獨立子作用域，向 `POST /api/user` 發送空封包並造成後端未實際寫入新密碼（但仍回傳成功）的重大問題。
  - 於個人帳號設定（[settings.account.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/docs/settings.account.html)）與使用者編輯（[settings.user.edit.html](file:///W:/developer/project/github/VBear-Docs/docs-web/src/main/webapp/src/partial/docs/settings.user.edit.html)）表單補齊 `ng-submit`，支援在密碼輸入框按下 Enter 鍵直接觸發送出。
  - 補齊儲存成功後的表單狀態重設（`$setPristine()`）與後端錯誤回傳提示，消除輸入框變紅誤導並確保操作反饋明確。

---

## [v2.04] - 2026-11-11

> **基準版本**: `v2.03` (`1a8bd912`) ➜ `v2.04`

### ✨ 新增功能與系統改進 (New Features & System Improvements)
- **文件下載權限管控矩陣 (`DOC_ALLOW_DOWNLOAD_B`, DB v37)** (`ea6d5ba9`, `95d3d14c`)：
  - 透過 [dbupdate-037-0.sql](file:///W:/developer/project/github/teedydocs/docs-core/src/main/resources/db/update/dbupdate-037-0.sql) 於 `T_DOCUMENT` 新增 `DOC_ALLOW_DOWNLOAD_B` 欄位（預設 `TRUE`）。
  - 支援文件建立者、具備文件編輯權限者、具備該文件所掛載任一標籤編輯權限者以及 `admin` 獨立切換每份文件的「允許下載檔案」開關。
  - 於單檔下載（`GET /api/file/{id}/data` 未帶 `size` 參數）、批次打包下載（`GET /api/file/zip`）與前端介面（`canDownload`）全面實施統一的下載授權矩陣，防止未獲授權之唯讀使用者外流原始檔案，同時完整保留線上翻頁預覽與縮圖檢視能力。
- **員工離職帳號停用安全防護與資產／權限一鍵交接 (`POST /api/user/{username}/transfer`)**：
  - **停用即時撤銷連線與登入阻擋**：停用帳號時立即清除該帳號所有登入 Token（`AuthenticationTokenDao.deleteByUserId`），並於 [TokenBasedSecurityFilter.java](file:///W:/developer/project/github/teedydocs/docs-web-common/src/main/java/com/sismics/util/filter/TokenBasedSecurityFilter.java) 及 [LdapAuthenticationHandler.java](file:///W:/developer/project/github/teedydocs/docs-core/src/main/java/com/sismics/docs/core/util/authentication/LdapAuthenticationHandler.java) 攔截已停用帳號，同時自 ACL 權限指派搜尋清單中自動隱藏（`UserCriteria.active`）。
  - **名下資產統計與防誤刪保護**：`GET /api/user/{username}` 回傳使用者名下文件數（`owned_document_count`）、標籤數（`owned_tag_count`）與檔案數（`owned_file_count`）；若名下仍有資產則禁止直接刪除帳號（回傳 `UserHasAssets`），並鎖定前端刪除按鈕以防止誤刪。
  - **資產與 ACL 權限一鍵交接**：於使用者管理頁面提供一鍵移轉功能，將原帳號名下所有文件（`DocumentDao.transferOwnership`）、標籤（`TagDao.transferOwnership`）、實體加密檔案與配額統計（`FileUtil.transferFileStorage`、`FileDao.transferOwnership`）、待簽核工作流步驟（`RouteStepDao.transferActiveSteps`），以及**所有獲授之 ACL 存取／編輯權限**（`AclDao.copyUserAcls`，包含由 `admin` 或他人授予的標籤與文件權限）一併移轉與複製給接手人。
- **自訂檔案版本標記 (`FIL_VERSION_LABEL_C`, DB v38) 與歷史版本介面強化**：
  - 透過 [dbupdate-038-0.sql](file:///W:/developer/project/github/teedydocs/docs-core/src/main/resources/db/update/dbupdate-038-0.sql) 於 `T_FILE` 新增 `FIL_VERSION_LABEL_C varchar(50)` 欄位；既有檔案自動保留 `1.0`、`2.0` 標記，新上傳檔案與新版本預設為空白（`null`），讓使用者可自由填入版本文字（如 `001`、`v1.2-draft`、`Rev.A`）。
  - 網格／標籤卡片檢視僅在有填寫版本標記時顯示 `({{ file.version_label }})`，清單檢視直接顯示 `{{ file.version_label }}`，未填寫時保持留白。
  - 重新設計歷史版本對話框（[file.versions.html](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/partial/docs/file.versions.html)、[ModalFileVersions.js](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/app/docs/controller/ModalFileVersions.js)）：改由最新至最舊排序（`orderBy: '-version'`），新增 `#序號`、「目前版本」徽章、精確至秒的完整時間（`yyyy-MM-dd HH:mm:ss`），以及列內即時修改版本標記與儲存按鈕。
  - 於「設定 > 我的帳號」（[settings.account.html](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/partial/docs/settings.account.html)）與「設定 > 一般設定」（[settings.config.html](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/partial/docs/settings.config.html)）新增歷史版本「類型」與「建立日期」欄位顯示開關（預設隱藏，可隨時開啟）。
- **無上限個人儲存配額 (`0` = 無上限)** (`ea6d5ba9`)：
  - 更新 [FileUtil.java](file:///W:/developer/project/github/teedydocs/docs-core/src/main/java/com/sismics/docs/core/util/FileUtil.java) 與使用者管理介面，支援將儲存空間配額設為 `0` 代表無容量限制。
- **全域標籤建立者懸停提示 (`getTagTooltip`)**：
  - 於 [app.js](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/app/docs/app.js) 新增全域 `$rootScope.getTagTooltip(tag)` 並綁定至 [SelectTag.js](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/app/docs/directive/SelectTag.js)，在標籤管理、標籤檢視、文件列表／內頁及標籤選擇器懸停時皆會顯示 `建立者：<帳號>`。
- **權限指派 (`<acl-edit>`) 下拉選單**：
  - 升級 [directive.acledit.html](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/partial/docs/directive.acledit.html) 與 [AclEdit.js](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/app/docs/directive/AclEdit.js)，支援零字元觸發候選清單（`typeahead-min-length="0"`）與下拉展開按鈕，指派標籤、文件或審核流程權限時可直接點選人員與群組。

### 🐛 問題修復 (Bug Fixes)
- **修復新增「可編輯 (`READWRITE`)」直接權限漏寫問題**：於 [AclResource.java](file:///W:/developer/project/github/teedydocs/docs-web/src/main/java/com/sismics/docs/rest/resource/AclResource.java) 改用 [AclDao.java](file:///W:/developer/project/github/teedydocs/docs-core/src/main/java/com/sismics/docs/core/dao/AclDao.java) 之 `hasDirectAcl` 檢查，確保前端同時送出 `READ` 與 `WRITE` 時不會因既有繼承或建立者權限而略過直接 ACL 紀錄。
- **修復儲存配額單位重複換算與面板跳離問題**：修正使用者管理頁面重新載入帳號時 Byte/MB 重複相除的問題，並於儲存使用者或群組後保持編輯面板開啟。
- **修復輸入框群組按鈕文字無法顯示問題**：修正 [main.less](file:///W:/developer/project/github/teedydocs/docs-web/src/main/webapp/src/style/main.less) 中 `.input-group-btn > .btn` 因繼承 Bootstrap `font-size: 0` 與 `1em` 導致按鈕文字變為 `0px` 的問題。

---

## [v2.03] - 2026-11-10

> **基準版本**: Git Tag `2.02` (`53cc6936`) ➜ `v2.03`

### 🛡️ 安全漏洞防護 (Security Hardening)
- **CWE-90: LDAP Injection 漏洞修復** (`0f464186` / [Issue #797](https://github.com/sismics/docs/issues/797))
  - **問題描述**：啟用 LDAP 身分驗證時，使用者登入輸入之帳號名稱原先直接以 `String.replace()` 填入 LDAP 搜尋過濾器，缺乏字元轉義。攻擊者可傳入 `username=*` 將過濾式擴展為 `(uid=*)`，進而匹配目錄中所有項目，並在密碼符合時以任意使用者身分登入。
  - **修復內容**：
    - 引入 RFC 4515 標準之 `FilterEncoder.encodeFilterValue()`，嚴格轉義 LDAP 特殊元字元（反斜線 `\`、星號 `*`、括號 `()` 與 NUL 字元）。
    - 於 `UserResource` 登入端點加入 `validateUsername()` 格式校驗作為縱深防禦措施，限制帳號格式僅允許 `[a-zA-Z0-9_@.-]+`。
- **gh-2432: 前端 jQuery 跨站腳本 (XSS) 潛在風險緩解** (`cb09c3c8` / upstream `ee172985`)
  - 修復 `docs-web/src/main/webapp/src/lib/jquery.js` 中對特定 HTML 標籤內容解析之潛在 XSS 漏洞。
- **CWE-79: 儲存型 XSS (Stored XSS) 檔案下載與 MIME 混淆防禦** (`05fb4474` / [Issue #796](https://github.com/sismics/docs/issues/796))
  - **問題描述**：使用者上傳惡意主動式檔案（如包含 JavaScript 的 HTML、SVG、XHTML）後，若瀏覽器在同源環境下 inline 渲染，可造成儲存型 XSS 攻擊；且 `auth_token` 原先未具備 HttpOnly 屬性，易遭 `document.cookie` 讀取洩漏。
  - **修復內容**：
    - 在 [FileResource.java](file:///W:/developer/project/github/teedydocs/docs-web/src/main/java/com/sismics/docs/rest/resource/FileResource.java) 引入 `isActiveMime()` 工具方法，自動辨識主動式 MIME 類型（`text/html`、`image/svg+xml`、`text/xml`、`application/xhtml+xml` 等）。
    - 針對主動式檔案下載，強制將 MIME 類型重映射為 `application/octet-stream`，並強制宣告 `Content-Disposition: attachment`。
    - 加入安全回應標頭 `X-Content-Type-Options: nosniff`，禁止瀏覽器自動進行 MIME 嗅探。
    - 全面加入防快取標頭 (`Cache-Control: private, no-cache, no-store`)，避免敏感檔案快取。
    - 全面相容 RFC 5987 / RFC 6266 標準，導入 `filename*=UTF-8''` 國際化檔名編碼，徹底解決跨瀏覽器與跨平台（Windows/Linux/macOS）下載非 ASCII 中文字元檔名之亂碼問題。
- **預設管理員憑證強化 (Default Credential Hardening)**
  - 系統初次安裝之預設管理員密碼自弱密碼 `admin` 全面升級為高強度預設密碼 `superSecure`。
  - 資料庫初始化腳本 [dbupdate-000-0.sql](file:///W:/developer/project/github/teedydocs/docs-core/src/main/resources/db/update/dbupdate-000-0.sql) 更新為 10 輪 BCrypt 雜湊值（`$2a$10$iGnrUPOrJfn.cowMyfrSfOow5vD0nxHK8JAyIfxbztA8RtLL/IhmC`）。
  - 同步更新系統常數 [Constants.java](file:///W:/developer/project/github/teedydocs/docs-core/src/main/java/com/sismics/docs/core/constant/Constants.java#L23)、自動化測試套件與五國語言說明手冊。
- **LDAP 認證來源標記與雙重密碼後門阻絕 (Authentication Source Tagging & Dual-Password Prevention)**
  - **問題描述**：LDAP 帳號若透過管理員或特定 API 設置了本地密碼，會造成該帳號同時接受 LDAP 密碼與本地密碼登入，形成「雙密碼同時有效」之後門與身分驗證混淆風險。
  - **修復內容**：
    - 在 `T_USER` 表新增 `USE_AUTH_SOURCE_C varchar(20) default 'INTERNAL'` 欄位（資料庫版本升級為 36：[dbupdate-036-0.sql](file:///W:/developer/project/github/teedydocs/docs-core/src/main/resources/db/update/dbupdate-036-0.sql)）。
    - 建立四道防禦縱深：
      1. [InternalAuthenticationHandler.java](file:///W:/developer/project/github/teedydocs/docs-core/src/main/java/com/sismics/docs/core/util/authentication/InternalAuthenticationHandler.java)：凡帳號標記為 `LDAP`，直接拒絕本地密碼驗證。
      2. [LdapAuthenticationHandler.java](file:///W:/developer/project/github/teedydocs/docs-core/src/main/java/com/sismics/docs/core/util/authentication/LdapAuthenticationHandler.java)：LDAP 驗證成功時自動標記帳號認證來源為 `LDAP`；`admin` 帳號永遠鎖定為 `INTERNAL` 保護。
      3. [UserResource.java](file:///W:/developer/project/github/teedydocs/docs-web/src/main/java/com/sismics/docs/rest/resource/UserResource.java)：嚴格阻絕 LDAP 帳號自行修改密碼或透過「忘記密碼」申請重設信件（拋出 `LdapUserPasswordChangeForbidden` 與 `LdapUserPasswordResetForbidden`）。
      4. 管理員後台編輯支援「轉為本地帳號 (Convert to Local Account)」對話框與 API，將認證來源解綁轉為 `INTERNAL` 並重設新密碼。
    - 前端介面（帳號設定、使用者列表與編輯頁面）自動顯示 `[LDAP]` 徽章，隱藏不適用的密碼修改輸入框與重設按鈕。

### ✨ 新增功能與系統改進 (New Features & System Improvements)
- **SMTP 電子郵件傳輸強化與即時測試工具 (SMTP Enhancements & Test Tool)**：
  - **多元傳輸加密模式**：新增 `ConfigType.SMTP_SECURITY`，提供 `AUTO`（智慧自動）、`STARTTLS`、`SSL/TLS` 與 `NONE`（明文純文字）四種連線協定，相容各類公私有郵件伺服器。
  - **本機/內網無認證轉發 (Anonymous Relay)**：完整支援本機或企業內部無帳號密碼的 SMTP Relay（如 `localhost:25`、Postfix 等），留空帳號與密碼時系統自動略過憑證驗證，實現免帳密發信。
  - **後台即時發信測試工具**：在「系統設定 > SMTP 設定」新增收件信箱輸入欄位與【發送測試信】按鈕（呼叫 `POST /api/app/test_smtp`），可在儲存前即時測試 SMTP 連線、TLS 握手與郵件發送，並於畫面即時顯示成功提示或詳細錯誤訊息（包含 Socket 連線逾時與伺服器拒絕原因）。
- **全系統 12 國語言在地化文字完整補全 (Exhaustive Localization Fixes)**：
  - 徹底清查並補齊 12 國語系檔案中遺漏之 9 處關鍵翻譯鍵值（涵蓋 LDAP 狀態提示、忘記密碼錯誤訊息、帳號轉換內部認證，以及 SMTP 測試工具相關字串）。
  - 徹底修復 LDAP 使用者於帳號設定出現 `settings.account.ldap_title`、`settings.account.ldap_desc` 與忘記密碼時出現 `login.password_lost_ldap_forbidden` 之未翻譯代碼問題。
- **後台基礎網址 (Base URL) 可視化維護**：
  - 新增 `ConfigType.BASE_URL`，於「系統設定 > 一般設定」提供輸入介面，預設為 `http://localhost:8080`。
  - 徹底擺脫對作業系統環境變數 `DOCS_BASE_URL` 的強制依賴，發送信件或外部連結開箱即用。
  - 內建智慧防呆機制：自動補全 `http://` 協定，自動清除尾端多餘斜線 `/` 防止雙斜線。
- **郵件寄件者名稱 (Sender Name) 與系統品牌化**：
  - 新增 `ConfigType.SMTP_FROM_NAME`，於「系統設定 > SMTP 設定」提供自訂輸入介面，預設為 `FormosaBearV`。
  - 信件寄件者顯示名稱、郵件主旨前綴與郵件橫幅標題全面替換舊有寫死的 `Teedy`。
  - 具備智慧回退連動：優先使用 SMTP 寄件者名稱 ➔ 佈景主題系統名稱 (Theme Name) ➔ 預設 `FormosaBearV`。
- **郵件語系動態對應**：
  - 發送通知與密碼重設信件時，自動對應後台設定的系統預設語言（如繁體中文 `chi_tra` 自動對應為 `zh_TW` 語系，信件主旨為 `FormosaBearV - 請重新設置密碼`）。

### 🚀 免安裝可攜伺服器完善 (Portable Server Improvements)
- **終端訊息全面純英文化**：
  - 將 [start.bat](file:///W:/developer/project/github/teedydocs/scripts/templates/start.bat)、[stop.bat](file:///W:/developer/project/github/teedydocs/scripts/templates/stop.bat)、[start.sh](file:///W:/developer/project/github/teedydocs/scripts/templates/start.sh)、[stop.sh](file:///W:/developer/project/github/teedydocs/scripts/templates/stop.sh) 終端輸出全面改為純 ASCII 英文，徹底根除 Windows CMD 在 Big5 / CP950 編碼下的亂碼與命令執行中斷問題。
- **Windows CMD 括號語法衝突修復 (`這個時候不應有 ...。`)**：
  - 移除批次檔 `if (...)` 區塊中未轉義的括號字元，防止 CMD 解析器誤判區塊閉合而引發語法中斷。
- **嚴格 Java 21+ 檢驗機制**：
  - 移除脆弱的系統目錄盲目猜測迴圈；嚴格依序檢查 `%JAVA_HOME%\bin\java.exe` 與系統 `PATH` 中的 Java 執行檔。
  - 精確正則匹配 Java 21 及更高版本；若未檢測到合規執行階段，顯示清晰的 Adoptium OpenJDK 21 官方下載連結與環境變數設定指引。
- **Jetty 12 模組預先配置**：
  - 打包腳本 [scripts/package-portable.ps1](file:///W:/developer/project/github/teedydocs/scripts/package-portable.ps1) 與 [package-portable.sh](file:///W:/developer/project/github/teedydocs/package-portable.sh) 於組裝階段自動初始化 `start.d/ee10-deploy.ini` 與 `start.d/http.ini`，解決 `ERROR : No enabled jetty modules found!` 啟動錯誤。
- **解壓目錄自動同步**：
  - 打包腳本在產出 `target/VBear-Docs-2.03-portable.zip` 的同時，自動同步最新內容至 `target/VBear-Docs-2.03-portable/`，免除本機測試需手動解壓的繁瑣步驟。

### 🔒 相依套件安全性全面升級 (Security Vulnerability Upgrades)
- **Log4j 1.x 終止維護漏洞修復**：
  - 將專案中之 `log4j:log4j:1.2.17` 全面替換為 `ch.qos.reload4j:reload4j:1.2.25`，並將 SLF4J 橋接器升級為 `org.slf4j:slf4j-reload4j:1.7.36`。
  - 徹底消除 Log4j 1.2.17 累積之高風險 CVE 漏洞（包含 CVE-2019-17571 SocketServer RCE、CVE-2022-23307 Chainsaw、CVE-2022-23305 JDBCAppender、CVE-2022-23302 JMSSink、CVE-2021-4104 JMSAppender）。
  - 於根 `pom.xml` 中為 `subethasmtp-wiser` 增加排除條件，杜絕間接引入之 `commons-logging` 與 `log4j:1.2.12`，保證依賴樹乾淨。
- **後端核心驅動與框架升級**：
  - **Jsoup HTML 解析器**：由 `1.15.4` 升級至 `1.23.2`，修復屬性與 XSS 繞過漏洞。
  - **Apache Commons Compress**：由 `1.22` 升級至 `1.27.1`，修復 CVE-2024-26308、CVE-2024-25710、CVE-2023-42503 解壓縮 OOM 與無限迴圈 DoS。
  - **Commons IO**：由 `2.11.0` 升級至 `2.18.0`，修復 CVE-2024-47554 未受控資源消耗。
  - **Google Guava**：由 `31.1-jre` 升級至 `33.3.1-jre`，修復 CVE-2023-2976 不安全暫存目錄建立。
  - **Apache PDFBox**：由 `2.0.29` 升級至 `2.0.32`，修復 CVE-2024-34750 異常 PDF 解析 DoS。
  - **FreeMarker 範本引擎**：由 `2.3.32` 升級至 `2.3.34`，修復 CVE-2024-36779 範本注入與任意檔案讀取。
  - **Square OkHttp**：由 `4.10.0` 升級至 `4.12.0`，修復 CVE-2023-3782 憑證驗證繞過。
  - **Bouncy Castle 加密庫**：由 `bcprov-jdk15on:1.70` 全面遷移至 `bcprov-jdk18on:1.78.1`，修復 CVE-2024-29857 RSA 解析 DoS 與 CVE-2023-33201 LDAP 注入。
  - **PostgreSQL JDBC 驅動**：由 `42.6.0` 升級至 `42.7.11`。
  - **Apache Directory LDAP Client API**：由 `2.1.7` 升級至 `2.1.8`。
  - **Jersey REST Client**：由 `3.1.9` 升級至 `3.1.10`（連帶同步 Jersey 全套核心元件）。
- **前端建置工具鏈現代化與舊版命令列工具退場 (Frontend Toolchain & Deprecation)**：
  - **移除已廢棄之獨立上傳工具 `docs-importer`**：
    - 徹底移除無官方維護且依賴已封存套件 `request: ^2.83.0` 之舊版獨立 Node.js CLI 工具 `docs-importer/`。
    - 同步清理前端 UI 路由與設定選單（`settings.html`、`app.js`、`settings.fileimporter.html`）以及 11 國語言檔中之無效鍵值，消除 12 項深層無法獨立修復之歷史相依漏洞（包含 `boom`, `cryptiles`, `hawk`, `sntp`, `har-validator` 等）。
  - **前端建置核心與相依套件升級 (`docs-web`)**：
    - 將 `grunt` 自 `^1.0.1` 升級至 `^1.6.1`，修復 CVE-2020-7729（任意程式碼執行）與 CVE-2022-0436（競爭條件/任意檔案寫入）。
    - 透過 `package.json` 之 `overrides` 機制安全鎖定間接相依版本，消除高風險弱點：
      - `async`：強制升級至 `^2.6.4`，修復 CVE-2021-43138 原型污染漏洞。
      -       - `js-yaml`：強制升級至 `^3.14.1`，修復 CVE-2020-7712 原型污染漏洞。
      - `hosted-git-info`：強制升級至 `^2.8.9`，修復 CVE-2021-23362 ReDoS 弱點。
      - `underscore.string`：強制升級至 `^3.3.6`。
      - `uuid`：強制升級至 `^9.0.1`。
      - `lodash`：升級至 `4.18.1`（修復 CVE-2021-23337 命令注入與原型污染）。
      - `semver`：升級至 `5.7.3`（修復 CVE-2022-25883 ReDoS 漏洞）。
      - `qs`：升級至 `6.17.1`（修復 CVE-2022-24999 原型污染）。
      - `tough-cookie`：升級至 `4.1.4`（修復 CVE-2023-26136 原型污染）。
      - `form-data`：升級至 `4.0.6`（修復 CVE-2020-7608 標頭注入與表單安全）。
      - `minimist`：升級至 `1.2.8`（修復 CVE-2021-44906）。
      - `getobject`：升級至 `1.1.1`（修復 CVE-2020-28282）。
      - `underscore`：升級至 `1.13.8`（修復 CVE-2021-23358）。
      - `json-schema`：升級至 `0.4.0`（修復 CVE-2021-3918）。

### 📦 專案版本與產出全面升級 (Project Versioning)
- Maven POM（根模組與 `docs-core`、`docs-web-common`、`docs-web`）全面升級至 `<version>2.03</version>`。
- 前端 `package.json` 與 `package-lock.json` 更新為 `"version": "2.0.3"`。
- 後端 `config.properties`、`AppResource.java`、`BackupService.java` 全面更新至 `2.03`。
- 專案說明文件全面同步（[README.md](file:///W:/developer/project/github/teedydocs/README.md)、[README.zh-TW.md](file:///W:/developer/project/github/teedydocs/README.zh-TW.md)、[STORAGE.md](file:///W:/developer/project/github/teedydocs/STORAGE.md)、[STORAGE.zh-TW.md](file:///W:/developer/project/github/teedydocs/STORAGE.zh-TW.md)、[README.txt](file:///W:/developer/project/github/teedydocs/scripts/templates/README.txt)）。

---

## [v2.02] - 2026-11-04

> **基準版本**: Git Tag `2.01` ➜ Git Tag `2.02` (`53cc6936`)

### ✨ 新增功能 (New Features)
- **完整系統備份與還原 (Full System Backup & Restore)**：
  - 以高效串流方式即時匯出標準 ZIP 備份檔（`VBear-Docs_backup_YYYYMMDD_HHmmss.zip`），不佔用伺服器臨時硬碟空間。
  - 具備跨資料庫相容性的 ANSI SQL 資料庫匯出檔 (`dump.sql`)，支援 **H2 與 PostgreSQL** 無縫資料遷移。
  - 完整封裝實體檔案儲存區（`storage/` 與 `delete/` 目錄）與系統設定檔 (`config.json`)。
  - 具備交易復原機制 (Transactional Rollback)、Zip Slip 路徑穿越攻擊防護、高風險操作確認提示，以及還原後背景自動重建 Lucene 全文搜尋索引。
- **Office 文件多頁互動式預覽 (Multi-Page Office Document Previews)**：
  - 整合 Mozilla PDF.js 核心引擎，支援在瀏覽器中對 **PowerPoint 簡報 (`.pptx`)** 與 **Word 文件 (`.docx`, `.odt`)** 進行逐頁翻頁閱讀。
  - 背景自動產生高畫質多頁 PDF 預覽暫存 (`_pdf`)，秒開不延遲。
  - 預覽視窗內建防右鍵功能表鎖定、禁止拖曳與隱藏列印按鈕。
- **階層式標籤權限與中斷繼承 (Hierarchical Tag Permissions & Block Inheritance)**：
  - 支援子標籤自動向上繼承祖先標籤之所有讀取與寫入權限，並支援「中斷繼承」鎖定專屬權限邊界。
  - 標籤管理、標籤編輯與文件標籤彈窗全面導入**階層式樹狀下拉選擇器**，支援即時關鍵字過濾、完整路徑麵包屑與防止循環相依防呆。
- **全域禁止下載權限開關 (Hardened Download Suppression)**：
  - 系統層級禁止下載開關 (`canDownload()`)，全面貫穿文件卡片、表格清單、右鍵操作選單與標籤視圖，在維持線上逐頁閱讀的前提下徹底防堵檔案外流。
- **免 Docker 綠色免安裝可攜版打包機制 (Standalone Portable Package Builder)**：
  - 提供 `package-portable.bat` 與 `package-portable.sh`，自動將 Jetty 12 與 WAR 打包為開箱即用的 `target/VBear-Docs-2.02-portable.zip`。
  - 隔離儲存空間於本機 `data/` 目錄，內建五國語言（繁中、英、簡中、日、越）使用說明書 `README.txt`。
- **WAR 部署儲存持久化**：
  - 修正原版預設記憶體 H2 資料庫問題，確保每次 WAR 重新部署時資料庫永久寫入實體硬碟（Windows 位於 `%APPDATA%\FormosaBearV\Docs\db\docs.mv.db`，Linux 位於 `/var/docs/db/`）。

---

## [v2.01] - 2026-10-31

> **基準版本**: Teedy 1.12 ➜ `v2.01` (現代化架構重構基準版本)

### 🚀 現代化技術棧重構 (Modernization & Upgrades)
- **Java 21 (LTS)** 執行階段與編譯基準全面升級。
- **Eclipse Jetty 12.1.14 (`ee10`)** 與 **Jakarta Servlet 6.0** 容器支援。
- **Jersey 3.1.9** (Jakarta RESTful Web Services 3.1) 升級。
- **H2 Database 2.3.232** 升級，內建舊版 DDL 自動相容轉換機制 (`H2Dialect`)。
- 前端架構升級至 **AngularJS 1.8.3** 與 **jQuery 3.7.1**。
- **內建開源 Pan-CJK 字型 (`Noto Sans CJK TC`)**：開箱即用支援繁體中文、簡體中文、日文、韓文與英數排版渲染於 DOCX、PPTX、ODT 與 PDF 縮圖。
- **增強型標籤導航與管理介面**：支援樹狀可展開/收合層級導航與子資料夾/文件計數徽章。
- **Web 端儲存設定維護**：在系統設定中提供 `file.delete`、`file.duplicate` 與 `file.encrypt` 首次初始化鎖定管理。
