# VBear Portable Distribution Packaging Script (PowerShell)
param(
    [string]$JettyZipPath = "",
    [string]$WarFilePath = "",
    [string]$OutputDirectory = "$PSScriptRoot\..\target",
    [string]$OutputZipName = ""
)

$ErrorActionPreference = "Stop"

$ProjectRoot = (Resolve-Path "$PSScriptRoot\..").Path
[xml]$PomXml = Get-Content -Path "$ProjectRoot\pom.xml" -Raw -Encoding UTF8
$AppVersion = $PomXml.project.version.Trim()
if ([string]::IsNullOrWhiteSpace($AppVersion)) {
    throw "Failed to determine project version from $ProjectRoot\pom.xml."
}

if ([string]::IsNullOrWhiteSpace($WarFilePath)) {
    $WarFilePath = "$ProjectRoot\docs-web\target\docs-web-$AppVersion.war"
}
if ([string]::IsNullOrWhiteSpace($OutputZipName)) {
    $OutputZipName = "VBear-Docs-$AppVersion-portable.zip"
}

$WarFile = (Resolve-Path $WarFilePath -ErrorAction SilentlyContinue)
if (-not $WarFile) {
    $WarFile = [System.IO.Path]::GetFullPath($WarFilePath)
} else {
    $WarFile = $WarFile.Path
}

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host "  VBear (v$AppVersion) Portable Package Builder" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host "Project Root: $ProjectRoot"

# 1. Resolve or Download Base Jetty ZIP
function Get-JettySortVersion([string]$FileName) {
    if ($FileName -match 'jetty-home-(\d+(?:\.\d+)+)\.zip$') {
        try { return [version]$Matches[1] } catch {}
    }
    return [version]"0.0.0"
}

function Get-LatestJetty12VersionFromWeb {
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    # Primary: parse https://jetty.org/download.html for latest jetty-home-12.x.y.zip
    try {
        Write-Host "       Checking latest Jetty 12 release on https://jetty.org/download.html ..." -ForegroundColor Gray
        $html = (Invoke-WebRequest -Uri "https://jetty.org/download.html" -UseBasicParsing -TimeoutSec 15).Content
        $versions = [regex]::Matches($html, 'jetty-home-(12\.\d+\.\d+)\.zip') |
            ForEach-Object { [version]$_.Groups[1].Value } |
            Sort-Object -Unique
        if ($versions -and $versions.Count -gt 0) {
            return ($versions | Select-Object -Last 1).ToString()
        }
    } catch {
        Write-Host "       Warning: Could not query jetty.org/download.html ($($_.Exception.Message)). Falling back to Maven Central metadata..." -ForegroundColor Yellow
    }

    # Fallback: Maven Central maven-metadata.xml
    try {
        $metaXml = (Invoke-WebRequest -Uri "https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/maven-metadata.xml" -UseBasicParsing -TimeoutSec 15).Content
        $versions = ([xml]$metaXml).metadata.versioning.versions.version |
            Where-Object { $_ -match '^12\.\d+\.\d+$' } |
            ForEach-Object { [version]$_ } |
            Sort-Object -Unique
        if ($versions -and $versions.Count -gt 0) {
            return ($versions | Select-Object -Last 1).ToString()
        }
    } catch {
        Write-Host "       Warning: Could not query Maven Central metadata ($($_.Exception.Message))." -ForegroundColor Yellow
    }
    throw "Unable to determine latest Jetty 12 version from https://jetty.org/download.html or Maven Central."
}

$JettyDir = [System.IO.Path]::GetFullPath("$ProjectRoot\tools\jetty")
if (-not (Test-Path $JettyDir)) {
    New-Item -ItemType Directory -Path $JettyDir -Force | Out-Null
}

