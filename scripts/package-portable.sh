#!/usr/bin/env bash
# VBear Portable Distribution Packaging Script (Linux / macOS / CI)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
OUTPUT_DIR="${OUTPUT_DIR:-$PROJECT_ROOT/target}"
JETTY_ZIP_ARG="${1:-}"
WAR_FILE_ARG="${2:-}"

# Parse top-level project <version> from pom.xml
APP_VERSION="$(python3 -c '
import xml.etree.ElementTree as ET, sys
root = ET.parse(sys.argv[1]).getroot()
ns = {"m": "http://maven.apache.org/POM/4.0.0"}
v = root.find("m:version", ns)
print((v.text if v is not None else "").strip())
' "$PROJECT_ROOT/pom.xml" 2>/dev/null || true)"

if [ -z "$APP_VERSION" ]; then
  APP_VERSION="$(sed -n '/<artifactId>docs-parent<\/artifactId>/,/<version>/p' "$PROJECT_ROOT/pom.xml" | grep -m1 '<version>' | sed -E 's#.*<version>([^<]+)</version>.*#\1#' | tr -d '[:space:]')"
fi

if [ -z "$APP_VERSION" ]; then
  echo "[ERROR] Failed to determine project version from $PROJECT_ROOT/pom.xml" >&2
  exit 1
fi

WAR_FILE="${WAR_FILE_ARG:-$PROJECT_ROOT/docs-web/target/docs-web-${APP_VERSION}.war}"
OUTPUT_ZIP_NAME="${OUTPUT_ZIP_NAME:-VBear-Docs-${APP_VERSION}-portable.zip}"

echo "=========================================================="
echo "  VBear (v${APP_VERSION}) Portable Package Builder (POSIX)"
echo "=========================================================="
echo "Project Root: $PROJECT_ROOT"

# --- Helper: compare dotted numeric versions ($1 >= $2) ---
ver_ge() {
  [ "$(printf '%s\n%s\n' "$1" "$2" | sort -V | head -n 1)" = "$2" ]
}

# --- 1. Resolve or Download Latest Stable Jetty 12 ZIP ---
get_latest_jetty12_online() {
  local ver=""
  # Primary: https://jetty.org/download.html
  ver="$(curl -fsSL --connect-timeout 15 --max-time 20 "https://jetty.org/download.html" 2>/dev/null \
    | grep -oE 'jetty-home-12\.[0-9]+\.[0-9]+\.zip' \
    | sed -E 's/^jetty-home-(.*)\.zip$/\1/' \
    | sort -V | tail -n 1 || true)"
  if [ -n "$ver" ]; then
    echo "$ver"
    return 0
  fi
  # Fallback: Maven Central metadata
  ver="$(curl -fsSL --connect-timeout 15 --max-time 20 "https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/maven-metadata.xml" 2>/dev/null \
    | grep -oE '<version>12\.[0-9]+\.[0-9]+</version>' \
    | sed -E 's#</?version>##g' \
    | sort -V | tail -n 1 || true)"
  if [ -n "$ver" ]; then
    echo "$ver"
    return 0
  fi
  return 1
}

JETTY_DIR="$PROJECT_ROOT/tools/jetty"
mkdir -p "$JETTY_DIR"

JETTY_ZIP=""
RESOLVED_JETTY_VER=""

if [ -n "$JETTY_ZIP_ARG" ]; then
  JETTY_ZIP="$JETTY_ZIP_ARG"
  RESOLVED_JETTY_VER="$(basename "$JETTY_ZIP" | sed -nE 's/^jetty-home-([0-9]+\.[0-9]+\.[0-9]+)\.zip$/\1/p')"
  echo "[1/5] Using specified Jetty ZIP: $JETTY_ZIP"
