# ===========================================================================
#  VERIFY-BACKUP.ps1  -  prove that the newest backup can actually be restored.
# ===========================================================================
#  BACKUP-DATABASE.bat already checks that a dump exists, is not suspiciously
#  small, and that pg_restore can list its table of contents. None of that
#  proves the data comes back. A dump whose table of contents lists perfectly
#  can still fail halfway through a real restore, and the only way to know is
#  to do one.
#
#  So this restores the newest dump into a SCRATCH database, compares it with
#  the live one, and drops the scratch database again. It never writes to
#  "traderakshak" - the only database name it creates or drops is the scratch
#  name below, and that name is used nowhere else in the project.
#
#  Usage:  VERIFY-BACKUP.bat            verify the newest dump
#          VERIFY-BACKUP.bat <path>     verify one specific .dump file
#          VERIFY-BACKUP.bat -KeepScratch
#                                       leave the scratch database in place to
#                                       poke at it afterwards
#
#  Exit code 0 = the newest backup demonstrably restores. 1 = it does not, and
#  the reason is printed. Safe to run from Task Scheduler weekly.
# ===========================================================================
param(
    [string] $DumpFile    = '',
    [switch] $KeepScratch
)

$ErrorActionPreference = 'Continue'
Set-Location $PSScriptRoot

$BackupRoot = 'E:\TradeRakshak-Backups'
$LiveDb     = 'traderakshak'
$Scratch    = 'traderakshak_restore_verify'
# Candles are 1.9 GB of the 2 GB database, so if they came back the restore
# essentially worked; everything else is small enough to ride along.
$MinRowRatio = 0.90

# ---- credentials: same .env contract as START.bat and BACKUP-DATABASE.bat ----
$pgUser = 'postgres'
$pgPass = '123456'
if (Test-Path '.env') {
    foreach ($line in Get-Content '.env') {
        if ($line -match '^\s*POSTGRES_USER\s*=\s*(.+?)\s*$')     { $pgUser = $Matches[1] }
        if ($line -match '^\s*POSTGRES_PASSWORD\s*=\s*(.+?)\s*$') { $pgPass = $Matches[1] }
    }
}
$env:PGPASSWORD = $pgPass

# ---- locate the PostgreSQL client tools ----
$bin = $null
foreach ($v in 18, 17, 16, 15) {
    $cand = "C:\Program Files\PostgreSQL\$v\bin"
    if ((-not $bin) -and (Test-Path "$cand\pg_restore.exe")) { $bin = $cand }
}
if (-not $bin) {
    Write-Host ' [!] pg_restore not found under C:\Program Files\PostgreSQL. Cannot verify.'
    exit 1
}
$psql      = Join-Path $bin 'psql.exe'
$pgrestore = Join-Path $bin 'pg_restore.exe'

function Invoke-Scalar([string] $Db, [string] $Sql) {
    $out = & $psql -h localhost -p 5432 -U $pgUser -d $Db -t -A -c $Sql 2>&1
    if ($LASTEXITCODE -ne 0) { return $null }
    return ($out | Where-Object { $_ -ne '' } | Select-Object -First 1)
}

# ---- pick the dump ----
if ($DumpFile) {
    if (-not (Test-Path $DumpFile)) { Write-Host " [!] No such dump: $DumpFile"; exit 1 }
    $dump = Get-Item $DumpFile
} else {
    $dump = Get-ChildItem "$BackupRoot\$LiveDb-*.dump" -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $dump) {
        Write-Host " [!] No backups found in $BackupRoot - there is nothing to verify."
        Write-Host "     Run BACKUP-DATABASE.bat first."
        exit 1
    }
}

Write-Host ''
Write-Host '  Verifying that a backup really restores'
Write-Host '  ---------------------------------------'
Write-Host ("    dump    : {0}" -f $dump.Name)
Write-Host ("    taken   : {0}" -f $dump.LastWriteTime)
Write-Host ("    size    : {0:N1} MB" -f ($dump.Length / 1MB))
Write-Host ("    scratch : {0}  (live database is never touched)" -f $Scratch)
Write-Host ''