$JettyZip = $null
$ResolvedJettyVer = $null
if (-not [string]::IsNullOrWhiteSpace($JettyZipPath)) {
    $Resolved = Resolve-Path $JettyZipPath -ErrorAction SilentlyContinue
    $JettyZip = if ($Resolved) { $Resolved.Path } else { [System.IO.Path]::GetFullPath($JettyZipPath) }
    $ResolvedJettyVer = Get-JettySortVersion (Split-Path $JettyZip -Leaf)
} else {
    $LocalJettyZips = Get-ChildItem -Path $JettyDir -Filter "jetty-home-*.zip" -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Length -gt 0 } |
        Sort-Object -Property @{ Expression = { Get-JettySortVersion $_.Name } }, Name
    $LocalBestZip = if ($LocalJettyZips -and $LocalJettyZips.Count -gt 0) { ($LocalJettyZips | Select-Object -Last 1).FullName } else { $null }
    $LocalBestVer = if ($LocalBestZip) { Get-JettySortVersion (Split-Path $LocalBestZip -Leaf) } else { [version]"0.0.0" }

    # Always check online for the latest stable Jetty 12 release first; fall back to local cache when offline
    $OnlineVerStr = $null
    try {
        $OnlineVerStr = Get-LatestJetty12VersionFromWeb
    } catch {
        Write-Host "       Warning: Offline or unable to check latest Jetty 12 online ($($_.Exception.Message))." -ForegroundColor Yellow
    }

    if ($OnlineVerStr) {
        $OnlineVer = [version]$OnlineVerStr
        if ($LocalBestZip -and ($LocalBestVer -ge $OnlineVer)) {
            $JettyZip = $LocalBestZip
            $ResolvedJettyVer = $LocalBestVer
            Write-Host "[1/5] Local Jetty ZIP is already up to date (v$LocalBestVer): $JettyZip" -ForegroundColor Green
        } else {
            $JettyZip = "$JettyDir\jetty-home-$OnlineVerStr.zip"
            $ResolvedJettyVer = $OnlineVer
            if ($LocalBestZip) {
                Write-Host "[1/5] Newer Jetty 12 detected (local: $LocalBestVer -> latest: $OnlineVerStr). Downloading..." -ForegroundColor Yellow
            } else {
                Write-Host "[1/5] No local Jetty ZIP found. Downloading latest jetty-home-$OnlineVerStr.zip..." -ForegroundColor Yellow
            }
        }
    } elseif ($LocalBestZip) {
        $JettyZip = $LocalBestZip
        $ResolvedJettyVer = $LocalBestVer
        Write-Host "[1/5] Using highest-version local Jetty ZIP (offline fallback): $JettyZip" -ForegroundColor Yellow
    }
}

if (-not $JettyZip -or -not (Test-Path $JettyZip)) {
    $TargetVer = $null
    if ($JettyZip -and ($JettyZip -match 'jetty-home-(\d+(?:\.\d+)+)\.zip$')) {
        $TargetVer = $Matches[1]
    } else {
        $TargetVer = Get-LatestJetty12VersionFromWeb
        $JettyZip = "$JettyDir\jetty-home-$TargetVer.zip"
    }
    $ResolvedJettyVer = [version]$TargetVer

    $DownloadUrl = "https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/$TargetVer/jetty-home-$TargetVer.zip"
    Write-Host "       Downloading from $DownloadUrl ..." -ForegroundColor Yellow
    try {
        Invoke-WebRequest -Uri $DownloadUrl -OutFile $JettyZip -UseBasicParsing
        Write-Host "       Successfully downloaded and cached Jetty ZIP to $JettyZip" -ForegroundColor Green
    } catch {
        if (Test-Path $JettyZip) { Remove-Item $JettyZip -Force -ErrorAction SilentlyContinue }
        Write-Host "       Direct HTTP download failed, trying mvn dependency:get..." -ForegroundColor Yellow
        & mvn dependency:get "-Dartifact=org.eclipse.jetty:jetty-home:$TargetVer:zip" -Dtransitive=false
        $M2Zip = "$env:USERPROFILE\.m2\repository\org\eclipse\jetty\jetty-home\$TargetVer\jetty-home-$TargetVer.zip"
        if (Test-Path $M2Zip) {
            Copy-Item -Path $M2Zip -Destination $JettyZip -Force
            Write-Host "       Successfully cached Jetty ZIP to $JettyZip" -ForegroundColor Green
        } else {
            throw "Failed to download jetty-home-$TargetVer.zip."
        }
    }
} elseif (-not [string]::IsNullOrWhiteSpace($JettyZipPath)) {
    Write-Host "[1/5] Using specified Jetty ZIP: $JettyZip" -ForegroundColor Green
}

