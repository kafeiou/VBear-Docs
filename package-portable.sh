#!/usr/bin/env bash
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

APP_VERSION=$(grep -m 1 -o '<version>[^<]*</version>' "$DIR/pom.xml" | sed 's/<[^>]*>//g' | tr -d '[:space:]')
if [ -z "$APP_VERSION" ]; then
    echo "[ERROR] 無法從 pom.xml 讀取專案版本號！"
    exit 1
fi

echo "=========================================================="
echo "  VBear (v${APP_VERSION}) Portable Package Builder"
echo "=========================================================="

JETTY_DIR="$DIR/tools/jetty"
WAR_FILE="$DIR/docs-web/target/docs-web-${APP_VERSION}.war"
OUTPUT_DIR="$DIR/target"
OUTPUT_ZIP="$OUTPUT_DIR/VBear-Docs-${APP_VERSION}-portable.zip"
STAGING_ROOT="$OUTPUT_DIR/portable-staging"
BUNDLE_DIR="$STAGING_ROOT/VBear-Docs-${APP_VERSION}-portable"

# 1. Always check latest stable Jetty 12 online first; download if newer than local cache, fall back to local cache when offline
mkdir -p "$JETTY_DIR"
LOCAL_JETTY_ZIP=$(find "$JETTY_DIR" -maxdepth 1 -type f -name "jetty-home-*.zip" -size +0c 2>/dev/null | sort -V | tail -n 1 || true)
LOCAL_JETTY_VER=""
if [ -n "$LOCAL_JETTY_ZIP" ]; then
    LOCAL_JETTY_VER=$(basename "$LOCAL_JETTY_ZIP" | sed -E 's/^jetty-home-([0-9]+(\.[0-9]+)+)\.zip$/\1/')
fi

echo "[1/5] Checking latest stable Jetty 12 release online..."
LATEST_VER=$(curl -fsSL --max-time 15 "https://jetty.org/download.html" 2>/dev/null | grep -oE 'jetty-home-12\.[0-9]+\.[0-9]+\.zip' | sed -E 's/jetty-home-(.*)\.zip/\1/' | sort -V | tail -n 1 || true)
if [ -z "$LATEST_VER" ]; then
    LATEST_VER=$(curl -fsSL --max-time 15 "https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/maven-metadata.xml" 2>/dev/null | grep -oE '<version>12\.[0-9]+\.[0-9]+</version>' | sed -E 's/<\/?version>//g' | sort -V | tail -n 1 || true)
fi

JETTY_ZIP=""
RESOLVED_JETTY_VER=""
if [ -n "$LATEST_VER" ]; then
    HIGHEST_VER=$(printf '%s\n%s\n' "$LOCAL_JETTY_VER" "$LATEST_VER" | grep -v '^$' | sort -V | tail -n 1)
    if [ -n "$LOCAL_JETTY_ZIP" ] && [ "$LOCAL_JETTY_VER" = "$HIGHEST_VER" ]; then
        JETTY_ZIP="$LOCAL_JETTY_ZIP"
        RESOLVED_JETTY_VER="$LOCAL_JETTY_VER"
        echo "       Local Jetty ZIP is already up to date (v${LOCAL_JETTY_VER}): $JETTY_ZIP"
    else
        JETTY_ZIP="$JETTY_DIR/jetty-home-${LATEST_VER}.zip"
        RESOLVED_JETTY_VER="$LATEST_VER"
        DOWNLOAD_URL="https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/${LATEST_VER}/jetty-home-${LATEST_VER}.zip"
        if [ -n "$LOCAL_JETTY_VER" ]; then
            echo "       Newer Jetty 12 detected (local: ${LOCAL_JETTY_VER} -> latest: ${LATEST_VER}). Downloading $DOWNLOAD_URL ..."
        else
            echo "       No local Jetty ZIP found. Downloading jetty-home-${LATEST_VER}.zip ($DOWNLOAD_URL)..."
        fi
        if curl -fL --retry 2 -o "$JETTY_ZIP" "$DOWNLOAD_URL"; then
            echo "       Successfully downloaded and cached Jetty ZIP to $JETTY_ZIP"
        else
            rm -f "$JETTY_ZIP"
            mvn dependency:get "-Dartifact=org.eclipse.jetty:jetty-home:${LATEST_VER}:zip" -Dtransitive=false || true
            M2_ZIP="$HOME/.m2/repository/org/eclipse/jetty/jetty-home/${LATEST_VER}/jetty-home-${LATEST_VER}.zip"
            if [ -f "$M2_ZIP" ]; then
                cp "$M2_ZIP" "$JETTY_ZIP"
                echo "       Successfully cached Jetty ZIP to $JETTY_ZIP"
            elif [ -n "$LOCAL_JETTY_ZIP" ]; then
                echo "[WARNING] Failed to download jetty-home-${LATEST_VER}.zip; falling back to local cache: $LOCAL_JETTY_ZIP"
                JETTY_ZIP="$LOCAL_JETTY_ZIP"
                RESOLVED_JETTY_VER="$LOCAL_JETTY_VER"
            else
                echo "[ERROR] Failed to download jetty-home-${LATEST_VER}.zip!"
                exit 1
            fi
        fi
    fi
