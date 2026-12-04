@echo off
setlocal
rem Start the Vite dev server without relying on npm or a global PATH entry.
set "NODE_EXE="
for %%I in (node.exe) do if not "%%~$PATH:I"=="" set "NODE_EXE=%%~$PATH:I"
if not defined NODE_EXE if exist "D:\nodejs-v26\node.exe" set "NODE_EXE=D:\nodejs-v26\node.exe"
if not defined NODE_EXE if exist "%ProgramFiles%\nodejs\node.exe" set "NODE_EXE=%ProgramFiles%\nodejs\node.exe"
if not defined NODE_EXE (
  echo [ERROR] node.exe not found. Install Node.js or add its folder to PATH.
  exit /b 1
)
"%NODE_EXE%" "%~dp0node_modules\vite\bin\vite.js" %*