# Advisory check: warn if pom.xml Jetty version lags behind the bundled Portable Jetty version (never mutates pom.xml)
$PomJettyVerStr = $PomXml.project.properties.'org.eclipse.jetty.jetty-server.version'
if ($PomJettyVerStr -and $ResolvedJettyVer -and ($ResolvedJettyVer -gt [version]"0.0.0")) {
    try {
        $PomJettyVer = [version]$PomJettyVerStr.Trim()
        if ($PomJettyVer -lt $ResolvedJettyVer) {
            Write-Host "[NOTICE] pom.xml Jetty version ($PomJettyVer) is older than bundled Portable Jetty ($ResolvedJettyVer). Consider updating pom.xml before release." -ForegroundColor Yellow
        }
    } catch {}
}

# 2. Check or Build docs-web WAR
if (-not (Test-Path $WarFile)) {
    Write-Host "[2/5] $(Split-Path $WarFile -Leaf) not found. Building project with Maven..." -ForegroundColor Yellow
    Push-Location $ProjectRoot
    try {
        & mvn clean package -DskipTests
    } finally {
        Pop-Location
    }
    if (-not (Test-Path $WarFile)) {
        throw "Maven build finished but $WarFile was not generated."
    }
} else {
    Write-Host "[2/5] Using existing WAR: $WarFile" -ForegroundColor Green
}

# 3. Assemble Portable Staging Directory
$StagingRoot = "$OutputDirectory\portable-staging"
$BundleDir = "$StagingRoot\VBear-Docs-$AppVersion-portable"

if (Test-Path $StagingRoot) {
    Remove-Item -Path $StagingRoot -Recurse -Force
}
New-Item -ItemType Directory -Path $BundleDir -Force | Out-Null

Write-Host "[3/5] Extracting base Jetty 12 server..." -ForegroundColor Yellow
$TempExtract = "$StagingRoot\temp-jetty"
New-Item -ItemType Directory -Path $TempExtract -Force | Out-Null
Expand-Archive -Path $JettyZip -DestinationPath $TempExtract -Force

$ExtractedHome = Get-ChildItem -Path $TempExtract -Directory | Select-Object -First 1
if (-not $ExtractedHome) {
    throw "Invalid Jetty ZIP: no root directory found."
}
Move-Item -Path $ExtractedHome.FullName -Destination "$BundleDir\jetty-home"
Remove-Item -Path $TempExtract -Recurse -Force