elif [ -n "$LOCAL_JETTY_ZIP" ]; then
    JETTY_ZIP="$LOCAL_JETTY_ZIP"
    RESOLVED_JETTY_VER="$LOCAL_JETTY_VER"
    echo "       Offline or unable to query latest version; using highest-version local Jetty ZIP: $JETTY_ZIP"
else
    echo "[ERROR] Unable to determine latest Jetty 12 version online and no local cache found in $JETTY_DIR!"
    exit 1
fi

# Advisory check: warn if pom.xml Jetty version lags behind bundled Portable Jetty (never mutates pom.xml)
POM_JETTY_VER=$(grep -m 1 -o '<org\.eclipse\.jetty\.jetty-server\.version>[^<]*</org\.eclipse\.jetty\.jetty-server\.version>' "$DIR/pom.xml" | sed 's/<[^>]*>//g' | tr -d '[:space:]' || true)
if [ -n "$POM_JETTY_VER" ] && [ -n "$RESOLVED_JETTY_VER" ]; then
    NEWER_VER=$(printf '%s\n%s\n' "$POM_JETTY_VER" "$RESOLVED_JETTY_VER" | sort -V | tail -n 1)
    if [ "$POM_JETTY_VER" != "$NEWER_VER" ]; then
        echo "[NOTICE] pom.xml Jetty version (${POM_JETTY_VER}) is older than bundled Portable Jetty (${RESOLVED_JETTY_VER}). Consider updating pom.xml before release."
    fi
fi

# 0. Stop any lingering Jetty process running inside target/ (prevents Windows file locks on mvn clean)
stop_lingering_target_jetty() {
    case "$(uname -s)" in
        MINGW*|MSYS*|CYGWIN*)
            if command -v powershell.exe >/dev/null 2>&1; then
                TARGET_WIN=$(cygpath -w "$DIR/target" 2>/dev/null || echo "$DIR/target")
                TARGET_WIN_ENV="$TARGET_WIN" powershell.exe -NoProfile -ExecutionPolicy Bypass -Command \
                    '$t = $env:TARGET_WIN_ENV; $procs = @(Get-CimInstance Win32_Process | Where-Object { $_.Name -eq '\''java.exe'\'' -and $_.CommandLine -and $_.CommandLine -like '\''*jetty-home*start.jar*'\'' -and ($_.CommandLine -like ('\''*'\'' + $t + '\''*'\'') -or $_.CommandLine -like '\''*VBear-Docs-*-portable*'\'' -or $_.CommandLine -like '\''*VBear-docs-*-portable*'\'') }); if ($procs.Count -gt 0) { Write-Host ('\''[INFO] Stopping '\'' + $procs.Count + '\'' lingering Jetty process(es) locking target/...'\''); foreach ($p in $procs) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }; Start-Sleep -Seconds 2 }' || true
            fi
            ;;
        *)
            if command -v pgrep >/dev/null 2>&1; then
                PIDS=$(pgrep -f "jetty-home/start\.jar.*${DIR}/target|${DIR}/target.*jetty-home/start\.jar" 2>/dev/null || true)
                if [ -n "$PIDS" ]; then
                    echo "[INFO] Stopping lingering Jetty process(es) in target/: $PIDS"
                    kill $PIDS 2>/dev/null || true
                    for _ in 1 2 3 4 5; do
                        STILL=$(pgrep -f "jetty-home/start\.jar.*${DIR}/target|${DIR}/target.*jetty-home/start\.jar" 2>/dev/null || true)
                        [ -z "$STILL" ] && break
                        sleep 1
                    done
                    STILL=$(pgrep -f "jetty-home/start\.jar.*${DIR}/target|${DIR}/target.*jetty-home/start\.jar" 2>/dev/null || true)
                    if [ -n "$STILL" ]; then
                        kill -9 $STILL 2>/dev/null || true
                    fi
                fi
            fi
            ;;
    esac
}
stop_lingering_target_jetty

