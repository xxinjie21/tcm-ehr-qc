@echo off
chcp 65001 >nul
cd /d "%~dp0"
where pwsh >nul 2>nul
if not errorlevel 1 goto runpwsh
where powershell >nul 2>nul
if not errorlevel 1 goto runwinps
echo PowerShell not found. Need Windows PowerShell or PowerShell 7.
echo.
pause
exit /b 1

:runpwsh
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-all.ps1" %*
goto done

:runwinps
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-all.ps1" %*

:done
echo.
pause
exit /b 0