Write-Host "[4/5] Initializing Jetty base modules & deploying application..." -ForegroundColor Yellow
Push-Location $BundleDir
try {
    # Find Java 25+ for start.d initialization
    $CandidateJdks = @()
    if ($env:JAVA_HOME) { $CandidateJdks += "$env:JAVA_HOME\bin\java.exe" }
    $CandidateJdks += @(
        "W:\developer\jdk-25*\bin\java.exe",
        "$ProjectRoot\jdk-25*\bin\java.exe",
        "$env:ProgramFiles\Eclipse Adoptium\jdk-25*\bin\java.exe",
        "$env:ProgramFiles\Java\jdk-25*\bin\java.exe"
    )
    $JavaCmd = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($JavaCmd) { $CandidateJdks += $JavaCmd.Source }

    $JavaBin = $null
    $prevEAP = $ErrorActionPreference
    $ErrorActionPreference = "SilentlyContinue"
    try {
        foreach ($cand in $CandidateJdks) {
            $resolvedList = Resolve-Path $cand -ErrorAction SilentlyContinue
            foreach ($r in $resolvedList) {
                if (Test-Path $r.Path) {
                    $verOutput = cmd /c "`"$($r.Path)`" -version 2>&1"
                    if ($verOutput -match 'version "(2[5-9]|[3-9][0-9]|[1-9][0-9]{2})(\.|")') {
                        $JavaBin = $r.Path
                        break
                    }
                }
            }
            if ($JavaBin) { break }
        }
    } finally {
        $ErrorActionPreference = $prevEAP
    }
    if (-not $JavaBin) {
        throw "Could not find a valid Java 25+ runtime for Jetty 12 initialization. Please set JAVA_HOME to JDK 25+."
    }
    Write-Host "       Using Java runtime for initialization: $JavaBin" -ForegroundColor Gray
    & $JavaBin -jar "jetty-home\start.jar" --create-startd --add-modules=ee10-deploy,http
    if (-not (Test-Path "$BundleDir\start.d")) {
        throw "Failed to initialize start.d directory in $BundleDir"
    }
} finally {
    Pop-Location
}

# Copy ROOT.war
if (-not (Test-Path "$BundleDir\webapps")) {
    New-Item -ItemType Directory -Path "$BundleDir\webapps" -Force | Out-Null
}
Copy-Item -Path $WarFile -Destination "$BundleDir\webapps\ROOT.war" -Force

# Create data directory
New-Item -ItemType Directory -Path "$BundleDir\data" -Force | Out-Null

# Copy FileImporter CLI tool (tools/file-importer/file-importer.jar + README.md)
$ImporterJar = "$ProjectRoot\docs-web\target\docs-web-$AppVersion-file-importer.jar"
if (Test-Path $ImporterJar) {
    New-Item -ItemType Directory -Path "$BundleDir\tools\file-importer" -Force | Out-Null
    Copy-Item -Path $ImporterJar -Destination "$BundleDir\tools\file-importer\file-importer.jar" -Force
    $ImporterReadme = "$ProjectRoot\tools\file-importer\README.md"
    if (Test-Path $ImporterReadme) {
        Copy-Item -Path $ImporterReadme -Destination "$BundleDir\tools\file-importer\README.md" -Force
    }
}

# Copy MoodleExamExporter fat JAR (tools/moodle-exporter/moodle-exporter.jar + README.md)
$MoodleExporterJar = "$ProjectRoot\docs-web\target\docs-web-$AppVersion-moodle-exporter.jar"
if (Test-Path $MoodleExporterJar) {
    New-Item -ItemType Directory -Path "$BundleDir\tools\moodle-exporter" -Force | Out-Null
    Copy-Item -Path $MoodleExporterJar -Destination "$BundleDir\tools\moodle-exporter\moodle-exporter.jar" -Force
    $MoodleExporterReadme = "$ProjectRoot\tools\moodle-exporter\README.md"
    if (Test-Path $MoodleExporterReadme) {
        Copy-Item -Path $MoodleExporterReadme -Destination "$BundleDir\tools\moodle-exporter\README.md" -Force
    }
}

# Copy VBear Desktop System-Tray Client (JDK 21+, tools/workflow-tray-client/)
$TrayClientJar = "$ProjectRoot\docs-web\target\docs-web-$AppVersion-vbear-tray.jar"
if (Test-Path $TrayClientJar) {
    $TrayDst = "$BundleDir\tools\workflow-tray-client"
    New-Item -ItemType Directory -Path $TrayDst -Force | Out-Null
    Copy-Item -Path $TrayClientJar -Destination "$TrayDst\vbear-tray.jar" -Force
    foreach ($TrayAsset in @("config.properties", "menu.txt", "start.bat", "README.md", "README.zh-TW.md")) {
        $AssetSrc = "$ProjectRoot\tools\workflow-tray-client\$TrayAsset"
        if (Test-Path $AssetSrc) {
            Copy-Item -Path $AssetSrc -Destination "$TrayDst\$TrayAsset" -Force
        }
    }
}

# Copy runtime scripts and README from templates
$TemplatesDir = "$ProjectRoot\scripts\templates"
if (Test-Path $TemplatesDir) {
    Copy-Item -Path "$TemplatesDir\*" -Destination $BundleDir -Force
}

# Copy Windows Portable Auto-Updater script to bundle root
$UpdaterScript = "$ProjectRoot\scripts\update-portable.ps1"
if (Test-Path $UpdaterScript) {
    Copy-Item -Path $UpdaterScript -Destination "$BundleDir\update-portable.ps1" -Force
}

# 4b. Resolve, Verify (SHA256SUMS), and Bundle Dual-Platform Restic Binaries (bin/restic.exe + bin/restic)
function Get-ResticSortVersion([string]$FileName) {
    if ($FileName -match '^restic_(\d+\.\d+\.\d+)_') {
        try { return [version]$Matches[1] } catch {}
    }
    return [version]"0.0.0"
}

function Get-LatestResticVersionFromWeb {
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    # Primary: follow-disabled redirect on GitHub /releases/latest (avoids GitHub API rate limits)
    try {
        $req = [System.Net.HttpWebRequest]::Create("https://github.com/restic/restic/releases/latest")
        $req.AllowAutoRedirect = $false
        $req.UserAgent = "VBear-Docs-Portable-Packager"
        $req.Timeout = 15000
        $resp = $req.GetResponse()
        try {
            $loc = $resp.Headers["Location"]
            if ($loc -and ($loc -match '/tag/v?(\d+\.\d+\.\d+)$')) {
                return $Matches[1]
            }
        } finally {
            $resp.Close()
        }
    } catch {
        Write-Host "       Warning: Redirect check for latest Restic failed ($($_.Exception.Message)). Trying GitHub API..." -ForegroundColor Yellow
    }

    # Fallback: GitHub REST API
    try {
        $headers = @{ "User-Agent" = "VBear-Docs-Portable-Packager"; "Accept" = "application/vnd.github+json" }
        $release = Invoke-RestMethod -Uri "https://api.github.com/repos/restic/restic/releases/latest" -Headers $headers -TimeoutSec 15
        if ($release.tag_name -and ($release.tag_name -match 'v?(\d+\.\d+\.\d+)$')) {
            return $Matches[1]
        }
    } catch {
        Write-Host "       Warning: GitHub API check for latest Restic failed ($($_.Exception.Message))." -ForegroundColor Yellow
    }
    return $null
}

function Verify-ResticSha256([string]$ShaSumsFile, [string]$AssetName, [string]$ArchivePath) {
    if (-not (Test-Path $ShaSumsFile) -or -not (Test-Path $ArchivePath)) { return $false }
    $expected = $null
    foreach ($line in (Get-Content -Path $ShaSumsFile -Encoding UTF8)) {
        if ($line -match '^([0-9a-fA-F]{64})\s+\*?\.?/?(.+)$') {
            if ($Matches[2].Trim() -eq $AssetName) {
                $expected = $Matches[1].ToLowerInvariant()
                break
            }
        }
    }
    if (-not $expected) { return $false }
    $actual = (Get-FileHash -Path $ArchivePath -Algorithm SHA256).Hash.ToLowerInvariant()
    return ($actual -eq $expected)
}

Write-Host "[4b/5] Resolving & bundling dual-platform Restic binaries (Windows + Linux x64)..." -ForegroundColor Yellow
$ResticDir = [System.IO.Path]::GetFullPath("$ProjectRoot\tools\restic")
if (-not (Test-Path $ResticDir)) {
    New-Item -ItemType Directory -Path $ResticDir -Force | Out-Null
}

$LocalResticVers = Get-ChildItem -Path $ResticDir -Filter "restic_*_windows_amd64.zip" -File -ErrorAction SilentlyContinue |
    Where-Object {
        $_.Length -gt 0 -and
        ($_.Name -match '^restic_(\d+\.\d+\.\d+)_windows_amd64\.zip$') -and
        (Test-Path (Join-Path $ResticDir "restic_$($Matches[1])_linux_amd64.bz2"))
    } |
    ForEach-Object { Get-ResticSortVersion $_.Name } |
    Sort-Object -Unique
$LocalBestResticVer = if ($LocalResticVers -and $LocalResticVers.Count -gt 0) { $LocalResticVers | Select-Object -Last 1 } else { $null }

$OnlineResticVerStr = Get-LatestResticVersionFromWeb
$ResolvedResticVer = $null

if ($OnlineResticVerStr) {
    $OnlineResticVer = [version]$OnlineResticVerStr
    if ($LocalBestResticVer -and ($LocalBestResticVer -ge $OnlineResticVer)) {
        $ResolvedResticVer = $LocalBestResticVer.ToString()
        Write-Host "       Local Restic cache is already up to date (v$ResolvedResticVer)." -ForegroundColor Green
    } else {
        $winAsset = "restic_${OnlineResticVerStr}_windows_amd64.zip"
        $linAsset = "restic_${OnlineResticVerStr}_linux_amd64.bz2"
        $sumsFile = Join-Path $ResticDir "restic_${OnlineResticVerStr}_SHA256SUMS"
        $winPath = Join-Path $ResticDir $winAsset
        $linPath = Join-Path $ResticDir $linAsset
        $baseUrl = "https://github.com/restic/restic/releases/download/v$OnlineResticVerStr"
        Write-Host "       Downloading Restic v$OnlineResticVerStr (Windows + Linux x64) + SHA256SUMS..." -ForegroundColor Yellow
        try {
            [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
            Invoke-WebRequest -Uri "$baseUrl/SHA256SUMS" -OutFile $sumsFile -UseBasicParsing -TimeoutSec 30
            Invoke-WebRequest -Uri "$baseUrl/$winAsset" -OutFile $winPath -UseBasicParsing -TimeoutSec 120
            Invoke-WebRequest -Uri "$baseUrl/$linAsset" -OutFile $linPath -UseBasicParsing -TimeoutSec 120

            if (-not (Verify-ResticSha256 $sumsFile $winAsset $winPath)) {
                throw "SHA-256 verification failed for $winAsset"
            }
            if (-not (Verify-ResticSha256 $sumsFile $linAsset $linPath)) {
                throw "SHA-256 verification failed for $linAsset"
            }
            $ResolvedResticVer = $OnlineResticVerStr
            Write-Host "       Downloaded and SHA-256 verified Restic v$ResolvedResticVer." -ForegroundColor Green
        } catch {
            Write-Host "       Warning: Failed to download/verify Restic v${OnlineResticVerStr}: $($_.Exception.Message)" -ForegroundColor Yellow
            Remove-Item -Path $sumsFile,$winPath,$linPath -Force -ErrorAction SilentlyContinue
            if ($LocalBestResticVer) {
                $ResolvedResticVer = $LocalBestResticVer.ToString()
                Write-Host "       Falling back to cached Restic v$ResolvedResticVer." -ForegroundColor Yellow
            }
        }
    }
} elseif ($LocalBestResticVer) {
    $ResolvedResticVer = $LocalBestResticVer.ToString()
    Write-Host "       Offline fallback: using highest-version local Restic cache (v$ResolvedResticVer)." -ForegroundColor Yellow
} else {
    Write-Host "       [WARNING] Offline and no local Restic cache found in $ResticDir. Portable package will omit bundled restic." -ForegroundColor Yellow
}

if ($ResolvedResticVer) {
    $ResticWinZip = Join-Path $ResticDir "restic_${ResolvedResticVer}_windows_amd64.zip"
    $ResticLinBz2 = Join-Path $ResticDir "restic_${ResolvedResticVer}_linux_amd64.bz2"
    $BundleBinDir = "$BundleDir\bin"
    New-Item -ItemType Directory -Path $BundleBinDir -Force | Out-Null

    # Extract Windows restic.exe
    $TempResticWin = "$StagingRoot\temp-restic-win"
    New-Item -ItemType Directory -Path $TempResticWin -Force | Out-Null
    Expand-Archive -Path $ResticWinZip -DestinationPath $TempResticWin -Force
    $WinExeFound = Get-ChildItem -Path $TempResticWin -Recurse -Filter "restic*.exe" -File | Select-Object -First 1
    if (-not $WinExeFound) {
        throw "Could not find restic*.exe inside $ResticWinZip"
    }
    $TargetWinExe = "$BundleBinDir\restic.exe"
    Copy-Item -Path $WinExeFound.FullName -Destination $TargetWinExe -Force
    Remove-Item -Path $TempResticWin -Recurse -Force -ErrorAction SilentlyContinue

    # Verify Windows PE header ('MZ')
    $winMagic = [System.IO.File]::ReadAllBytes($TargetWinExe)
    if ($winMagic.Length -lt 1024 -or $winMagic[0] -ne 0x4D -or $winMagic[1] -ne 0x5A) {
        throw "Extracted bin/restic.exe is not a valid Windows PE executable."
    }

    # Extract Linux x64 restic from .bz2 using Java + commons-compress (zero external bzip2 dependency)
    $TargetLinBin = "$BundleBinDir\restic"
    $TempBz2Dir = "$StagingRoot\temp-restic-bz2"
    New-Item -ItemType Directory -Path $TempBz2Dir -Force | Out-Null
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $CcJar = "$TempBz2Dir\commons-compress.jar"
        $CioJar = "$TempBz2Dir\commons-io.jar"
        $warArchive = [System.IO.Compression.ZipFile]::OpenRead($WarFile)
        try {
            $ccEntry = $warArchive.Entries | Where-Object { $_.FullName -like "WEB-INF/lib/commons-compress-*.jar" } | Select-Object -First 1
            if ($ccEntry) {
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($ccEntry, $CcJar, $true)
            }
            $cioEntry = $warArchive.Entries | Where-Object { $_.FullName -like "WEB-INF/lib/commons-io-*.jar" } | Select-Object -First 1
            if ($cioEntry) {
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($cioEntry, $CioJar, $true)
            }
        } finally {
            $warArchive.Dispose()
        }
        if (-not (Test-Path $CcJar)) {
            $m2Cc = Get-ChildItem -Path "$env:USERPROFILE\.m2\repository\org\apache\commons\commons-compress" -Recurse -Filter "commons-compress-*.jar" -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -notlike "*-sources.jar" -and $_.Name -notlike "*-javadoc.jar" } |
                Sort-Object Name | Select-Object -Last 1
            if ($m2Cc) { Copy-Item -Path $m2Cc.FullName -Destination $CcJar -Force }
        }
        if (-not (Test-Path $CioJar)) {
            $m2Cio = Get-ChildItem -Path "$env:USERPROFILE\.m2\repository\commons-io\commons-io" -Recurse -Filter "commons-io-*.jar" -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -notlike "*-sources.jar" -and $_.Name -notlike "*-javadoc.jar" } |
                Sort-Object Name | Select-Object -Last 1
            if ($m2Cio) { Copy-Item -Path $m2Cio.FullName -Destination $CioJar -Force }
        }
        if (-not (Test-Path $CcJar)) {
            throw "Could not locate commons-compress JAR to decompress $ResticLinBz2"
        }

        $Unbz2Java = "$TempBz2Dir\Unbz2.java"
        $javaSrc = @'
import java.io.*;
import java.nio.file.*;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
public class Unbz2 {
    public static void main(String[] args) throws Exception {
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(Path.of(args[0])));
             InputStream bz2 = new BZip2CompressorInputStream(raw);
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(Path.of(args[1])))) {
            bz2.transferTo(out);
        }
    }
}
'@
        [System.IO.File]::WriteAllText($Unbz2Java, $javaSrc, [System.Text.UTF8Encoding]::new($false))
        $bz2Cp = if (Test-Path $CioJar) { "$CcJar;$CioJar" } else { $CcJar }
        & $JavaBin -cp $bz2Cp $Unbz2Java $ResticLinBz2 $TargetLinBin
        if ($LASTEXITCODE -ne 0) {
            throw "Failed to decompress $ResticLinBz2 with Java commons-compress (exit $LASTEXITCODE)"
        }
    } finally {
        Remove-Item -Path $TempBz2Dir -Recurse -Force -ErrorAction SilentlyContinue
    }

    # Verify Linux ELF header (0x7F 'E' 'L' 'F')
    $linMagic = [System.IO.File]::ReadAllBytes($TargetLinBin)
    if ($linMagic.Length -lt 1024 -or $linMagic[0] -ne 0x7F -or $linMagic[1] -ne 0x45 -or $linMagic[2] -ne 0x4C -or $linMagic[3] -ne 0x46) {
        throw "Extracted bin/restic is not a valid Linux ELF executable."
    }
    Write-Host "       Bundled Restic v$ResolvedResticVer -> bin/restic.exe (PE) & bin/restic (Linux x64 ELF)." -ForegroundColor Green
}

# 5. Compress to Final Output ZIP
Write-Host "[5/5] Compressing portable distribution archive..." -ForegroundColor Yellow
$FinalZip = "$OutputDirectory\$OutputZipName"
if (Test-Path $FinalZip) {
    Remove-Item -Path $FinalZip -Force
}

Compress-Archive -Path "$BundleDir\*" -DestinationPath $FinalZip -Force

# Also sync to unzipped directory in output directory for immediate local use
$UnzippedTarget = "$OutputDirectory\VBear-Docs-$AppVersion-portable"
Write-Host "       Updating extracted folder: $UnzippedTarget..." -ForegroundColor Gray
if (Test-Path $UnzippedTarget) {
    Remove-Item -Path $UnzippedTarget -Recurse -Force -ErrorAction SilentlyContinue
}
New-Item -ItemType Directory -Path $UnzippedTarget -Force | Out-Null
Copy-Item -Path "$BundleDir\*" -Destination $UnzippedTarget -Recurse -Force

# Clean up staging directory
Remove-Item -Path $StagingRoot -Recurse -Force

$ZipSizeMB = [math]::Round((Get-Item $FinalZip).Length / 1MB, 2)
Write-Host ""
Write-Host "==========================================================" -ForegroundColor Green
Write-Host "  打包成功 (SUCCESS) !" -ForegroundColor Green
Write-Host "  輸出檔案: $FinalZip" -ForegroundColor Green
Write-Host "  檔案大小: $ZipSizeMB MB" -ForegroundColor Green
Write-Host "==========================================================" -ForegroundColor Green