# 2. Check WAR
if [ ! -f "$WAR_FILE" ]; then
    echo "[2/5] 找不到 $WAR_FILE，正在執行 Maven 編譯..."
    mvn clean package -DskipTests
    if [ ! -f "$WAR_FILE" ]; then
        echo "[ERROR] Maven 編譯完成但未產出 $WAR_FILE！"
        exit 1
    fi
else
    echo "[2/5] 使用現有 WAR: $WAR_FILE"
fi

# 3. Assemble
rm -rf "$STAGING_ROOT"
mkdir -p "$BUNDLE_DIR"

echo "[3/5] 解壓縮基底 Jetty 12 伺服器..."
TEMP_JETTY="$STAGING_ROOT/temp-jetty"
mkdir -p "$TEMP_JETTY"
unzip -q "$JETTY_ZIP" -d "$TEMP_JETTY"
EXTRACTED_HOME=$(find "$TEMP_JETTY" -mindepth 1 -maxdepth 1 -type d | head -n 1)
mv "$EXTRACTED_HOME" "$BUNDLE_DIR/jetty-home"
rm -rf "$TEMP_JETTY"

echo "[4/5] 初始化 Jetty 模組與佈署應用程式..."
(
    cd "$BUNDLE_DIR"
    JAVA_BIN="java"
    if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
        JAVA_BIN="$JAVA_HOME/bin/java"
    fi
    "$JAVA_BIN" -jar "jetty-home/start.jar" --create-startd --add-modules=ee10-deploy,http >/dev/null 2>&1 || true
)

mkdir -p "$BUNDLE_DIR/webapps"
cp "$WAR_FILE" "$BUNDLE_DIR/webapps/ROOT.war"
mkdir -p "$BUNDLE_DIR/data"

# Copy FileImporter CLI tool (tools/file-importer/file-importer.jar + README.md)
IMPORTER_JAR="$DIR/docs-web/target/docs-web-${APP_VERSION}-file-importer.jar"
if [ -f "$IMPORTER_JAR" ]; then
    mkdir -p "$BUNDLE_DIR/tools/file-importer"
    cp "$IMPORTER_JAR" "$BUNDLE_DIR/tools/file-importer/file-importer.jar"
    if [ -f "$DIR/tools/file-importer/README.md" ]; then
        cp "$DIR/tools/file-importer/README.md" "$BUNDLE_DIR/tools/file-importer/README.md"
    fi
fi

# Copy MoodleExamExporter fat JAR (tools/moodle-exporter/moodle-exporter.jar + README.md)
MOODLE_EXPORTER_JAR="$DIR/docs-web/target/docs-web-${APP_VERSION}-moodle-exporter.jar"
if [ -f "$MOODLE_EXPORTER_JAR" ]; then
    mkdir -p "$BUNDLE_DIR/tools/moodle-exporter"
    cp "$MOODLE_EXPORTER_JAR" "$BUNDLE_DIR/tools/moodle-exporter/moodle-exporter.jar"
    if [ -f "$DIR/tools/moodle-exporter/README.md" ]; then
        cp "$DIR/tools/moodle-exporter/README.md" "$BUNDLE_DIR/tools/moodle-exporter/README.md"
    fi
fi

# Copy runtime scripts and README from templates
if [ -d "$DIR/scripts/templates" ]; then
    cp "$DIR/scripts/templates/"* "$BUNDLE_DIR/"
    chmod +x "$BUNDLE_DIR/start.sh" "$BUNDLE_DIR/stop.sh" "$BUNDLE_DIR/demo.sh" 2>/dev/null || true
fi

# 4b. Resolve, verify (SHA256SUMS), and bundle dual-platform Restic binaries (bin/restic.exe + bin/restic)
echo "[4b/5] Resolving & bundling dual-platform Restic binaries (Windows + Linux x64)..."
RESTIC_DIR="$DIR/tools/restic"
mkdir -p "$RESTIC_DIR"

