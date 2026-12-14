@echo off
::  Copies the newest server backup (made by PREDEPLOY-BACKUP.sh) to E:\TradeRakshak-Backups
::  and checks the copy. Example:
::    COPY-SERVER-BACKUP.bat -User ubuntu -Key "C:\keys\server.pem"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0COPY-SERVER-BACKUP.ps1" %*
set "RC=%ERRORLEVEL%"
echo.
timeout /t 20 /nobreak >nul 2>&1
if errorlevel 1 pause
exit /b %RC%