else
  LOCAL_BEST_ZIP=""
  LOCAL_BEST_VER=""
  if compgen -G "$JETTY_DIR/jetty-home-*.zip" > /dev/null; then
    LOCAL_BEST_VER="$(for f in "$JETTY_DIR"/jetty-home-*.zip; do basename "$f"; done \
      | sed -nE 's/^jetty-home-([0-9]+\.[0-9]+\.[0-9]+)\.zip$/\1/p' \
      | sort -V | tail -n 1 || true)"
    if [ -n "$LOCAL_BEST_VER" ] && [ -s "$JETTY_DIR/jetty-home-${LOCAL_BEST_VER}.zip" ]; then
      LOCAL_BEST_ZIP="$JETTY_DIR/jetty-home-${LOCAL_BEST_VER}.zip"
    fi
  fi

  echo "       Checking latest Jetty 12 release on https://jetty.org/download.html ..."
  ONLINE_JETTY_VER="$(get_latest_jetty12_online || true)"

  if [ -n "$ONLINE_JETTY_VER" ]; then
    if [ -n "$LOCAL_BEST_ZIP" ] && ver_ge "$LOCAL_BEST_VER" "$ONLINE_JETTY_VER"; then
      JETTY_ZIP="$LOCAL_BEST_ZIP"
      RESOLVED_JETTY_VER="$LOCAL_BEST_VER"
      echo "[1/5] Local Jetty ZIP is already up to date (v${LOCAL_BEST_VER}): $JETTY_ZIP"
    else
      JETTY_ZIP="$JETTY_DIR/jetty-home-${ONLINE_JETTY_VER}.zip"
      RESOLVED_JETTY_VER="$ONLINE_JETTY_VER"
      echo "[1/5] Downloading latest jetty-home-${ONLINE_JETTY_VER}.zip..."
      DOWNLOAD_URL="https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/${ONLINE_JETTY_VER}/jetty-home-${ONLINE_JETTY_VER}.zip"
      if ! curl -fsSL --connect-timeout 20 --max-time 180 -o "${JETTY_ZIP}.tmp" "$DOWNLOAD_URL"; then
        rm -f "${JETTY_ZIP}.tmp"
        if [ -n "$LOCAL_BEST_ZIP" ]; then
          echo "       Warning: Download failed; falling back to cached Jetty v${LOCAL_BEST_VER}."
          JETTY_ZIP="$LOCAL_BEST_ZIP"
          RESOLVED_JETTY_VER="$LOCAL_BEST_VER"
        else
          echo "[ERROR] Failed to download $DOWNLOAD_URL" >&2
          exit 1
        fi
      else
        mv -f "${JETTY_ZIP}.tmp" "$JETTY_ZIP"
        echo "       Cached Jetty ZIP to $JETTY_ZIP"
      fi
    fi
  elif [ -n "$LOCAL_BEST_ZIP" ]; then
    JETTY_ZIP="$LOCAL_BEST_ZIP"
    RESOLVED_JETTY_VER="$LOCAL_BEST_VER"
    echo "[1/5] Using highest-version local Jetty ZIP (offline fallback): $JETTY_ZIP"
  else
    echo "[ERROR] Offline and no local Jetty 12 ZIP found in $JETTY_DIR" >&2
    exit 1
  fi
fi

# Advisory Jetty freshness check against pom.xml (never mutates pom.xml)
POM_JETTY_VER="$(grep -m1 '<org.eclipse.jetty.jetty-server.version>' "$PROJECT_ROOT/pom.xml" | sed -E 's#.*>([^<]+)<.*#\1#' | tr -d '[:space:]' || true)"
if [ -n "$POM_JETTY_VER" ] && [ -n "$RESOLVED_JETTY_VER" ] && [ "$POM_JETTY_VER" != "$RESOLVED_JETTY_VER" ] && ! ver_ge "$POM_JETTY_VER" "$RESOLVED_JETTY_VER"; then
  echo "[NOTICE] pom.xml Jetty version (${POM_JETTY_VER}) is older than bundled Portable Jetty (${RESOLVED_JETTY_VER}). Consider updating pom.xml before release."
fi

# --- 2. Check or Build docs-web WAR ---
if [ ! -f "$WAR_FILE" ]; then
  echo "[2/5] $(basename "$WAR_FILE") not found. Building project with Maven..."
  (cd "$PROJECT_ROOT" && mvn --batch-mode clean package -DskipTests)
  if [ ! -f "$WAR_FILE" ]; then
    echo "[ERROR] Maven build finished but $WAR_FILE was not generated." >&2
    exit 1
  fi
else
  echo "[2/5] Using existing WAR: $WAR_FILE"
fi

# --- 3. Assemble Portable Staging Directory ---
STAGING_ROOT="$OUTPUT_DIR/portable-staging"
BUNDLE_DIR="$STAGING_ROOT/VBear-Docs-${APP_VERSION}-portable"
rm -rf "$STAGING_ROOT"
mkdir -p "$BUNDLE_DIR"

echo "[3/5] Extracting base Jetty 12 server..."
TEMP_JETTY="$STAGING_ROOT/temp-jetty"
mkdir -p "$TEMP_JETTY"
unzip -q "$JETTY_ZIP" -d "$TEMP_JETTY"
EXTRACTED_HOME="$(find "$TEMP_JETTY" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
if [ -z "$EXTRACTED_HOME" ]; then
  echo "[ERROR] Invalid Jetty ZIP: no root directory found." >&2
  exit 1
