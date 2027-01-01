================================================================================
  VBear 免安裝可攜綠色版 (Portable Edition) - 繁體中文
================================================================================

【環境需求】
  - 本系統需要 Java 25 (JDK 25) 或以上執行環境。
  - 若您的電腦尚未安裝 Java 25，請至以下官方網站下載安裝（免費用戶首選）：
    https://adoptium.net/temurin/releases/?version=25

【啟動系統】
  - Windows: 雙擊執行 start.bat（預設會自動開啟瀏覽器連線至 http://localhost:8080）
    * 若 8080 埠已被佔用，可用命令提示字元指定埠號啟動，例如：start.bat 8088
  - Linux / macOS: 在終端機執行 ./start.sh（或 ./start.sh 8088）
  - JVM 記憶體配置：預設 JAVA_OPTIONS="-Dfile.encoding=UTF-8 -Xmx4g"（可於啟動前設定環境變數
    JAVA_OPTIONS 覆寫，請依本機可用記憶體調整，例如 -Xmx2g 或 -Xmx4g）。

【停止系統】
  - Windows: 雙擊執行 stop.bat 或直接關閉啟動終端機視窗。
  - Linux / macOS: 在終端機執行 ./stop.sh 或按下 Ctrl+C。

【Demo 定時重置模式（預設每 24 小時自動還原）】
  1. 先使用 start.bat / ./start.sh 啟動系統並建立好展示資料，再以 stop.bat / ./stop.sh 停止。
  2. 將「data」目錄複製一份命名為「data.bak」（若尚未建立 data.bak，仍可正常啟動但不會自動重置）。
  3. 改用以下指令啟動（可省略參數，預設為埠號 8080、每 24 小時重置）：
     * Windows: demo.bat [埠號] [重啟時數]（例如：demo.bat 8088 或 demo.bat 8088 12）
     * Linux / macOS: ./demo.sh [埠號] [重啟時數]（例如：./demo.sh 8088 或 ./demo.sh 8088 12）
     * 快速測試可先設定環境變數 RESET_SECONDS=30（以秒為單位覆蓋重啟週期）。
     系統到達週期後會自動停機、刪除 data、從 data.bak 還原並重新啟動。
     * demo.bat 預設已啟用免 Token 自動更新（AUTO_UPDATE_CHANNEL=edge，追蹤 master 最新預覽版）；
       啟動前可設環境變數覆寫：set AUTO_UPDATE_CHANNEL=release（改追正式版）或 set AUTO_UPDATE_CHANNEL=off（關閉）。

【Windows 自動更新（update-portable.ps1）】
  - 升級最新正式版（免 Token，不動 data\，失敗自動回滾至 ROOT.war.bak）：
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1
  - 升級 master 開發預覽版（同樣免 Token，自動抓取 GitHub Pre-release: edge）：
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1 -Channel edge
  - 僅檢查版本不實際套用：加上 -DryRun；連同 Jetty 12 一起升級：加上 -UpdateJetty。
  - 版本狀態檔（.vbear-updater-state.json）與紀錄檔（logs\updater.log）均存於 data\ 之外，
    不受 demo.bat 定期重置影響，亦可搭配 Windows 工作排程器定期自動執行。
  - 版本識別：正式發行版頁尾顯示標準版號（例如 v4.0.0、v4.0.1）；由 master 分支建置的
    edge 預覽版會自動附加 Commit 短碼（例如 v4.0.0-edge.6437a0b4），方便即時辨識部署版本。

【預設管理者帳號】
  - 帳號：admin
  - 密碼：superSecure
  - 初次登入後請立即前往「個人設定」變更密碼。

【資料儲存說明】
  - 本綠色版的所有資料（包括內建 H2 資料庫、上傳文件、全文檢索索引與日誌）
    預設全部儲存在本資料夾內的「data」目錄中。
  - 完全不會在您的系統暫存區或 AppData 殘留檔案。
  - 要備份或搬遷至其他電腦，只需將整份資料夾複製帶走，或僅將 data\backup（Restic 備份倉庫）
    複製到全新伺服器後，於首次初始化精靈一鍵移轉還原即可！
  - 本綠色版已內建 Windows (bin\restic.exe) 與 Linux x64 (bin/restic) 雙平台 Restic 執行檔，
    開箱即支援完整加密備份、快照還原與維護模式線上升級。
  - 隨附工具（tools\）：內建資料夾批次匯入工具（file-importer）、Moodle 考題匯出工具（moodle-exporter），
    以及 JDK 21+ 桌面系統匣待簽核小工具（tools\workflow-tray-client\vbear-tray.jar，可編輯 menu.txt 熱重載右鍵連結）。


