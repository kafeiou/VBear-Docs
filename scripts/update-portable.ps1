<#
.SYNOPSIS
    VBear Portable Auto-Updater for Windows (Release & Edge/Master channels).

.DESCRIPTION
    Checks GitHub for a newer VBear build and updates webapps\ROOT.war (and optionally
    jetty-home\) in place without touching the .\data directory.

    Supports two operating modes:
      1. Standalone / Task Scheduler mode (default):
         Downloads & validates the new WAR first -> gracefully stops Jetty -> backs up
         webapps\ROOT.war.bak -> swaps WAR -> optionally resets .\data from -ResetDataFrom ->
         starts Jetty silently in background -> health-checks GET /api/app -> automatically
         rolls back to ROOT.war.bak if startup health check fails.
      2. Embedded hook mode (-SkipStopStart):
         Ideal for calling inside an existing demo.bat (between stopping Jetty / resetting
         data.bak and starting Jetty). Only checks, downloads, verifies, and swaps ROOT.war.
         Network failures log a warning and return exit code 0 by default so demo.bat still
         starts the server cleanly.

    State (.vbear-updater-state.json) and logs (logs\updater.log) are stored in the Portable
    root directory OUTSIDE .\data so periodic data resets (e.g. demo.bat copying data.bak)
    never wipe version tracking.

.EXAMPLE
    # Standard Windows Portable user (latest stable GitHub Release, no token required):
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1

.EXAMPLE
    # Demo server embedded inside demo.bat (tracks rolling 'edge' Pre-release, no token required):
    powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0update-portable.ps1" -Channel edge -SkipStopStart

.EXAMPLE
    # Standalone Demo auto-updater with data.bak reset & dry-run check:
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1 -Channel edge -DryRun
    powershell -NoProfile -ExecutionPolicy Bypass -File .\update-portable.ps1 -Channel edge -ResetDataFrom data.bak
#>
[CmdletBinding()]
param(
    [ValidateSet("release", "edge")]
    [string]$Channel = "release",

    [string]$Repo = "kafeiou/VBear-Docs",
    [string]$WorkflowFile = "release-and-docker.yml",
    [string]$Branch = "master",
    [string]$PortableDir = "",

    # Optional GitHub Token (NOT required for public repos on either 'release' or 'edge' channel;
    # only needed for private repos, raising GitHub API rate limit, or Actions Artifact fallback).
    # Resolution order: -GitHubToken -> $env:VBEAR_GITHUB_TOKEN -> $env:GITHUB_TOKEN ->
    #                   <PortableDir>\.vbear-updater-token -> gh auth token
    [string]$GitHubToken = "",

    # Embedded mode: caller (e.g. demo.bat) handles stopping and starting Jetty.
    [switch]$SkipStopStart,

    # Optional: in standalone mode, wipe <PortableDir>\data and copy from this template folder
    # (relative to PortableDir or absolute path, e.g. "data.bak") while Jetty is stopped.
    [string]$ResetDataFrom = "",

    # Optional: also refresh jetty-home\ from the Portable ZIP archive.
    [switch]$UpdateJetty,

    [int]$Port = 8080,
    [int]$StopPort = 18080,
    [string]$StopKey = "vbear",
    [string]$JavaOptions = "",
    [string]$StartCommand = "",
    [string]$StopCommand = "",
    [int]$StopTimeoutSec = 45,
    [int]$HealthTimeoutSec = 90,

    # Force re-download and re-deploy even if local state already matches latest remote build.
    [switch]$Force,

    # Check remote version only; do not download, modify files, or stop/start Jetty.
    [switch]$DryRun,

    # When -SkipStopStart is set, exit non-zero on network/download errors instead of continuing.
    [switch]$FailOnError
)

$ErrorActionPreference = "Stop"

# Ensure TLS 1.2+ on Windows PowerShell 5.1
try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
} catch {}

Add-Type -AssemblyName System.IO.Compression.FileSystem

# ---------------------------------------------------------------------------
# 1. Resolve Portable Root Directory
# ---------------------------------------------------------------------------
if ([string]::IsNullOrWhiteSpace($PortableDir)) {
    if ((Test-Path (Join-Path $PSScriptRoot "webapps")) -or (Test-Path (Join-Path $PSScriptRoot "jetty-home"))) {
        $PortableDir = $PSScriptRoot
    } else {
        throw "Could not auto-detect Portable root directory from '$PSScriptRoot'. Please pass -PortableDir <path>."
    }
}
$PortableDir = (Resolve-Path $PortableDir).Path

$LogsDir   = Join-Path $PortableDir "logs"
$LogFile   = Join-Path $LogsDir "updater.log"
$StateFile = Join-Path $PortableDir ".vbear-updater-state.json"
$TokenFile = Join-Path $PortableDir ".vbear-updater-token"
$WebappsDir = Join-Path $PortableDir "webapps"
$TargetWar  = Join-Path $WebappsDir "ROOT.war"
$BackupWar  = Join-Path $WebappsDir "ROOT.war.bak"