fi
mv "$EXTRACTED_HOME" "$BUNDLE_DIR/jetty-home"
rm -rf "$TEMP_JETTY"

echo "[4/5] Initializing Jetty base modules & deploying application..."
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/java}"
if [ -z "$JAVA_BIN" ] || [ ! -x "$JAVA_BIN" ]; then
  JAVA_BIN="$(command -v java || true)"
fi
if [ -z "$JAVA_BIN" ] || [ ! -x "$JAVA_BIN" ]; then
  echo "[ERROR] Java 25+ runtime not found." >&2
  exit 1
fi
JAVA_VER_LINE="$("$JAVA_BIN" -version 2>&1 | head -n 1)"
if ! echo "$JAVA_VER_LINE" | grep -qE 'version "(2[5-9]|[3-9][0-9]|[1-9][0-9]{2})(\.|")'; then
  echo "[ERROR] Java 25+ is required for Jetty 12 initialization (found: $JAVA_VER_LINE)." >&2
  exit 1
fi
echo "       Using Java runtime: $JAVA_BIN ($JAVA_VER_LINE)"
(cd "$BUNDLE_DIR" && "$JAVA_BIN" -jar "jetty-home/start.jar" --create-startd --add-modules=ee10-deploy,http)

mkdir -p "$BUNDLE_DIR/webapps" "$BUNDLE_DIR/data"
cp -f "$WAR_FILE" "$BUNDLE_DIR/webapps/ROOT.war"

# Copy FileImporter CLI tool
IMPORTER_JAR="$PROJECT_ROOT/docs-web/target/docs-web-${APP_VERSION}-file-importer.jar"
if [ -f "$IMPORTER_JAR" ]; then
  mkdir -p "$BUNDLE_DIR/tools/file-importer"
  cp -f "$IMPORTER_JAR" "$BUNDLE_DIR/tools/file-importer/file-importer.jar"
  [ -f "$PROJECT_ROOT/tools/file-importer/README.md" ] && cp -f "$PROJECT_ROOT/tools/file-importer/README.md" "$BUNDLE_DIR/tools/file-importer/README.md"
fi

# Copy MoodleExamExporter fat JAR
MOODLE_JAR="$PROJECT_ROOT/docs-web/target/docs-web-${APP_VERSION}-moodle-exporter.jar"
if [ -f "$MOODLE_JAR" ]; then
  mkdir -p "$BUNDLE_DIR/tools/moodle-exporter"
  cp -f "$MOODLE_JAR" "$BUNDLE_DIR/tools/moodle-exporter/moodle-exporter.jar"
  [ -f "$PROJECT_ROOT/tools/moodle-exporter/README.md" ] && cp -f "$PROJECT_ROOT/tools/moodle-exporter/README.md" "$BUNDLE_DIR/tools/moodle-exporter/README.md"
fi

# Copy VBear Desktop System-Tray Client (JDK 21+)
TRAY_JAR="$PROJECT_ROOT/docs-web/target/docs-web-${APP_VERSION}-vbear-tray.jar"
if [ -f "$TRAY_JAR" ]; then
  mkdir -p "$BUNDLE_DIR/tools/workflow-tray-client"
  cp -f "$TRAY_JAR" "$BUNDLE_DIR/tools/workflow-tray-client/vbear-tray.jar"
  for asset in config.properties menu.txt start.bat README.md README.zh-TW.md; do
    [ -f "$PROJECT_ROOT/tools/workflow-tray-client/$asset" ] && cp -f "$PROJECT_ROOT/tools/workflow-tray-client/$asset" "$BUNDLE_DIR/tools/workflow-tray-client/$asset"
  done
fi

# Copy runtime scripts and README from templates
if [ -d "$PROJECT_ROOT/scripts/templates" ]; then
  cp -f "$PROJECT_ROOT/scripts/templates/"* "$BUNDLE_DIR/"
  chmod +x "$BUNDLE_DIR/"*.sh 2>/dev/null || true
fi

# Copy Windows Portable Auto-Updater script to bundle root
if [ -f "$PROJECT_ROOT/scripts/update-portable.ps1" ]; then
  cp -f "$PROJECT_ROOT/scripts/update-portable.ps1" "$BUNDLE_DIR/update-portable.ps1"
fi

