@echo off
chcp 65001 >nul
cd /d "%~dp0"
where python >nul 2>nul
if errorlevel 1 goto nopy
python "%~dp0tools\reproduce.py" %*
echo.
pause
exit /b 0

:nopy
echo Python 3 not found on PATH.
echo Install Python 3 (python.org) and run this file again.
echo.
pause
exit /b 1
