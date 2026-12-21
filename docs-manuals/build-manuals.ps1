# Build VBear multi-language user manual PDFs from docs-manuals/src/manual_*.html
# Output: docs-manuals/dist/<localized_name>.pdf

$ErrorActionPreference = "Stop"

$localeFileNames = @{
    "zh_TW" = "繁體使用手冊.pdf"
    "zh_CN" = "简体使用手册.pdf"
    "en"    = "User Manual.pdf"
    "ja"    = "日本語ユーザーマニュアル.pdf"
    "vi"    = "Hướng dẫn sử dụng.pdf"
    "de"    = "Benutzerhandbuch.pdf"
    "fr"    = "Manuel utilisateur.pdf"
    "es"    = "Manual de usuario.pdf"
    "pt"    = "Manual do Utilizador.pdf"
    "pt_BR" = "Manual do Usuário (BR).pdf"
    "it"    = "Manuale utente.pdf"
    "pl"    = "Instrukcja obsługi.pdf"
    "ru"    = "Руководство пользователя.pdf"
    "el"    = "Εγχειρίδιο χρήστη.pdf"
    "sq_AL" = "Manuali i përdoruesit.pdf"
    "sr"    = "Корисничко упутство.pdf"
}

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$srcDir = Join-Path $scriptDir "src"
$distDir = Join-Path $scriptDir "dist"

if (-not (Test-Path $distDir)) {
    New-Item -ItemType Directory -Path $distDir | Out-Null
}

$browserCandidates = @(
    "C:\Program Files\Google\Chrome\Application\chrome.exe",
    "C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    "C:\Program Files\Microsoft\Edge\Application\msedge.exe"
)

$browser = $null
foreach ($candidate in $browserCandidates) {
    if (Test-Path $candidate) {
        $browser = $candidate
        break
    }
}

if (-not $browser) {
    Write-Error "Neither Google Chrome nor Microsoft Edge was found."
    exit 1
}

Write-Host "Using browser: $browser"

$htmlFiles = Get-ChildItem -Path $srcDir -Filter "manual_*.html" | Sort-Object Name
if ($htmlFiles.Count -eq 0) {
    Write-Warning "No manual_*.html files found in $srcDir"
    exit 0
}

foreach ($html in $htmlFiles) {
    $locale = $html.BaseName -replace '^manual_', ''
    $outName = if ($localeFileNames.ContainsKey($locale)) { $localeFileNames[$locale] } else { $locale + "_Manual.pdf" }
    $pdfPath = Join-Path $distDir $outName
    $fileUri = "file:///" + ($html.FullName -replace '\\', '/')

    Write-Host "Generating $pdfPath ..."
    & $browser --headless=new --disable-gpu --no-pdf-header-footer "--print-to-pdf=$pdfPath" $fileUri | Out-Null

    if (-not (Test-Path $pdfPath) -or (Get-Item $pdfPath).Length -eq 0) {
        Write-Error "Failed to generate PDF for $($html.Name)"
        exit 1
    }
    $sizeKb = [Math]::Round((Get-Item $pdfPath).Length / 1024, 1)
    Write-Host "  OK ($sizeKb KB)"
}

Write-Host "Done. Generated $($htmlFiles.Count) manual PDF(s) in $distDir."