# --- 4b. Resolve, Verify (SHA256SUMS), and Bundle Dual-Platform Restic Binaries ---
get_latest_restic_online() {
  local loc=""
  loc="$(curl -fsSI --connect-timeout 15 --max-time 20 -A "VBear-Docs-Portable-Packager" "https://github.com/restic/restic/releases/latest" 2>/dev/null \
    | grep -i '^location:' | tail -n 1 | tr -d '\r' || true)"
  if echo "$loc" | grep -qE '/tag/v?[0-9]+\.[0-9]+\.[0-9]+$'; then
    echo "$loc" | sed -E 's#.*/tag/v?([0-9]+\.[0-9]+\.[0-9]+)$#\1#'
    return 0
  fi
  local tag=""
  tag="$(curl -fsSL --connect-timeout 15 --max-time 20 -A "VBear-Docs-Portable-Packager" -H "Accept: application/vnd.github+json" \
    "https://api.github.com/repos/restic/restic/releases/latest" 2>/dev/null \
    | grep -oE '"tag_name"[[:space:]]*:[[:space:]]*"v?[0-9]+\.[0-9]+\.[0-9]+"' \
    | head -n 1 | sed -E 's/.*"v?([0-9]+\.[0-9]+\.[0-9]+)"/\1/' || true)"
  if [ -n "$tag" ]; then
    echo "$tag"
    return 0
  fi
  return 1
}

verify_sha256() {
  local sums_file="$1"
  local asset_name="$2"
  local archive_path="$3"
  local asset_re="${asset_name//./\\.}"
  local expected actual
  expected="$(grep -E "^[0-9a-fA-F]{64}[[:space:]]+\*?\.?/?${asset_re}$" "$sums_file" | awk '{print tolower($1)}' | head -n 1 || true)"
  [ -n "$expected" ] || return 1
  if command -v sha256sum >/dev/null 2>&1; then
    actual="$(sha256sum "$archive_path" | awk '{print tolower($1)}')"
  else
    actual="$(shasum -a 256 "$archive_path" | awk '{print tolower($1)}')"
  fi
  [ "$actual" = "$expected" ]
}

echo "[4b/5] Resolving & bundling dual-platform Restic binaries (Windows + Linux x64)..."
RESTIC_DIR="$PROJECT_ROOT/tools/restic"
mkdir -p "$RESTIC_DIR"

LOCAL_BEST_RESTIC=""
if compgen -G "$RESTIC_DIR/restic_*_windows_amd64.zip" > /dev/null; then
  for f in "$RESTIC_DIR"/restic_*_windows_amd64.zip; do
    v="$(basename "$f" | sed -nE 's/^restic_([0-9]+\.[0-9]+\.[0-9]+)_windows_amd64\.zip$/\1/p')"
    if [ -n "$v" ] && [ -s "$f" ] && [ -s "$RESTIC_DIR/restic_${v}_linux_amd64.bz2" ]; then
      if [ -z "$LOCAL_BEST_RESTIC" ] || ver_ge "$v" "$LOCAL_BEST_RESTIC"; then
        LOCAL_BEST_RESTIC="$v"
      fi
    fi
  done
fi

ONLINE_RESTIC_VER="$(get_latest_restic_online || true)"
RESOLVED_RESTIC_VER=""

if [ -n "$ONLINE_RESTIC_VER" ]; then
  if [ -n "$LOCAL_BEST_RESTIC" ] && ver_ge "$LOCAL_BEST_RESTIC" "$ONLINE_RESTIC_VER"; then
    RESOLVED_RESTIC_VER="$LOCAL_BEST_RESTIC"
    echo "       Local Restic cache is already up to date (v${RESOLVED_RESTIC_VER})."
  else
    WIN_ASSET="restic_${ONLINE_RESTIC_VER}_windows_amd64.zip"
    LIN_ASSET="restic_${ONLINE_RESTIC_VER}_linux_amd64.bz2"
    SUMS_FILE="$RESTIC_DIR/restic_${ONLINE_RESTIC_VER}_SHA256SUMS"
    WIN_PATH="$RESTIC_DIR/$WIN_ASSET"
    LIN_PATH="$RESTIC_DIR/$LIN_ASSET"
    BASE_URL="https://github.com/restic/restic/releases/download/v${ONLINE_RESTIC_VER}"
    echo "       Downloading Restic v${ONLINE_RESTIC_VER} (Windows + Linux x64) + SHA256SUMS..."
    if curl -fsSL --connect-timeout 20 --max-time 30 -o "$SUMS_FILE" "$BASE_URL/SHA256SUMS" \
      && curl -fsSL --connect-timeout 20 --max-time 180 -o "$WIN_PATH" "$BASE_URL/$WIN_ASSET" \
      && curl -fsSL --connect-timeout 20 --max-time 180 -o "$LIN_PATH" "$BASE_URL/$LIN_ASSET" \
      && verify_sha256 "$SUMS_FILE" "$WIN_ASSET" "$WIN_PATH" \
      && verify_sha256 "$SUMS_FILE" "$LIN_ASSET" "$LIN_PATH"; then
      RESOLVED_RESTIC_VER="$ONLINE_RESTIC_VER"
      echo "       Downloaded and SHA-256 verified Restic v${RESOLVED_RESTIC_VER}."
    else
      echo "       Warning: Failed to download/verify Restic v${ONLINE_RESTIC_VER}."
      rm -f "$SUMS_FILE" "$WIN_PATH" "$LIN_PATH"
      if [ -n "$LOCAL_BEST_RESTIC" ]; then
        RESOLVED_RESTIC_VER="$LOCAL_BEST_RESTIC"
        echo "       Falling back to cached Restic v${RESOLVED_RESTIC_VER}."
      fi
    fi
  fi
