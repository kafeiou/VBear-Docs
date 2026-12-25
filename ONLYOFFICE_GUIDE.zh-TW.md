[ English ](ONLYOFFICE_GUIDE.md) | [ 繁體中文 ](ONLYOFFICE_GUIDE.zh-TW.md)

# OnlyOffice 線上文件編輯設定指南

VBear-Docs 可選配串接 **OnlyOffice Document Server**，讓已登入使用者直接在瀏覽器編輯 Word／Excel／PowerPoint 並支援多人共編。此功能**預設關閉**，且須通過連線測試才會啟用。

## 1. 行為規則

| 項目 | 說明 |
|---|---|
| 可編輯格式 | Word（`.docx` `.odt`）、Excel（`.xlsx` `.ods` `.csv`）、PowerPoint（`.pptx` `.odp`）、PDF（`.pdf`，需 OnlyOffice 8.1+）—— 皆預設勾選，可於系統組態個別啟用或停用（僅最新版、需文件 `WRITE` 權限） |
| 僅檢視格式 | 上述 Office 格式加上 `.doc` `.xls` `.ppt`（按鈕「以 OnlyOffice 檢視」）；PDF 永遠維持內建 PDF.js 預覽，不顯示「以 OnlyOffice 檢視」，取消勾選 PDF 編輯時完全不出現任何 OnlyOffice 按鈕 |
| 存檔方式 | **顯式存檔**：按編輯器「儲存」或 `Ctrl+S` 才會建立新版本；同一次開啟內連續多次儲存會合併為同一個新版本；**未按儲存直接關閉（不論有無修改）絕不進版** |
| 協作模式 | Strict（自行儲存後他人才看到你的變更），畫面顯示「線上編輯中 (N)」徽章 |
| 權限 | 僅限已登入非 `guest` 使用者；公開分享連結不提供；管理員變身、備份／還原期間不可編輯 |
| 下載連動 | 全域禁止下載（`file.download=false`）時，編輯器內的下載／列印／複製一併關閉 |
| 加密儲存 | 完整相容（讀取即時解密、存回自動加密） |

## 2. 組態欄位（設定 → 系統組態 → OnlyOffice 線上文件編輯）

| 欄位 | 說明 |
|---|---|
| 公開網址 | **使用者瀏覽器**連得到的 OnlyOffice 網址 |
| 內部伺服器網址（選填） | **VBear 後端**連 OnlyOffice 用；留空則沿用公開網址 |
| VBear 回呼網址（選填） | **OnlyOffice 伺服器**連回 VBear 用；留空則沿用「網站基礎網址」。**不可為 `localhost`**（遠端 OnlyOffice 會下載失敗） |
| JWT 密鑰（必填） | 須與 OnlyOffice 的 `JWT_SECRET` 完全一致；以 AES-256-GCM 加密儲存，不回傳明文 |
| 信任自簽憑證 | 後端連線至自簽 HTTPS 的 OnlyOffice 時勾選 |
| 允許線上編輯的檔案類型 | 勾選 Word／Excel／PowerPoint／PDF（預設全勾），未勾選類別會隱藏編輯按鈕並於後端拒絕編輯請求 |

啟用前系統會強制執行「測試連線」（`/healthcheck` ＋ HS256 JWT 驗證）；測試失敗會自動維持或切換為「停用」，全站不會出現任何 OnlyOffice 按鈕。

## 3. 部署情境

### 3.1 同機 Docker Compose（推薦）

```bash
# 先修改 docker-compose.yml 內 onlyoffice 服務的 JWT_SECRET
docker compose --profile onlyoffice up -d
# PostgreSQL 版
docker compose -f docker-compose.postgres.yml --profile onlyoffice up -d
```

| 欄位 | 建議值 |
|---|---|
| 公開網址 | `http://<主機IP>:8082`（或反向代理 `https://您的網域/onlyoffice`） |
| 內部伺服器網址 | `http://onlyoffice` |
| VBear 回呼網址 | `http://vbear-docs:8080` |
| JWT 密鑰 | 與 Compose 的 `JWT_SECRET` 相同 |

> OnlyOffice 建議配置 2–4 GB RAM。Compose 範本已預設 `ALLOW_PRIVATE_IP_ADDRESS=true`，容器間內網通訊才不會被擋。

### 3.2 連線至外部／另一台主機的 OnlyOffice（含 Portable 版）

Portable 版不內建 OnlyOffice，可直接連外部伺服器：

- 公開網址：`https://onlyoffice.example.com:8444`
- 內部伺服器網址：**留空**
- VBear 回呼網址：**填 OnlyOffice 主機連得到 VBear 的 IP／網域**（例如 `http://10.0.0.20:8080`），並確認防火牆放行
- 若 OnlyOffice 使用自簽憑證：勾選「信任自簽憑證」，並先用瀏覽器開啟一次 OnlyOffice 網址信任憑證
- OnlyOffice 端須允許連回內網 IP（`ALLOW_PRIVATE_IP_ADDRESS=true`）

### 3.3 反向代理（建議，避免 Mixed Content 與憑證問題）

網站為 HTTPS 時，OnlyOffice 公開網址也必須為 HTTPS。Nginx 範例：

```nginx
location /onlyoffice/ {
    proxy_pass http://127.0.0.1:8082/;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Host $host/onlyoffice;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

## 4. 常見問題排錯

| 現象 | 原因與處理 |
|---|---|
| 編輯 PDF／Office 出現中文缺字或方塊亂碼 | OnlyOffice 容器缺少該語系字型；將 `.ttf`/`.otf`/`.ttc`（如 Noto Sans CJK）放進 `./docs/onlyoffice/fonts` 並掛載至 `/usr/share/fonts/truetype/custom:ro` 後重啟 OnlyOffice 容器即可自動建置字型快取 |
| 編輯器顯示「下載失敗」 | 回呼網址為 `localhost`，或 OnlyOffice 連不到 VBear（防火牆／網段）；改填 OnlyOffice 連得到的 IP／網域；OnlyOffice 端開啟 `ALLOW_PRIVATE_IP_ADDRESS=true` |
| 測試連線回報 SSL 驗證失敗 | 勾選「信任自簽憑證」或改用受信任憑證 |
| 測試連線回報 JWT 密鑰不符（error 6） | 與 OnlyOffice 的 `JWT_SECRET` 不一致，重新填寫 |
| 編輯頁空白並提示載入腳本失敗 | 瀏覽器尚未信任 OnlyOffice 自簽憑證，點頁面按鈕開啟 OnlyOffice 網址信任後重試 |
| HTTPS 網站載入編輯器被封鎖 | 公開網址為 `http://`（Mixed Content），改用 HTTPS 反向代理 |
| 按儲存後沒有新版本 | 確認回呼網址可達、系統未處於備份／還原中，並查看伺服器日誌 |