================================================================================
  VBear Portable Edition - English
================================================================================

[System Requirements]
  - Java 25 (JDK 25) or higher is required to run this application.
  - If Java 25 is not installed on your system, please download it from:
    https://adoptium.net/temurin/releases/?version=25

[Starting the Server]
  - Windows: Double-click start.bat (automatically opens http://localhost:8080 in your browser).
    * If port 8080 is already in use, specify a custom port in CMD, e.g.: start.bat 8088
  - Linux / macOS: Run ./start.sh in terminal (or ./start.sh 8088)
  - JVM Memory: defaults to JAVA_OPTIONS="-Dfile.encoding=UTF-8 -Xmx4g" (override via the JAVA_OPTIONS
    environment variable before launch based on available host RAM, e.g., -Xmx2g or -Xmx4g).

[Stopping the Server]
  - Windows: Double-click stop.bat or press Ctrl+C in the terminal.
  - Linux / macOS: Run ./stop.sh in terminal or press Ctrl+C.

[Demo Auto-Reset Mode (Default: Every 24 Hours)]
  1. Run start.bat / ./start.sh to prepare your demo data, then stop with stop.bat / ./stop.sh.
  2. Copy the "data" directory to "data.bak" (if "data.bak" does not exist, the server starts normally without auto-reset).
  3. Launch with optional [port] and [hours] arguments (defaults: port 8080, 24 hours):
     * Windows: demo.bat [port] [hours] (e.g., demo.bat 8088 or demo.bat 8088 12)
     * Linux / macOS: ./demo.sh [port] [hours] (e.g., ./demo.sh 8088 or ./demo.sh 8088 12)
     * For quick testing, set environment variable RESET_SECONDS=30 to override the interval in seconds.
     At each interval, the server automatically stops, deletes "data", restores from "data.bak", and restarts.
     * demo.bat enables zero-token auto-update by default (AUTO_UPDATE_CHANNEL=edge, rolling master preview);
       override before launch with AUTO_UPDATE_CHANNEL=release (stable) or AUTO_UPDATE_CHANNEL=off (disable).

[Windows Auto-Updater (update-portable.ps1)]
  - Upgrade to the latest official GitHub Release (no token required; preserves data\; auto-rollback on failure):
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1
  - Upgrade to the rolling master preview (no token required; pulls GitHub Pre-release: edge):
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1 -Channel edge
  - Check without modifying files: add -DryRun; also refresh Jetty 12 (jetty-home\): add -UpdateJetty.
  - State (.vbear-updater-state.json) and logs (logs\updater.log) live outside data\, surviving demo.bat
    resets and working seamlessly with Windows Task Scheduler.
  - Version identification: official releases display the clean version (e.g. v4.0.0, v4.0.1), while
    rolling master edge builds automatically append the short commit SHA (e.g. v4.0.0-edge.6437a0b4).

[Default Admin Credentials]
  - Username: admin
  - Password: superSecure
  - Please change the password immediately after your first login in user settings.

[Storage & Portability]
  - All application data (embedded H2 database, uploaded files, search indexes, and logs)
    is completely self-contained within the "data" directory in this folder.
  - Zero residue in system AppData or temporary directories.
  - To backup or migrate to another machine, copy the entire folder, or copy only data\backup
    (Restic repository) to a fresh server and restore in one click via the Initial Setup Wizard!
  - Dual-platform Restic binaries (Windows bin\restic.exe & Linux x64 bin/restic) are pre-bundled
    for turnkey encrypted full backups, snapshot restore, and maintenance-mode verified upgrades.
  - Bundled tools (tools\): includes folder batch importer (file-importer), Moodle exam exporter
    (moodle-exporter), and the JDK 21+ Desktop System-Tray Pending Workflow Client
    (tools\workflow-tray-client\vbear-tray.jar, with hot-reloading menu.txt custom right-click links).


================================================================================
  VBear 免安装便携绿色版 (Portable Edition) - 简体中文
================================================================================

【环境需求】
  - 本系统需要 Java 25 (JDK 25) 或以上运行环境。
  - 若您的电脑尚未安装 Java 25，请前往以下官方网站下载安装：
    https://adoptium.net/temurin/releases/?version=25

【启动系统】
  - Windows: 双击运行 start.bat（默认会自动开启浏览器访问 http://localhost:8080）
    * 若 8080 端口已被占用，可在命令行指定端口，例如：start.bat 8088
  - Linux / macOS: 在终端运行 ./start.sh（或 ./start.sh 8088）
  - JVM 内存配置：默认 JAVA_OPTIONS="-Dfile.encoding=UTF-8 -Xmx4g"（可在启动前设置环境变量
    JAVA_OPTIONS 覆盖，请依本机可用内存调整，例如 -Xmx2g 或 -Xmx4g）。

【停止系统】
  - Windows: 双击运行 stop.bat 或直接关闭终端窗口。
  - Linux / macOS: 在终端运行 ./stop.sh 或按 Ctrl+C。

【Demo 定时重置模式（默认每 24 小时自动还原）】
  1. 先使用 start.bat / ./start.sh 启动系统并准备好演示数据，再用 stop.bat / ./stop.sh 停止。
  2. 将“data”目录复制一份并命名为“data.bak”（若尚未创建 data.bak，仍可正常启动但不会自动重置）。
  3. 使用以下指令启动（可省略参数，默认端口 8080、每 24 小时重置）：
     * Windows: demo.bat [端口] [重启小时数]（例如：demo.bat 8088 或 demo.bat 8088 12）
     * Linux / macOS: ./demo.sh [端口] [重启小时数]（例如：./demo.sh 8088 或 ./demo.sh 8088 12）
     * 快速测试可先设置环境变量 RESET_SECONDS=30（以秒为单位覆盖重置周期）。
     到达周期后系统会自动停机、删除 data、从 data.bak 还原并重新启动。
     * demo.bat 默认已启用免 Token 自动更新（AUTO_UPDATE_CHANNEL=edge，跟踪 master 最新预览版）；
       启动前可设环境变量覆盖：set AUTO_UPDATE_CHANNEL=release（改追正式版）或 set AUTO_UPDATE_CHANNEL=off（关闭）。

【Windows 自动更新（update-portable.ps1）】
  - 升级最新正式版（免 Token，不动 data\，失败自动回滚至 ROOT.war.bak）：
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1
  - 升级 master 开发预览版（同样免 Token，自动拉取 GitHub Pre-release: edge）：
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1 -Channel edge
  - 仅检查版本不修改文件：添加 -DryRun；连同 Jetty 12 一起升级：添加 -UpdateJetty。
  - 状态文件（.vbear-updater-state.json）与日志（logs\updater.log）均保存在 data\ 之外，
    不受 demo.bat 定期重置影响，亦可配合 Windows 任务计划程序定时自动运行。
  - 版本识别：正式发行版页脚显示标准版本号（例如 v4.0.0、v4.0.1）；由 master 分支构建的
    edge 预览版会自动附加 Commit 短码（例如 v4.0.0-edge.6437a0b4），方便实时辨识部署版本。

【默认管理员账号】
  - 账号：admin
  - 密码：superSecure
  - 首次登录后请立即前往“个人设置”修改密码。

【数据存储说明】
  - 本便携版的所有数据（包括内置 H2 数据库、上传文件、全文检索索引与运行日志）
    默认全部保存在本文件夹内的“data”目录中。
  - 不会在系统临时目录或 AppData 中残留任何文件。
  - 备份或迁移至其他电脑时，可直接复制整个文件夹，或仅复制 data\backup（Restic 备份仓库）
    到新服务器并在首次初始化向导中一键迁移还原！
  - 本便携版已内置 Windows (bin\restic.exe) 与 Linux x64 (bin/restic) 双平台 Restic 可执行文件，
    开箱即支持完整加密备份、快照还原与维护模式在线升级。
  - 随附工具（tools\）：内置文件夹批量导入工具（file-importer）、Moodle 考题导出工具（moodle-exporter），
    以及 JDK 21+ 桌面系统托盘待签核小工具（tools\workflow-tray-client\vbear-tray.jar，支持编辑 menu.txt 热重载右键链接）。


================================================================================
  VBear ポータブル版 (Portable Edition) - 日本語
================================================================================

【動作環境】
  - 本システムの実行には Java 25 (JDK 25) 以上の実行環境が必要です。
  - Java 25 がインストールされていない場合は、下記公式サイトよりダウンロードしてください：
    https://adoptium.net/temurin/releases/?version=25

【起動方法】
  - Windows: start.bat をダブルクリックして起動します（通常は自動的にブラウザで http://localhost:8080 が開きます）。
    * ポート 8080 が他のアプリで使用中の場合は、コマンドプロンプトでポート番号を指定して起動できます（例: start.bat 8088）。
  - Linux / macOS: ターミナルで ./start.sh を実行します（または ./start.sh 8088）。
  - JVM メモリ設定: 既定は JAVA_OPTIONS="-Dfile.encoding=UTF-8 -Xmx4g"（環境変数 JAVA_OPTIONS で
    ホストメモリに応じて -Xmx2g / -Xmx4g 等へ上書き可能）。

【停止方法】
  - Windows: stop.bat をダブルクリックするか、起動ウィンドウで Ctrl+C を押します。
  - Linux / macOS: ターミナルで ./stop.sh を実行するか、Ctrl+C を押します。

【Demo 自動リセットモード（既定: 24 時間ごと）】
  1. start.bat / ./start.sh でデモデータを作成後、stop.bat / ./stop.sh で停止します。
  2. 「data」フォルダをコピーして「data.bak」を作成します（未作成の場合は通常起動のみで自動リセットしません）。
  3. 以下のコマンドで起動します（既定: ポート 8080、24 時間間隔）：
     * Windows: demo.bat [ポート] [時間]（例: demo.bat 8088 または demo.bat 8088 12）
     * Linux / macOS: ./demo.sh [ポート] [時間]（例: ./demo.sh 8088 または ./demo.sh 8088 12）
     * テスト用に環境変数 RESET_SECONDS=30 で秒単位の上書きも可能です。
     * demo.bat は既定でトークン不要の自動更新（AUTO_UPDATE_CHANNEL=edge、master 最新プレビュー）が有効です。
       起動前に AUTO_UPDATE_CHANNEL=release（安定版）または off（無効）で上書きできます。

【Windows 自動アップデート（update-portable.ps1）】
  - 最新安定版へワンコマンド更新（トークン不要・data\ 保持・起動失敗時は ROOT.war.bak へ自動ロールバック）：
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1
  - master 開発プレビュー版へ更新（同様にトークン不要・GitHub Pre-release: edge を取得）：
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1 -Channel edge
  - 確認のみ実行: -DryRun を追加 ／ Jetty 12（jetty-home\）も同時更新: -UpdateJetty を追加。
  - 状態ファイル（.vbear-updater-state.json）とログ（logs\updater.log）は data\ の外に保存されるため、
    demo.bat の定期リセットの影響を受けず Windows タスクスケジューラとも併用できます。
  - バージョン表記: 正式リリースは標準バージョン（例: v4.0.0、v4.0.1）を表示し、master の
    edge プレビュー版には自動的に短縮コミットハッシュ（例: v4.0.0-edge.6437a0b4）が付与されます。

【初期管理者アカウント】
  - ユーザー名: admin
  - パスワード: superSecure
  - 初回ログイン後、直ちに個人設定画面にてパスワードを変更してください。

【データ保存について】
  - 内蔵 H2 データベース、アップロードされた文書ファイル、検索インデックス、ログ等は
    すべて本フォルダ直下の「data」ディレクトリ内に完全に独立して保存されます。
  - システムの一時領域や AppData 等に不要なファイルを残しません。
  - バックアップや他 PC への移行は、フォルダ全体をコピーするか、data/backup（Restic リポジトリ）
    のみを新しいサーバーへコピーして初回セットアップ画面からワンクリック復元できます！
  - Windows (bin/restic.exe) および Linux x64 (bin/restic) 両対応の Restic バイナリを同梱済みで、
    暗号化フルバックアップ・スナップショット復元・メンテナンスモード更新に標準対応しています。
  - 同梱ツール（tools\）：一括フォルダ取込（file-importer）、Moodle 試験出力（moodle-exporter）、および
    JDK 21+ デスクトップ常駐承認待ち通知ツール（tools\workflow-tray-client\vbear-tray.jar、menu.txt 自動再読込対応）。


================================================================================
  VBear Bản Di Động Không Cần Cài Đặt (Portable Edition) - Tiếng Việt
================================================================================

[Yêu cầu hệ thống]
  - Hệ thống yêu cầu môi trường thực thi Java 25 (JDK 25) trở lên.
  - Nếu máy tính của bạn chưa cài đặt Java 25, vui lòng tải xuống tại:
    https://adoptium.net/temurin/releases/?version=25

[Khởi động hệ thống]
  - Windows: Nhấp đúp vào tệp start.bat (hệ thống sẽ tự động mở trình duyệt tới http://localhost:8080).
    * Nếu cổng 8080 đã bị chiếm dụng, bạn có thể chỉ định cổng khác qua CMD, ví dụ: start.bat 8088
  - Linux / macOS: Mở terminal và chạy lệnh ./start.sh (hoặc ./start.sh 8088).
  - Bộ nhớ JVM: Mặc định JAVA_OPTIONS="-Dfile.encoding=UTF-8 -Xmx4g" (có thể ghi đè qua biến môi trường
    JAVA_OPTIONS tùy theo RAM máy chủ, ví dụ -Xmx2g hoặc -Xmx4g).

[Dừng hệ thống]
  - Windows: Nhấp đúp vào stop.bat hoặc nhấn Ctrl+C trong cửa sổ lệnh.
  - Linux / macOS: Chạy lệnh ./stop.sh trong terminal hoặc nhấn Ctrl+C.

[Chế độ Demo tự động đặt lại (Mặc định mỗi 24 giờ)]
  1. Chạy start.bat / ./start.sh để tạo dữ liệu mẫu, sau đó dừng bằng stop.bat / ./stop.sh.
  2. Sao chép thư mục "data" thành "data.bak" (nếu chưa có data.bak, hệ thống vẫn chạy bình thường nhưng không tự đặt lại).
  3. Khởi động với tham số tùy chọn [cổng] và [số giờ] (mặc định: cổng 8080, 24 giờ):
     * Windows: demo.bat [cổng] [số giờ] (ví dụ: demo.bat 8088 hoặc demo.bat 8088 12)
     * Linux / macOS: ./demo.sh [cổng] [số giờ] (ví dụ: ./demo.sh 8088 hoặc ./demo.sh 8088 12)
     * Để thử nghiệm nhanh, có thể đặt biến môi trường RESET_SECONDS=30.
     * demo.bat bật sẵn tự động cập nhật không cần token (AUTO_UPDATE_CHANNEL=edge, bản xem trước master);
       có thể ghi đè trước khi chạy bằng AUTO_UPDATE_CHANNEL=release (bản chính thức) hoặc off (tắt).

[Tự động cập nhật trên Windows (update-portable.ps1)]
  - Nâng cấp lên bản phát hành chính thức mới nhất (không cần token; giữ nguyên data\; tự hoàn tác về ROOT.war.bak nếu lỗi):
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1
  - Nâng cấp lên bản xem trước master mới nhất (cũng không cần token; tải từ GitHub Pre-release: edge):
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1 -Channel edge
  - Chỉ kiểm tra không sửa tệp: thêm -DryRun; cập nhật kèm Jetty 12 (jetty-home\): thêm -UpdateJetty.
  - Tệp trạng thái (.vbear-updater-state.json) và nhật ký (logs\updater.log) nằm ngoài data\, không bị xóa
    khi demo.bat đặt lại dữ liệu và dùng tốt với Windows Task Scheduler.
  - Nhận diện phiên bản: bản chính thức hiển thị số phiên bản chuẩn (vd: v4.0.0, v4.0.1), còn bản
    edge từ nhánh master tự động gắn mã commit ngắn (vd: v4.0.0-edge.6437a0b4) để dễ kiểm tra.

[Tài khoản quản trị mặc định]
  - Tên đăng nhập: admin
  - Mật khẩu: superSecure
  - Vui lòng đổi mật khẩu ngay sau lần đăng nhập đầu tiên trong phần cài đặt cá nhân.

[Lưu trữ dữ liệu & Tính di động]
  - Tất cả dữ liệu ứng dụng (cơ sở dữ liệu H2 tích hợp, tệp tải lên, chỉ mục tìm kiếm và nhật ký)
    đều được lưu trữ hoàn toàn khép kín trong thư mục "data" của thư mục này.
  - Không để lại bất kỳ tệp rác nào trong thư mục tạm thời hoặc AppData của hệ thống.
  - Để sao lưu hoặc di chuyển sang máy mới, bạn có thể sao chép toàn bộ thư mục hoặc chỉ sao chép
    data/backup (kho Restic) sang máy chủ mới và khôi phục một chạm ngay trong trình thiết lập ban đầu!
  - Gói Portable đã tích hợp sẵn Restic cho cả Windows (bin\restic.exe) và Linux x64 (bin/restic),
    hỗ trợ sao lưu mã hóa toàn diện, khôi phục bản chụp và nâng cấp trực tuyến trong chế độ bảo trì.
  - Công cụ đi kèm (tools\): nhập thư mục hàng loạt (file-importer), xuất đề thi Moodle (moodle-exporter),
    và công cụ khay hệ thống JDK 21+ báo quy trình chờ duyệt (tools\workflow-tray-client\vbear-tray.jar, hỗ trợ tải lại nóng menu.txt).
================================================================================
