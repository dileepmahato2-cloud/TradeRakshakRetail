@echo off
::  Rehearses this build's database migrations on a COPY of the server database.
::  Nothing here touches the server or the real local database - see REHEARSE-MIGRATION.ps1.
::
::  Examples:
::    REHEARSE-MIGRATION.bat
::    REHEARSE-MIGRATION.bat -Dump "E:\TradeRakshak-Backups\server.dump"
::    REHEARSE-MIGRATION.bat -Keep
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0REHEARSE-MIGRATION.ps1" %*
set "RC=%ERRORLEVEL%"
echo.
if "%RC%"=="0" (
    echo  Rehearsal finished. Closing in 20 seconds.
    timeout /t 20 /nobreak >nul 2>&1
) else (
    echo  Rehearsal did NOT pass - read the result above before deploying.
    pause
)
exit /b %RC%