if (-not (Test-Path $LogsDir)) {
    New-Item -ItemType Directory -Path $LogsDir -Force | Out-Null
}
if ((Test-Path $LogFile) -and ((Get-Item $LogFile).Length -gt 5MB)) {
    $OldLog = "$LogFile.old"
    if (Test-Path $OldLog) { Remove-Item -Path $OldLog -Force -ErrorAction SilentlyContinue }
    Move-Item -Path $LogFile -Destination $OldLog -Force -ErrorAction SilentlyContinue
}

function Write-Log {
    param(
        [string]$Message,
        [ValidateSet("INFO", "WARN", "ERROR", "OK")]
        [string]$Level = "INFO"
    )
    $ts = (Get-Date).ToString("yyyy-MM-dd HH:mm:ss")
    $line = "[$ts] [$Level] $Message"
    $color = switch ($Level) {
        "OK"    { "Green" }
        "WARN"  { "Yellow" }
        "ERROR" { "Red" }
        default { "Gray" }
    }
    Write-Host $line -ForegroundColor $color
    try {
        Add-Content -Path $LogFile -Value $line -Encoding UTF8
    } catch {}
}

# ---------------------------------------------------------------------------
# 2. Acquire Named Mutex to Prevent Overlapping Runs
# ---------------------------------------------------------------------------
$sha = [System.Security.Cryptography.SHA256]::Create()
try {
    $dirHash = ([System.BitConverter]::ToString($sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($PortableDir.ToLowerInvariant())))).Replace("-", "").Substring(0, 16)
} finally {
    $sha.Dispose()
}
$MutexName = "Local\VBearPortableUpdater_$dirHash"
$Mutex = New-Object System.Threading.Mutex($false, $MutexName)
$HasMutex = $false
try {
    try {
        $HasMutex = $Mutex.WaitOne(0, $false)
    } catch [System.Threading.AbandonedMutexException] {
        $HasMutex = $true
    }
    if (-not $HasMutex) {
        Write-Log "Another updater instance is already running for '$PortableDir'; skipping." "INFO"
        exit 0
    }

    # -----------------------------------------------------------------------
    # Helper Functions
    # -----------------------------------------------------------------------
    function Resolve-GitHubToken {
        if (-not [string]::IsNullOrWhiteSpace($GitHubToken)) { return $GitHubToken.Trim() }
        if (-not [string]::IsNullOrWhiteSpace($env:VBEAR_GITHUB_TOKEN)) { return $env:VBEAR_GITHUB_TOKEN.Trim() }
        if (-not [string]::IsNullOrWhiteSpace($env:GITHUB_TOKEN)) { return $env:GITHUB_TOKEN.Trim() }
        if (Test-Path $TokenFile) {
            foreach ($rawLine in (Get-Content -Path $TokenFile -Encoding UTF8)) {
                $t = $rawLine.Trim()
                if ($t -and -not $t.StartsWith("#")) { return $t }
            }
        }
        $ghCmd = Get-Command gh -ErrorAction SilentlyContinue
        if ($ghCmd) {
            try {
                $prevEAP = $ErrorActionPreference
                $ErrorActionPreference = "SilentlyContinue"
                $ghTok = & $ghCmd.Source auth token 2>$null
                $ErrorActionPreference = $prevEAP
                if ($LASTEXITCODE -eq 0 -and -not [string]::IsNullOrWhiteSpace($ghTok)) {
                    return ($ghTok | Select-Object -First 1).Trim()
                }
            } catch {}
        }
        return ""
    }

    function Invoke-GitHubApiJson {
        param([string]$Url, [string]$Token = "")
        $headers = @{
            "User-Agent"           = "VBear-Docs-Portable-Updater"
            "Accept"               = "application/vnd.github+json"
            "X-GitHub-Api-Version" = "2022-11-28"
        }
        if (-not [string]::IsNullOrWhiteSpace($Token)) {
            $headers["Authorization"] = "Bearer $Token"
        }
        $prevProgress = $ProgressPreference
        $ProgressPreference = 'SilentlyContinue'
        try {
            return Invoke-RestMethod -Uri $Url -Headers $headers -TimeoutSec 30 -ErrorAction Stop
        } finally {
            $ProgressPreference = $prevProgress
        }
    }

    function Save-StreamToFile {
        param(
            [string]$Url,
            [string]$OutFile,
            [string]$Token = "",
            [string]$Accept = "*/*",
            [int]$ConnectTimeoutSec = 30,
            [int]$ReadStallTimeoutSec = 60
        )
        # Step 1: Probe with AllowAutoRedirect = $false so we strip Authorization before
        # following redirects to pre-signed Azure Blob / AWS S3 URLs (PowerShell 5.1 fix).
        $req = [System.Net.HttpWebRequest]::Create($Url)
        $req.Method = "GET"
        $req.AllowAutoRedirect = $false
        $req.UserAgent = "VBear-Docs-Portable-Updater"
        $req.Accept = $Accept
        $req.Timeout = $ConnectTimeoutSec * 1000
        $req.ReadWriteTimeout = $ReadStallTimeoutSec * 1000
        if (-not [string]::IsNullOrWhiteSpace($Token)) {
            $req.Headers.Add("Authorization", "Bearer $Token")
        }
        if ($Url -like "https://api.github.com/*") {
            $req.Headers.Add("X-GitHub-Api-Version", "2022-11-28")
        }

        function Copy-ResponseStreamWithProgress {
            param([System.Net.WebResponse]$WebResp, [string]$DestPath)
            $totalBytes = $WebResp.ContentLength
            $inStream = $WebResp.GetResponseStream()
            $fs = [System.IO.File]::Create($DestPath)
            try {
                $buf = New-Object byte[] 131072
                [long]$written = 0
                $nextPct = 20
                [long]$nextChunkMB = 30
                while (($read = $inStream.Read($buf, 0, $buf.Length)) -gt 0) {
                    $fs.Write($buf, 0, $read)
                    $written += $read
                    if ($totalBytes -gt 0) {
                        $pct = [int](($written * 100) / $totalBytes)
                        if ($pct -ge $nextPct) {
                            Write-Log ("Download progress: {0}% ({1} / {2} MB)" -f $pct, [math]::Round($written / 1MB, 1), [math]::Round($totalBytes / 1MB, 1)) "INFO"
                            while ($nextPct -le $pct) { $nextPct += 20 }
                        }
                    } elseif (($written / 1MB) -ge $nextChunkMB) {
                        Write-Log ("Download progress: {0} MB received..." -f [math]::Round($written / 1MB, 1)) "INFO"
                        $nextChunkMB += 30
                    }
                }
            } finally {
                $fs.Dispose()
                $inStream.Dispose()
            }
        }

        $finalUrl = $null
        try {
            $resp = $req.GetResponse()
            try {
                $statusCode = [int]$resp.StatusCode
                if ($statusCode -ge 300 -and $statusCode -lt 400 -and $resp.Headers["Location"]) {
                    $finalUrl = $resp.Headers["Location"]
                } else {
                    Copy-ResponseStreamWithProgress -WebResp $resp -DestPath $OutFile
                    return
                }
            } finally {
                $resp.Close()
            }
        } catch [System.Net.WebException] {
            $httpResp = $_.Exception.Response
            if ($httpResp -and ([int]$httpResp.StatusCode -ge 300) -and ([int]$httpResp.StatusCode -lt 400) -and $httpResp.Headers["Location"]) {
                $finalUrl = $httpResp.Headers["Location"]
                $httpResp.Close()
            } else {
                throw
            }
        }

        # Step 2: Stream the redirected pre-signed URL without Authorization header
        $req2 = [System.Net.HttpWebRequest]::Create($finalUrl)
        $req2.Method = "GET"
        $req2.AllowAutoRedirect = $true
        $req2.UserAgent = "VBear-Docs-Portable-Updater"
        $req2.Timeout = $ConnectTimeoutSec * 1000
        $req2.ReadWriteTimeout = $ReadStallTimeoutSec * 1000
        $resp2 = $req2.GetResponse()
        try {
            Copy-ResponseStreamWithProgress -WebResp $resp2 -DestPath $OutFile
        } finally {
            $resp2.Close()
        }
    }

    function Test-ValidWarArchive {
        param([string]$WarPath)
        if (-not (Test-Path $WarPath)) { return $false }
        $size = (Get-Item $WarPath).Length
        if ($size -lt 5MB) {
            Write-Log "WAR file '$WarPath' is unexpectedly small ($size bytes)." "ERROR"
            return $false
        }
        try {
            $zip = [System.IO.Compression.ZipFile]::OpenRead($WarPath)
            try {
                $hasWebInf = $false
                foreach ($e in $zip.Entries) {
                    if ($e.FullName -like "WEB-INF/*") {
                        $hasWebInf = $true
                        break
                    }
                }
                if (-not $hasWebInf) {
                    Write-Log "WAR archive '$WarPath' does not contain WEB-INF/ entries." "ERROR"
                    return $false
                }
                return $true
            } finally {
                $zip.Dispose()
            }
        } catch {
            Write-Log "WAR integrity check failed for '$WarPath': $($_.Exception.Message)" "ERROR"
            return $false
        }
    }

    function Resolve-Java25 {
        $candidates = @()
        if ($env:JAVA_HOME) { $candidates += (Join-Path $env:JAVA_HOME "bin\java.exe") }
        $candidates += @(
            "W:\developer\jdk-25*\bin\java.exe",
            (Join-Path $PortableDir "jdk-25*\bin\java.exe"),
            "$env:ProgramFiles\Eclipse Adoptium\jdk-25*\bin\java.exe",
            "$env:ProgramFiles\Java\jdk-25*\bin\java.exe"
        )
        $pathJava = Get-Command java.exe -ErrorAction SilentlyContinue
        if ($pathJava) { $candidates += $pathJava.Source }

        $prevEAP = $ErrorActionPreference
        $ErrorActionPreference = "SilentlyContinue"
        try {
            foreach ($cand in $candidates) {
                $resolvedList = Resolve-Path $cand -ErrorAction SilentlyContinue
                foreach ($r in $resolvedList) {
                    if (Test-Path $r.Path) {
                        $verOut = cmd /c "`"$($r.Path)`" -version 2>&1"
                        if ($verOut -match 'version "(2[5-9]|[3-9][0-9]|[1-9][0-9]{2})(\.|")') {
                            return $r.Path
                        }
                    }
                }
            }
        } finally {
            $ErrorActionPreference = $prevEAP
        }
        throw "Java 25+ runtime not found. Set JAVA_HOME to JDK 25+ or add java.exe to PATH."
    }

    function Test-TcpPortOpen {
        param([int]$TargetPort, [int]$TimeoutMs = 300)
        $client = New-Object System.Net.Sockets.TcpClient
        try {
            $ar = $client.BeginConnect("127.0.0.1", $TargetPort, $null, $null)
            if ($ar.AsyncWaitHandle.WaitOne($TimeoutMs, $false)) {
                try {
                    $client.EndConnect($ar)
                    return $true
                } catch {
                    return $false
                }
            }
            return $false
        } finally {
            $client.Close()
        }
    }

    function Stop-VBearServer {
        param([string]$JavaBin)
        if (-not [string]::IsNullOrWhiteSpace($StopCommand)) {
            Write-Log "Executing custom StopCommand: $StopCommand" "INFO"
            cmd /c $StopCommand
        } else {
            if (-not (Test-TcpPortOpen -TargetPort $Port) -and -not (Test-TcpPortOpen -TargetPort $StopPort)) {
                Write-Log "Jetty is not currently listening on port $Port or stop port $StopPort." "INFO"
                return
            }
            $startJar = Join-Path $PortableDir "jetty-home\start.jar"
            if (Test-Path $startJar) {
                Write-Log "Sending graceful Jetty --stop signal (STOP.PORT=$StopPort)..." "INFO"
                $prevEAP = $ErrorActionPreference
                $ErrorActionPreference = "SilentlyContinue"
                try {
                    & $JavaBin "-DSTOP.PORT=$StopPort" "-DSTOP.KEY=$StopKey" -jar $startJar --stop 2>&1 | Out-Null
                } finally {
                    $ErrorActionPreference = $prevEAP
                }
            }
        }

        $deadline = (Get-Date).AddSeconds($StopTimeoutSec)
        while ((Get-Date) -lt $deadline) {
            if (-not (Test-TcpPortOpen -TargetPort $Port) -and -not (Test-TcpPortOpen -TargetPort $StopPort)) {
                Start-Sleep -Seconds 2
                Write-Log "Jetty stopped cleanly (ports $Port / $StopPort released)." "OK"
                return
            }
            Start-Sleep -Seconds 1
        }
        throw "Timed out after ${StopTimeoutSec}s waiting for Jetty to release port $Port / $StopPort."
    }

    function Start-VBearServer {
        param([string]$JavaBin)
        if (-not [string]::IsNullOrWhiteSpace($StartCommand)) {
            Write-Log "Executing custom StartCommand: $StartCommand" "INFO"
            cmd /c $StartCommand
            return
        }

        $docsHome = Join-Path $PortableDir "data"
        if (-not (Test-Path $docsHome)) {
            New-Item -ItemType Directory -Path $docsHome -Force | Out-Null
        }
        $startJar = Join-Path $PortableDir "jetty-home\start.jar"
        if (-not (Test-Path $startJar)) {
            throw "jetty-home\start.jar not found in '$PortableDir'."
        }
        $startD = Join-Path $PortableDir "start.d"
        $startIni = Join-Path $PortableDir "start.ini"
        if (-not (Test-Path $startD) -and -not (Test-Path $startIni)) {
            Write-Log "Initializing Jetty 12 start.d modules..." "INFO"
            Push-Location $PortableDir
            try {
                & $JavaBin -jar "jetty-home\start.jar" --create-startd --add-modules=ee10-deploy,http | Out-Null
            } finally {
                Pop-Location
            }
        }

        $jvmOpts = if (-not [string]::IsNullOrWhiteSpace($JavaOptions)) {
            $JavaOptions
        } elseif (-not [string]::IsNullOrWhiteSpace($env:JAVA_OPTIONS)) {
            $env:JAVA_OPTIONS
        } else {
            "-Dfile.encoding=UTF-8 -Xmx4g"
        }

        $stdoutLog = Join-Path $LogsDir "jetty-stdout.log"
        $stderrLog = Join-Path $LogsDir "jetty-stderr.log"
        $argLine = "$jvmOpts -Djava.awt.headless=true -Ddocs.home=`"$docsHome`" -Djetty.http.port=$Port -DSTOP.PORT=$StopPort -DSTOP.KEY=$StopKey -jar `"$startJar`" --module=ee10-deploy,http"

        Write-Log "Starting Jetty headless in background on port $Port..." "INFO"
        Start-Process -FilePath $JavaBin `
            -ArgumentList $argLine `
            -WorkingDirectory $PortableDir `
            -WindowStyle Hidden `
            -RedirectStandardOutput $stdoutLog `
            -RedirectStandardError $stderrLog | Out-Null
    }

    function Wait-VBearHealthy {
        $healthUrl = "http://127.0.0.1:$Port/api/app"
        $deadline = (Get-Date).AddSeconds($HealthTimeoutSec)
        Write-Log "Waiting for health check: $healthUrl (timeout ${HealthTimeoutSec}s)..." "INFO"
        while ((Get-Date) -lt $deadline) {
            try {
                $resp = Invoke-WebRequest -Uri $healthUrl -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
                if ($resp.StatusCode -eq 200) {
                    Write-Log "Health check PASSED (HTTP 200 from $healthUrl)." "OK"
                    return $true
                }
            } catch {}
            Start-Sleep -Seconds 2
        }
        Write-Log "Health check FAILED: no HTTP 200 from $healthUrl within ${HealthTimeoutSec}s." "ERROR"
        return $false
    }

    function Copy-FileWithRetry {
        param([string]$Source, [string]$Destination, [int]$Retries = 5)
        for ($i = 1; $i -le $Retries; $i++) {
            try {
                Copy-Item -Path $Source -Destination $Destination -Force
                return
            } catch {
                if ($i -eq $Retries) { throw }
                Write-Log "File copy retry $i/$Retries ('$Destination' locked): $($_.Exception.Message)" "WARN"
                Start-Sleep -Seconds 2
            }
        }
    }

    function Reset-DemoDataDirectory {
        param([string]$TemplateSource)
        $srcPath = if ([System.IO.Path]::IsPathRooted($TemplateSource)) {
            $TemplateSource
        } else {
            Join-Path $PortableDir $TemplateSource
        }
        if (-not (Test-Path $srcPath)) {
            throw "ResetDataFrom path does not exist: $srcPath"
        }
        $srcFull = (Resolve-Path $srcPath).Path
        $dataFull = [System.IO.Path]::GetFullPath((Join-Path $PortableDir "data"))
        if ($srcFull.TrimEnd('\').Equals($dataFull.TrimEnd('\'), [System.StringComparison]::OrdinalIgnoreCase)) {
            throw "ResetDataFrom cannot point to the 'data' directory itself."
        }
        Write-Log "Resetting '$dataFull' from template '$srcFull'..." "INFO"
        if (Test-Path $dataFull) {
            Remove-Item -Path $dataFull -Recurse -Force
        }
        Copy-Item -Path $srcFull -Destination $dataFull -Recurse -Force
        Write-Log "Data directory reset completed." "OK"
    }

    function Update-JettyHomeFromPortableZip {
        param([string]$PortableZipPath, [string]$StagingDir)
        $jettyExtract = Join-Path $StagingDir "portable-unzip"
        New-Item -ItemType Directory -Path $jettyExtract -Force | Out-Null
        $zip = [System.IO.Compression.ZipFile]::OpenRead($PortableZipPath)
        try {
            $jettyEntries = $zip.Entries | Where-Object { $_.FullName -like "jetty-home/*" -and -not $_.FullName.EndsWith("/") }
            if (-not $jettyEntries -or $jettyEntries.Count -eq 0) {
                Write-Log "Portable ZIP does not contain jetty-home/; skipping Jetty refresh." "WARN"
                return $false
            }
            foreach ($entry in $jettyEntries) {
                $destPath = Join-Path $jettyExtract ($entry.FullName.Replace("/", "\"))
                $destDir = Split-Path $destPath -Parent
                if (-not (Test-Path $destDir)) { New-Item -ItemType Directory -Path $destDir -Force | Out-Null }
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destPath, $true)
            }
        } finally {
            $zip.Dispose()
        }

        $newJetty = Join-Path $jettyExtract "jetty-home"
        $curJetty = Join-Path $PortableDir "jetty-home"
        $bakJetty = Join-Path $PortableDir "jetty-home.bak"
        if (Test-Path $bakJetty) { Remove-Item -Path $bakJetty -Recurse -Force }
        if (Test-Path $curJetty) { Move-Item -Path $curJetty -Destination $bakJetty -Force }
        Move-Item -Path $newJetty -Destination $curJetty -Force
        Write-Log "Updated jetty-home\ (previous copy backed up to jetty-home.bak)." "OK"
        return $true
    }

    # -----------------------------------------------------------------------
    # 3. Read Current Local State (Stored OUTSIDE .\data)
    # -----------------------------------------------------------------------
    $LocalState = $null
    if (Test-Path $StateFile) {
        try {
            $LocalState = Get-Content -Path $StateFile -Raw -Encoding UTF8 | ConvertFrom-Json
        } catch {
            Write-Log "Could not parse existing state file '$StateFile'; treating as uninitialized." "WARN"
        }
    }

    $Token = Resolve-GitHubToken
    Write-Log "Checking '$Repo' ($Channel channel) for updates [PortableDir=$PortableDir]..." "INFO"

    # -----------------------------------------------------------------------
    # 4. Query Remote Build Metadata
    # -----------------------------------------------------------------------
    $Remote = $null
    if ($Channel -eq "release") {
        $rel = Invoke-GitHubApiJson -Url "https://api.github.com/repos/$Repo/releases/latest" -Token $Token
        if (-not $rel -or -not $rel.tag_name) {
            throw "No latest release found on GitHub repo '$Repo'."
        }
        $warAsset = $rel.assets | Where-Object { $_.name -like "docs-web-*.war" -or $_.name -like "*.war" } | Select-Object -First 1
        if (-not $warAsset) {
            throw "Latest release '$($rel.tag_name)' does not contain a .war asset."
        }
        $portableAsset = $rel.assets | Where-Object { $_.name -like "*portable.zip" } | Select-Object -First 1
        $Remote = [PSCustomObject]@{
            Channel         = "release"
            BuildId         = "release:$($rel.tag_name):$($warAsset.updated_at)"
            Version         = $rel.tag_name
            CommitSha       = ""
            WarDownloadUrl  = $warAsset.browser_download_url
            WarAssetName    = $warAsset.name
            PortableUrl     = if ($portableAsset) { $portableAsset.browser_download_url } else { "" }
            ArtifactZipUrl  = ""
            PublishedAt     = $warAsset.updated_at
        }
    } else {
        # Primary (zero-token, fast GitHub Release CDN): rolling Pre-release tagged 'edge'
        $edgeRel = $null
        try {
            $edgeRel = Invoke-GitHubApiJson -Url "https://api.github.com/repos/$Repo/releases/tags/edge" -Token $Token
        } catch {
            Write-Log "Rolling 'edge' Pre-release not found ($($_.Exception.Message)); checking Actions artifact fallback..." "WARN"
        }

        if ($edgeRel -and $edgeRel.assets) {
            $warAsset = $edgeRel.assets | Where-Object { $_.name -like "docs-web-*.war" -or $_.name -like "*.war" } | Select-Object -First 1
            if (-not $warAsset) {
                throw "Rolling Pre-release 'edge' does not contain a .war asset."
            }
            $portableAsset = $edgeRel.assets | Where-Object { $_.name -like "*portable.zip" } | Select-Object -First 1
            $commitSha = ""
            $verLabel = "edge"
            if ($edgeRel.body -and ($edgeRel.body -match '\(([0-9a-f]{40})\)')) {
                $commitSha = $Matches[1]
                $verLabel = "edge@$($commitSha.Substring(0, 8))"
            } elseif ($edgeRel.body -and ($edgeRel.body -match '`([0-9a-f]{7,12})`')) {
                $commitSha = $Matches[1]
                $verLabel = "edge@$commitSha"
            }
            $Remote = [PSCustomObject]@{
                Channel         = "edge"
                SourceType      = "release-asset"
                BuildId         = "edge:asset-$($warAsset.id):$($warAsset.updated_at)"
                Version         = $verLabel
                CommitSha       = $commitSha
                WarDownloadUrl  = $warAsset.browser_download_url
                WarAssetName    = $warAsset.name
                PortableUrl     = if ($portableAsset) { $portableAsset.browser_download_url } else { "" }
                ArtifactZipUrl  = ""
                PublishedAt     = $warAsset.updated_at
            }
        } else {
            # Fallback for repos without a rolling 'edge' Pre-release: download latest Actions artifact (requires token)
            if ([string]::IsNullOrWhiteSpace($Token)) {
                throw "Rolling Pre-release 'edge' was not found on '$Repo', and no GitHub Token was provided for Actions artifact fallback."
            }
            $runsUrl = "https://api.github.com/repos/$Repo/actions/workflows/$WorkflowFile/runs?branch=$Branch&status=success&per_page=5"
            $runsResp = Invoke-GitHubApiJson -Url $runsUrl -Token $Token
            $latestRun = $runsResp.workflow_runs | Select-Object -First 1
            if (-not $latestRun) {
                throw "No successful workflow runs found for '$WorkflowFile' on branch '$Branch'."
            }
            $artResp = Invoke-GitHubApiJson -Url "https://api.github.com/repos/$Repo/actions/runs/$($latestRun.id)/artifacts" -Token $Token
            $artifact = $null
            if (-not $UpdateJetty) {
                # Prefer lightweight WAR-only artifact when available (2x+ faster download)
                $artifact = $artResp.artifacts | Where-Object { (-not $_.expired) -and ($_.name -like "vbear-docs-war-*") } | Select-Object -First 1
            }
            if (-not $artifact) {
                $artifact = $artResp.artifacts | Where-Object { (-not $_.expired) -and ($_.name -like "vbear-docs-*") -and ($_.name -notlike "vbear-docs-war-*") } | Select-Object -First 1
            }
            if (-not $artifact) {
                $artifact = $artResp.artifacts | Where-Object { (-not $_.expired) -and ($_.name -like "vbear-docs-*") } | Select-Object -First 1
            }
            if (-not $artifact) {
                throw "No unexpired 'vbear-docs-*' artifact found in run #$($latestRun.id)."
            }
            $shortSha = if ($latestRun.head_sha -and $latestRun.head_sha.Length -ge 8) { $latestRun.head_sha.Substring(0, 8) } else { "$($latestRun.head_sha)" }
            $Remote = [PSCustomObject]@{
                Channel         = "edge"
                SourceType      = "actions-artifact"
                BuildId         = "edge:run-$($latestRun.id):sha-${shortSha}:art-$($artifact.id)"
                Version         = "$($artifact.name)@$shortSha"
                CommitSha       = "$($latestRun.head_sha)"
                WarDownloadUrl  = ""
                WarAssetName    = ""
                PortableUrl     = ""
                ArtifactZipUrl  = $artifact.archive_download_url
                PublishedAt     = $artifact.updated_at
            }
        }
    }

    $CurrentBuildId = if ($LocalState -and $LocalState.buildId) { "$($LocalState.buildId)" } else { "<none>" }
    Write-Log "Local build : $CurrentBuildId" "INFO"
    Write-Log "Remote build: $($Remote.BuildId) ($($Remote.Version), updated $($Remote.PublishedAt))" "INFO"

    if (-not $Force -and ($CurrentBuildId -eq $Remote.BuildId) -and (Test-Path $TargetWar)) {
        Write-Log "Already up to date. No action needed." "OK"
        exit 0
    }

    if ($DryRun) {
        Write-Log "[DRY-RUN] Update available ($CurrentBuildId -> $($Remote.BuildId)). Skipping download and restart." "OK"
        exit 0
    }

    # -----------------------------------------------------------------------
    # 5. Download & Validate New Build BEFORE Stopping Server
    # -----------------------------------------------------------------------
    $TempStage = Join-Path $PortableDir (".updater-tmp-" + [Guid]::NewGuid().ToString("N").Substring(0, 8))
    New-Item -ItemType Directory -Path $TempStage -Force | Out-Null

    try {
        $StagedWar = Join-Path $TempStage "ROOT.war"
        $StagedPortableZip = $null

        if (-not [string]::IsNullOrWhiteSpace($Remote.WarDownloadUrl)) {
            Write-Log "Downloading $($Remote.Channel) WAR ($($Remote.WarAssetName))..." "INFO"
            Save-StreamToFile -Url $Remote.WarDownloadUrl -OutFile $StagedWar -Token $Token
            if ($UpdateJetty -and -not [string]::IsNullOrWhiteSpace($Remote.PortableUrl)) {
                $StagedPortableZip = Join-Path $TempStage "portable.zip"
                Write-Log "Downloading Portable ZIP for Jetty refresh..." "INFO"
                Save-StreamToFile -Url $Remote.PortableUrl -OutFile $StagedPortableZip -Token $Token
            }
        } else {
            $ArtifactZip = Join-Path $TempStage "artifact.zip"
            Write-Log "Downloading edge Actions artifact ($($Remote.Version))..." "INFO"
            Save-StreamToFile -Url $Remote.ArtifactZipUrl -OutFile $ArtifactZip -Token $Token -Accept "application/vnd.github+json"

            Write-Log "Extracting WAR from Actions artifact..." "INFO"
            $zip = [System.IO.Compression.ZipFile]::OpenRead($ArtifactZip)
            try {
                $warEntry = $zip.Entries | Where-Object { $_.Name -like "docs-web-*.war" -or $_.Name -like "*.war" } | Select-Object -First 1
                if (-not $warEntry) {
                    throw "Downloaded artifact does not contain a .war file."
                }
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($warEntry, $StagedWar, $true)

                if ($UpdateJetty) {
                    $portEntry = $zip.Entries | Where-Object { $_.Name -like "*portable.zip" } | Select-Object -First 1
                    if ($portEntry) {
                        $StagedPortableZip = Join-Path $TempStage "portable.zip"
                        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($portEntry, $StagedPortableZip, $true)
                    }
                }
            } finally {
                $zip.Dispose()
            }
            Remove-Item -Path $ArtifactZip -Force -ErrorAction SilentlyContinue
        }

        if (-not (Test-ValidWarArchive -WarPath $StagedWar)) {
            throw "Downloaded WAR failed integrity validation. Aborting without touching running server."
        }
        $warSizeMB = [math]::Round((Get-Item $StagedWar).Length / 1MB, 2)
        $warHash = (Get-FileHash -Path $StagedWar -Algorithm SHA256).Hash.ToLowerInvariant()
        Write-Log "Downloaded & verified new WAR ($warSizeMB MB, SHA256=$($warHash.Substring(0, 12))...)." "OK"

        # -------------------------------------------------------------------
        # 6. Stop Server (Standalone Mode) -> Swap WAR -> Start & Verify
        # -------------------------------------------------------------------
        $JavaBin = $null
        if (-not $SkipStopStart) {
            if ([string]::IsNullOrWhiteSpace($StopCommand) -or [string]::IsNullOrWhiteSpace($StartCommand)) {
                $JavaBin = Resolve-Java25
            }
            Stop-VBearServer -JavaBin $JavaBin
        }

        if (-not (Test-Path $WebappsDir)) {
            New-Item -ItemType Directory -Path $WebappsDir -Force | Out-Null
        }

        $HadBackup = $false
        if (Test-Path $TargetWar) {
            Copy-FileWithRetry -Source $TargetWar -Destination $BackupWar
            $HadBackup = $true
            Write-Log "Backed up previous WAR to '$BackupWar'." "INFO"
        }

        $JettyUpdated = $false
        try {
            if ($UpdateJetty -and $StagedPortableZip -and (Test-Path $StagedPortableZip)) {
                $JettyUpdated = Update-JettyHomeFromPortableZip -PortableZipPath $StagedPortableZip -StagingDir $TempStage
            }

            if (-not $SkipStopStart -and -not [string]::IsNullOrWhiteSpace($ResetDataFrom)) {
                Reset-DemoDataDirectory -TemplateSource $ResetDataFrom
            }

            Copy-FileWithRetry -Source $StagedWar -Destination $TargetWar
            Write-Log "Deployed new WAR to '$TargetWar'." "OK"
        } catch {
            Write-Log "Failed while deploying new files: $($_.Exception.Message)" "ERROR"
            if ($HadBackup -and (Test-Path $BackupWar)) {
                Write-Log "Restoring previous WAR from backup..." "WARN"
                Copy-FileWithRetry -Source $BackupWar -Destination $TargetWar
            }
            if ($JettyUpdated -and (Test-Path (Join-Path $PortableDir "jetty-home.bak"))) {
                Remove-Item -Path (Join-Path $PortableDir "jetty-home") -Recurse -Force -ErrorAction SilentlyContinue
                Move-Item -Path (Join-Path $PortableDir "jetty-home.bak") -Destination (Join-Path $PortableDir "jetty-home") -Force
            }
            if (-not $SkipStopStart) {
                Start-VBearServer -JavaBin $JavaBin
            }
            throw
        }

        if (-not $SkipStopStart) {
            Start-VBearServer -JavaBin $JavaBin
            if (-not (Wait-VBearHealthy)) {
                Write-Log "New version failed startup health check! Rolling back to previous WAR..." "ERROR"
                try { Stop-VBearServer -JavaBin $JavaBin } catch {}
                if ($HadBackup -and (Test-Path $BackupWar)) {
                    Copy-FileWithRetry -Source $BackupWar -Destination $TargetWar
                }
                if ($JettyUpdated -and (Test-Path (Join-Path $PortableDir "jetty-home.bak"))) {
                    Remove-Item -Path (Join-Path $PortableDir "jetty-home") -Recurse -Force -ErrorAction SilentlyContinue
                    Move-Item -Path (Join-Path $PortableDir "jetty-home.bak") -Destination (Join-Path $PortableDir "jetty-home") -Force
                }
                Start-VBearServer -JavaBin $JavaBin
                $recovered = Wait-VBearHealthy
                throw "Update rolled back because new build failed health check (rollback recovered=$recovered)."
            }
        }

        # -------------------------------------------------------------------
        # 7. Persist State File (OUTSIDE .\data)
        # -------------------------------------------------------------------
        $newState = [ordered]@{
            channel   = $Remote.Channel
            buildId   = $Remote.BuildId
            version   = $Remote.Version
            commitSha = $Remote.CommitSha
            warSha256 = $warHash
            updatedAt = (Get-Date).ToString("o")
        }
        $json = $newState | ConvertTo-Json -Depth 4
        [System.IO.File]::WriteAllText($StateFile, $json, [System.Text.UTF8Encoding]::new($false))
        Write-Log "Update SUCCESS -> $($Remote.BuildId) ($($Remote.Version)). State saved to '$StateFile'." "OK"
    } finally {
        if (Test-Path $TempStage) {
            Remove-Item -Path $TempStage -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
} catch {
    Write-Log "Updater error: $($_.Exception.Message)" "ERROR"
    if ($SkipStopStart -and -not $FailOnError) {
        Write-Log "Embedded -SkipStopStart mode: returning exit code 0 so caller script (e.g. demo.bat) continues starting Jetty." "WARN"
        exit 0
    }
    exit 1
} finally {
    if ($HasMutex) {
        try { $Mutex.ReleaseMutex() } catch {}
    }
    $Mutex.Dispose()
}
