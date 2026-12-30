[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

# VBear-Docs 桌面系統匣待簽核小工具（`vbear-tray.jar`）

零外部相依的 **JDK 21+** Windows 系統匣常駐工具：員工電腦僅需帶入工號（或自動讀取 Windows 登入帳號 `%USERNAME%`），即可透過待機／正面招手動畫 V 熊圖示即時掌握「自己」與「別人代理給我」的待簽核工作流程數量，並支援使用者自行編輯 `menu.txt` 擴充右鍵常用網站連結。

## 功能特色

- **待機 V 熊 ↔ 正面招手動畫 V 熊**：
  - **無待簽核（0 件）**：顯示滿版無框柔圓角淺底的靜止待機台灣黑熊圖示。
  - **有待簽核（> 0 件，含自己或有效代理）**：自動切換為同一隻正面 V 熊高舉整條手臂與熊掌左右招手的 **4 格循環招手動畫**（深色／淺色 Windows 工作列皆清晰可見、無外框不疊紅點；若偏好靜態可在 `config.properties` 設 `animate.waving=false` 或傳 `--no-animate`）。
  - **無法連線**：切換為灰階 V 熊加 `?` 標記，靜默自動重試不跳錯誤視窗。
- **滑鼠懸停即看自己與代理件數**：游標移至圖示上方即顯示自己與每位有效被代理人的待簽核數（自動扣除與自己同群組重疊的流程），並內建 Windows 127 字元上限防截斷濃縮機制。
- **防洗版氣泡通知**：啟動初次有單跳一次提醒，後續僅在「自己」或「任一代理」待簽核數**增加**時才彈出氣泡；點擊氣泡或左鍵雙擊圖示直接以預設瀏覽器開啟 `<server.url>/#/workflow`。
- **超單純熱重載 `menu.txt` 右鍵選單**：純 UTF-8 文字檔（自動容忍記事本 BOM、不支援子選單、不用分隔線），修改存檔後免重開程式，下次按右鍵立即生效；採 Swing UTF-8 選單確保繁中／簡中／日文／越南文不亂碼。
- **免管理員權限開機自動啟動**：直接於右鍵選單勾選「開機自動啟動」即可寫入目前使用者的 Windows 啟動項（`HKCU\Software\Microsoft\Windows\CurrentVersion\Run`）。
- **單一實例防呆**：同一工號重複執行自動攔截，不會產生重複圖示。

## 伺服器前置設定（內網 CIDR 白名單）

於公司內網免登入部署前，請先由系統管理員完成一次設定：
1. 登入 VBear-Docs 並前往 **設置 → 系統組態**。
2. 找到 **桌面待簽核小工具（內網免登入查詢）** 卡片，勾選啟用並填入信任的內網 CIDR（例如 `127.0.0.1/32, ::1/128, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16`）後儲存。
3. 資安防護：後端僅比對真實 TCP 來源 IP（絕不信任 `X-Forwarded-For`）、禁止 `0.0.0.0/0` 與 `::/0` 全網開放，且免登入回應自動隱藏 Email。

## 快速開始（需 JDK / JRE 21+）

1. 編輯同目錄的 `config.properties`，將 `server.url` 改為公司 VBear-Docs 網址（例：`http://192.168.1.10:8080`）。
2. 以無黑框方式啟動：

```bat
javaw -jar vbear-tray.jar --user E12345 --interval 60
```

或直接雙擊 `start.bat`（若未指定 `--user` 且 `config.properties` 內的 `username` 留空，程式會自動讀取 Windows 登入帳號 `%USERNAME%`）。

### 命令列參數一覽

| 參數 | 預設值 | 說明 |
| --- | --- | --- |
| `--user, -u <工號>` | `config.properties` → `%USERNAME%` | 員工工號（VBear 帳號），亦相容直接傳入單一位置參數。 |
| `--interval, -i <秒數>` | `60`（最低 `15`） | 輪詢間隔秒數。 |
| `--url <網址>` | `config.properties` | VBear-Docs 伺服器網址（限 `http://` 或 `https://`）。 |
| `--config, -c <路徑>` | `./config.properties` | 指定 `config.properties` 路徑。 |
| `--menu, -m <路徑>` | `./menu.txt` | 指定自訂右鍵選單檔案路徑。 |
| `--lang <語系\|auto>` | `auto` | 介面語系（`auto`、`zh_TW`、`zh_CN`、`en`、`ja`、`vi`）。 |
| `--no-animate` | `false` | 關閉招手動畫，改顯示靜態招手 V 熊。 |

## 自訂右鍵選單連結（`menu.txt`）

直接用記事本編輯同目錄下的 `menu.txt`（UTF-8）：

```text
# 以 # 開頭為註解，空行自動略過
# 格式：顯示名稱=網址（只切第一個 =，支援網址內含 ?a=1 與 {username} 代換）
公司入口網站=https://intranet.company.local
請假系統=https://hr.company.local/?emp={username}
```

- 為資安考量僅放行 `http://` 與 `https://` 網址，格式錯誤或非允許協定的行會自動忽略。
- 每次開機啟動會讀取最新設定，執行期間改檔存檔後下次按右鍵即自動熱重載。

> **Windows 10/11 顯示小提示**：若希望 V 熊圖示常駐右下角不被收納進 `^` 溢位區，請至 **設定 → 個人化 → 工作列 → 其他系統匣圖示** 開啟 **OpenJDK Platform binary**。
