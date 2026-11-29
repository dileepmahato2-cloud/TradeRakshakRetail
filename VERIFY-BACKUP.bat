@echo off
::  Double-click to prove the newest database backup can actually be restored.
::
::  It restores the newest dump from E:\TradeRakshak-Backups into a throwaway
::  database called traderakshak_restore_verify, compares it against the live
::  one, then drops the throwaway. The live "traderakshak" database is never
::  written to, so this is safe to run at any time - including while the
::  application is running.
::
::  No Administrator rights needed. Takes a few minutes on a full dump.
::
::  Exit code 0 = the backup demonstrably restores, 1 = it does not.

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0VERIFY-BACKUP.ps1" %*
set "RC=%ERRORLEVEL%"

:: Hold the window open long enough to read the result, but never indefinitely -
:: this is meant to be schedulable, and a bare "pause" under Task Scheduler blocks
:: forever while looking exactly like a run that hung. Same idiom as START.bat:
:: timeout returns on its own; when stdin is redirected timeout refuses to run and
:: the fallback pause reads EOF and returns at once, which is what is wanted there.
echo.
timeout /t 20 /nobreak >nul 2>&1
if errorlevel 1 pause
exit /b %RC%
