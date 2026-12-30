@echo off
setlocal
cd /d "%~dp0"

set "JAR_FILE=%~dp0vbear-tray.jar"
if not exist "%JAR_FILE%" (
    echo [ERROR] vbear-tray.jar not found in %~dp0
    pause
    exit /b 1
)

where javaw >nul 2>&1
if errorlevel 1 (
    echo [ERROR] JDK/JRE 21+ (javaw.exe) is required on PATH.
    echo Download Temurin JDK 21+: https://adoptium.net/
    pause
    exit /b 1
)

REM Launch silently without console window; forward any extra args (e.g. --user E12345 --interval 60)
start "" javaw -jar "%JAR_FILE%" %*
endlocal