verify_restic_sha256() {
    local sums_file="$1"
    local asset_name="$2"
    local archive_path="$3"
    [ -f "$sums_file" ] && [ -f "$archive_path" ] || return 1
    local expected
    expected=$(awk -v f="$asset_name" '{ name=$2; sub(/^\*?\.\//, "", name); sub(/^\*/, "", name); if (name == f) { print tolower($1); exit } }' "$sums_file")
    [ -n "$expected" ] || return 1
    local actual=""
    if command -v sha256sum >/dev/null 2>&1; then
        actual=$(sha256sum "$archive_path" | awk '{print tolower($1)}')
    elif command -v shasum >/dev/null 2>&1; then
        actual=$(shasum -a 256 "$archive_path" | awk '{print tolower($1)}')
    elif command -v openssl >/dev/null 2>&1; then
        actual=$(openssl dgst -sha256 "$archive_path" | awk '{print tolower($NF)}')
    else
        return 1
    fi
    [ "$actual" = "$expected" ]
}

LOCAL_BEST_RESTIC_VER=""
for f in "$RESTIC_DIR"/restic_*_windows_amd64.zip; do
    [ -f "$f" ] || continue
    ver=$(basename "$f" | sed -nE 's/^restic_([0-9]+\.[0-9]+\.[0-9]+)_windows_amd64\.zip$/\1/p')
    if [ -n "$ver" ] && [ -s "$f" ] && [ -s "$RESTIC_DIR/restic_${ver}_linux_amd64.bz2" ]; then
        LOCAL_BEST_RESTIC_VER=$(printf '%s\n%s\n' "$LOCAL_BEST_RESTIC_VER" "$ver" | grep -v '^$' | sort -V | tail -n 1)
    fi
done

# Primary: GitHub /releases/latest redirect header (avoids GitHub API rate limits)
ONLINE_RESTIC_VER=$(curl -fsSI --max-time 15 -A "VBear-Docs-Portable-Packager" "https://github.com/restic/restic/releases/latest" 2>/dev/null | grep -i '^location:' | tr -d '\r' | sed -nE 's/.*\/tag\/v?([0-9]+\.[0-9]+\.[0-9]+)$/\1/p' | tail -n 1 || true)
if [ -z "$ONLINE_RESTIC_VER" ]; then
    ONLINE_RESTIC_VER=$(curl -fsSL --max-time 15 -A "VBear-Docs-Portable-Packager" "https://api.github.com/repos/restic/restic/releases/latest" 2>/dev/null | grep -oE '"tag_name"\s*:\s*"v?[0-9]+\.[0-9]+\.[0-9]+"' | sed -nE 's/.*"v?([0-9]+\.[0-9]+\.[0-9]+)".*/\1/p' | head -n 1 || true)
fi

RESOLVED_RESTIC_VER=""
if [ -n "$ONLINE_RESTIC_VER" ]; then
    HIGHEST_RESTIC=$(printf '%s\n%s\n' "$LOCAL_BEST_RESTIC_VER" "$ONLINE_RESTIC_VER" | grep -v '^$' | sort -V | tail -n 1)
    if [ -n "$LOCAL_BEST_RESTIC_VER" ] && [ "$LOCAL_BEST_RESTIC_VER" = "$HIGHEST_RESTIC" ]; then
        RESOLVED_RESTIC_VER="$LOCAL_BEST_RESTIC_VER"
        echo "       Local Restic cache is already up to date (v${RESOLVED_RESTIC_VER})."
    else
        WIN_ASSET="restic_${ONLINE_RESTIC_VER}_windows_amd64.zip"
        LIN_ASSET="restic_${ONLINE_RESTIC_VER}_linux_amd64.bz2"
        SUMS_FILE="$RESTIC_DIR/restic_${ONLINE_RESTIC_VER}_SHA256SUMS"
        WIN_PATH="$RESTIC_DIR/$WIN_ASSET"
        LIN_PATH="$RESTIC_DIR/$LIN_ASSET"
        DL_BASE="https://github.com/restic/restic/releases/download/v${ONLINE_RESTIC_VER}"
        echo "       Downloading Restic v${ONLINE_RESTIC_VER} (Windows + Linux x64) + SHA256SUMS..."
        if curl -fsSL --retry 2 -o "$SUMS_FILE" "$DL_BASE/SHA256SUMS" \
            && curl -fsSL --retry 2 -o "$WIN_PATH" "$DL_BASE/$WIN_ASSET" \
            && curl -fsSL --retry 2 -o "$LIN_PATH" "$DL_BASE/$LIN_ASSET" \
            && verify_restic_sha256 "$SUMS_FILE" "$WIN_ASSET" "$WIN_PATH" \
            && verify_restic_sha256 "$SUMS_FILE" "$LIN_ASSET" "$LIN_PATH"; then
            RESOLVED_RESTIC_VER="$ONLINE_RESTIC_VER"
            echo "       Downloaded and SHA-256 verified Restic v${RESOLVED_RESTIC_VER}."
        else
            echo "[WARNING] Failed to download or SHA-256 verify Restic v${ONLINE_RESTIC_VER}."
            rm -f "$SUMS_FILE" "$WIN_PATH" "$LIN_PATH"
            if [ -n "$LOCAL_BEST_RESTIC_VER" ]; then
                RESOLVED_RESTIC_VER="$LOCAL_BEST_RESTIC_VER"
                echo "       Falling back to cached Restic v${RESOLVED_RESTIC_VER}."
            fi
        fi
    fi