elif [ -n "$LOCAL_BEST_RESTIC" ]; then
  RESOLVED_RESTIC_VER="$LOCAL_BEST_RESTIC"
  echo "       Offline fallback: using cached Restic v${RESOLVED_RESTIC_VER}."
else
  echo "       [WARNING] Offline and no local Restic cache found. Omitting bundled restic."
fi

if [ -n "$RESOLVED_RESTIC_VER" ]; then
  mkdir -p "$BUNDLE_DIR/bin"
  TEMP_RESTIC_WIN="$STAGING_ROOT/temp-restic-win"
  mkdir -p "$TEMP_RESTIC_WIN"
  unzip -q "$RESTIC_DIR/restic_${RESOLVED_RESTIC_VER}_windows_amd64.zip" -d "$TEMP_RESTIC_WIN"
  WIN_EXE_FOUND="$(find "$TEMP_RESTIC_WIN" -type f -name 'restic*.exe' | head -n 1)"
  if [ -z "$WIN_EXE_FOUND" ]; then
    echo "[ERROR] Could not find restic*.exe inside Windows archive." >&2
    exit 1
  fi
  cp -f "$WIN_EXE_FOUND" "$BUNDLE_DIR/bin/restic.exe"
  rm -rf "$TEMP_RESTIC_WIN"

  # Verify Windows PE header ('MZ' = 4d 5a)
  WIN_MAGIC="$(od -An -tx1 -N2 "$BUNDLE_DIR/bin/restic.exe" | tr -d '[:space:]')"
  if [ "$WIN_MAGIC" != "4d5a" ]; then
    echo "[ERROR] Extracted bin/restic.exe is not a valid Windows PE executable (magic=$WIN_MAGIC)." >&2
    exit 1
  fi

  # Extract Linux x64 ELF binary
  bzip2 -dc "$RESTIC_DIR/restic_${RESOLVED_RESTIC_VER}_linux_amd64.bz2" > "$BUNDLE_DIR/bin/restic"
  chmod 0755 "$BUNDLE_DIR/bin/restic"
  LIN_MAGIC="$(od -An -tx1 -N4 "$BUNDLE_DIR/bin/restic" | tr -d '[:space:]')"
  if [ "$LIN_MAGIC" != "7f454c46" ]; then
    echo "[ERROR] Extracted bin/restic is not a valid Linux ELF executable (magic=$LIN_MAGIC)." >&2
    exit 1
  fi
  echo "       Bundled Restic v${RESOLVED_RESTIC_VER} -> bin/restic.exe (PE) & bin/restic (Linux x64 ELF)."
fi

# --- 5. Compress to Final Output ZIP ---
echo "[5/5] Compressing portable distribution archive..."
mkdir -p "$OUTPUT_DIR"
FINAL_ZIP="$OUTPUT_DIR/$OUTPUT_ZIP_NAME"
rm -f "$FINAL_ZIP"
(cd "$BUNDLE_DIR" && zip -q -r "$FINAL_ZIP" .)

rm -rf "$STAGING_ROOT"

ZIP_SIZE_MB="$(du -m "$FINAL_ZIP" | awk '{print $1}')"
echo ""
echo "=========================================================="
echo "  Portable package built successfully!"
echo "  Output: $FINAL_ZIP (${ZIP_SIZE_MB} MB)"
echo "=========================================================="
