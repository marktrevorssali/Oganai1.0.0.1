@echo off
setlocal
cd /d "%~dp0"
if exist "%~dp0dist\Oganai\Oganai.exe" (
  start "Oganai" "%~dp0dist\Oganai\Oganai.exe"
  exit /b 0
)
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" -Run
if errorlevel 1 pause