elif [ -n "$LOCAL_BEST_RESTIC_VER" ]; then
    RESOLVED_RESTIC_VER="$LOCAL_BEST_RESTIC_VER"
    echo "       Offline fallback: using highest-version local Restic cache (v${RESOLVED_RESTIC_VER})."
else
    echo "[WARNING] Offline and no local Restic cache found in $RESTIC_DIR. Portable package will omit bundled restic."
fi

if [ -n "$RESOLVED_RESTIC_VER" ]; then
    RESTIC_WIN_ZIP="$RESTIC_DIR/restic_${RESOLVED_RESTIC_VER}_windows_amd64.zip"
    RESTIC_LIN_BZ2="$RESTIC_DIR/restic_${RESOLVED_RESTIC_VER}_linux_amd64.bz2"
    mkdir -p "$BUNDLE_DIR/bin"

    TEMP_RESTIC_WIN="$STAGING_ROOT/temp-restic-win"
    mkdir -p "$TEMP_RESTIC_WIN"
    unzip -q "$RESTIC_WIN_ZIP" -d "$TEMP_RESTIC_WIN"
    WIN_EXE=$(find "$TEMP_RESTIC_WIN" -type f -name 'restic*.exe' | head -n 1)
    if [ -z "$WIN_EXE" ]; then
        echo "[ERROR] Could not find restic*.exe inside $RESTIC_WIN_ZIP"
        exit 1
    fi
    cp "$WIN_EXE" "$BUNDLE_DIR/bin/restic.exe"
    rm -rf "$TEMP_RESTIC_WIN"

    if command -v bzip2 >/dev/null 2>&1; then
        bzip2 -dc "$RESTIC_LIN_BZ2" > "$BUNDLE_DIR/bin/restic"
    elif command -v python3 >/dev/null 2>&1; then
        python3 -c 'import bz2, sys; open(sys.argv[2], "wb").write(bz2.open(sys.argv[1], "rb").read())' "$RESTIC_LIN_BZ2" "$BUNDLE_DIR/bin/restic"
    else
        echo "[ERROR] Neither bzip2 nor python3 is available to extract $RESTIC_LIN_BZ2"
        exit 1
    fi
    chmod 755 "$BUNDLE_DIR/bin/restic"
    echo "       Bundled Restic v${RESOLVED_RESTIC_VER} -> bin/restic.exe & bin/restic (mode 0755)."
fi

# 5. Compress
echo "[5/5] 正在壓縮可攜版 ZIP..."
mkdir -p "$OUTPUT_DIR"
rm -f "$OUTPUT_ZIP"
(
    cd "$BUNDLE_DIR"
    zip -q -r "$OUTPUT_ZIP" .
)

# Also sync to unzipped directory in output directory for immediate local use
UNZIPPED_TARGET="$OUTPUT_DIR/VBear-Docs-${APP_VERSION}-portable"
rm -rf "$UNZIPPED_TARGET"
mkdir -p "$UNZIPPED_TARGET"
cp -r "$BUNDLE_DIR"/* "$UNZIPPED_TARGET"/

rm -rf "$STAGING_ROOT"

echo "=========================================================="
echo "  [成功] 綠色可攜版打包完成！"
echo "  輸出檔案: $OUTPUT_ZIP"
echo "=========================================================="
