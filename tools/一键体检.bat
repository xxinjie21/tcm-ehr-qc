@echo off
chcp 65001 >nul
cd /d "%~dp0"
where pwsh >nul 2>nul
if errorlevel 1 goto nopwsh
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-all.ps1" %*
echo.
pause
exit /b 0

:nopwsh
echo PowerShell 7 (pwsh) not found.
echo Install PowerShell 7, or run: powershell -ExecutionPolicy Bypass -File tools\run-all.ps1
echo.
pause
exit /b 1