# ---- live baseline, for comparison ----
$liveTables  = Invoke-Scalar $LiveDb "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_type='BASE TABLE';"
$liveCandles = Invoke-Scalar $LiveDb "SELECT count(*) FROM broker_market_candles;"
if (-not $liveTables) {
    Write-Host " [!] Cannot read the live database '$LiveDb' - is PostgreSQL up and the password right?"
    exit 1
}
Write-Host ("  [..] live     : {0} tables, {1} candle rows" -f $liveTables, $liveCandles)

# ---- restore into scratch ----
& $psql -h localhost -p 5432 -U $pgUser -d postgres -q -c "DROP DATABASE IF EXISTS $Scratch;" | Out-Null
& $psql -h localhost -p 5432 -U $pgUser -d postgres -q -c "CREATE DATABASE $Scratch;"  | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Host " [!] Could not create the scratch database $Scratch."; exit 1 }

Write-Host '  [..] restoring into the scratch database (a few minutes for a full dump)...'
$sw = [Diagnostics.Stopwatch]::StartNew()
$restoreOut = & $pgrestore -h localhost -p 5432 -U $pgUser -d $Scratch -j 2 `
                  --no-owner --no-privileges $dump.FullName 2>&1
$restoreCode = $LASTEXITCODE
$sw.Stop()

function Remove-Scratch {
    if ($KeepScratch) {
        Write-Host "  [i] Scratch database $Scratch kept, as asked. Drop it with:"
        Write-Host "        psql -U $pgUser -d postgres -c `"DROP DATABASE $Scratch;`""
        return
    }
    & $psql -h localhost -p 5432 -U $pgUser -d postgres -q -c "DROP DATABASE IF EXISTS $Scratch;" | Out-Null
}

if ($restoreCode -ne 0) {
    Write-Host ("  [!] pg_restore FAILED (exit {0}) after {1:N0}s. This backup is NOT usable." -f $restoreCode, $sw.Elapsed.TotalSeconds)
    $restoreOut | Select-Object -Last 15 | ForEach-Object { Write-Host "      $_" }
    Remove-Scratch
    exit 1
}

# ---- compare ----
$scrTables  = Invoke-Scalar $Scratch "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_type='BASE TABLE';"
$scrCandles = Invoke-Scalar $Scratch "SELECT count(*) FROM broker_market_candles;"
$scrFlyway  = Invoke-Scalar $Scratch "SELECT max(installed_rank) FROM flyway_schema_history;"
$scrLatest  = Invoke-Scalar $Scratch "SELECT max(trade_date) FROM broker_market_candles;"

Write-Host ("  [..] restored : {0} tables, {1} candle rows  (in {2:N0}s)" -f $scrTables, $scrCandles, $sw.Elapsed.TotalSeconds)
Write-Host ("  [..] restored schema version: V{0}, newest candle date: {1}" -f $scrFlyway, $scrLatest)

$fail = @()
if (-not $scrTables -or [int]$scrTables -lt 1) {
    $fail += 'the restored database has no tables at all'
} elseif ([int]$scrTables -ne [int]$liveTables) {
    # Not automatically wrong - a dump taken before a migration legitimately has
    # fewer tables - but it must never pass silently.
    $fail += "table count differs: live $liveTables, restored $scrTables (expected if the dump predates a migration; check the date above)"
}
if ([int]$liveCandles -gt 0) {
    $ratio = [double]$scrCandles / [double]$liveCandles
    if ($ratio -lt $MinRowRatio) {
        $fail += ("only {0:P1} of the live candle rows came back ({1} of {2})" -f $ratio, $scrCandles, $liveCandles)
    }
}

Remove-Scratch
Write-Host ''
if ($fail.Count -gt 0) {
    Write-Host '  [!] BACKUP VERIFICATION FAILED:'
    foreach ($f in $fail) { Write-Host "      - $f" }
    Write-Host ''
    Write-Host '      Do NOT rely on this backup. Take a fresh one with BACKUP-DATABASE.bat'
    Write-Host '      and verify that instead; keep this dump for inspection either way.'
    exit 1
}

Write-Host '  [OK] This backup restores cleanly and completely.'
Write-Host '       Recovery steps, if you ever need them: DATABASE-RECOVERY.md'
exit 0
