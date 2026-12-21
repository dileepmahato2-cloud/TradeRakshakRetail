<#
  Rehearses this build's database migrations on a COPY of the server database.

  Why this exists: a release that carries many unapplied migrations applies them all at the first
  boot, against live data, with only the pre-deploy dump behind it. This answers "will they apply
  cleanly" on a throwaway copy first, so the answer is known before the real database is touched.

  What it does NOT do, on purpose:
    - It never touches the server. It reads a dump file; it does not connect to production.
    - It never touches the real local database. The name `traderakshak` is refused outright.
    - It never starts the application. Flyway runs on its own, so no scheduled job, no broker
      call and no Telegram post can happen while a copy of real data is open.

  Usage
    .\REHEARSE-MIGRATION.ps1                       newest dump in E:\TradeRakshak-Backups
    .\REHEARSE-MIGRATION.ps1 -Dump C:\x\srv.dump   a particular dump
    .\REHEARSE-MIGRATION.ps1 -Keep                 leave the copy behind to look at
    .\REHEARSE-MIGRATION.ps1 -Yes                  do not ask before replacing the copy

    .\REHEARSE-MIGRATION.ps1 -Server 13.201.233.79 -SshKey C:\keys\server.pem
                                                   a TRUE server rehearsal: reads the server's own
                                                   Flyway version first and refuses to go on unless
                                                   the dump is at that same version

  Without -Server this rehearses whatever the dump holds. A dump from THIS machine proves only
  what this machine's migrations do, and this machine's history is not the server's - which is the
  mistake -Server exists to make impossible.

  To fetch a fresh dump from the server first:  .\COPY-SERVER-BACKUP.bat -User ubuntu -Key <pem>

  Not the same job as VERIFY-BACKUP.ps1, which also restores into a scratch database. That one
  asks "can the backup be restored at all", compares the result against the LIVE database and is
  safe to run weekly from Task Scheduler. This one asks "will this build's migrations apply to
  that data", reads the live database not at all, and runs Flyway with PRODUCTION's settings.
#>
[CmdletBinding()]
param(
    [string] $Dump,
    [string] $Database = 'traderakshak_rehearsal',
    [string] $BackupDir = 'E:\TradeRakshak-Backups',
    [string] $PgUser,
    [string] $PgPassword,
    [string] $PgHost    = 'localhost',
    [int]    $PgPort    = 5432,
    [switch] $Keep,
    [switch] $Yes,
    [string] $Server,
    [string] $SshUser   = 'ubuntu',
    [string] $SshKey,
    [string] $RemoteDir = '/opt/traderakshak'
)

# Not 'Stop'. Every native call below is checked through $LASTEXITCODE, and in Windows PowerShell
# 5.1 a native command's stderr under 2>&1 arrives as ErrorRecords - with 'Stop' the first harmless
# pg_restore warning about a missing role would end the script. VERIFY-BACKUP.ps1 does the same.
$ErrorActionPreference = 'Continue'
$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path

function Step($m) { Write-Host "  [..] $m" -ForegroundColor Cyan }
function Ok($m)   { Write-Host "  [OK] $m" -ForegroundColor Green }
function Warn($m) { Write-Host "  [!]  $m" -ForegroundColor Yellow }
function Fail($m) { Write-Host ""; Write-Host "  [!!] $m" -ForegroundColor Red; exit 1 }

Write-Host ""
Write-Host "  TradeRakshak - migration rehearsal" -ForegroundColor White
Write-Host "  ----------------------------------"
Write-Host ""

# ── 1. Refuse the dangerous targets before doing anything ──────────────────────
# The whole point is a throwaway copy. These names are not that, and a typo here would apply
# every outstanding migration to the database this machine actually uses.
$forbidden = @('traderakshak', 'postgres', 'template0', 'template1', 'traderakshak_restore_verify')
if ($forbidden -contains $Database.ToLower()) {
    Fail "-Database $Database is a real or already-spoken-for database on this machine. Pick a scratch name such as traderakshak_rehearsal."
}
if ($Database -notmatch '^[A-Za-z0-9_]+$') { Fail "-Database may only hold letters, digits and underscores." }
if ($Database -match 'prod') { Fail "-Database $Database looks like production. Refusing." }
Ok "Target is the scratch database '$Database' - not the real one."

# ── 2. The PostgreSQL tools ────────────────────────────────────────────────────
$pgBin = @(18, 17, 16, 15) |
    ForEach-Object { "C:\Program Files\PostgreSQL\$_\bin" } |
    Where-Object { Test-Path (Join-Path $_ 'psql.exe') } |
    Select-Object -First 1
if (-not $pgBin) { Fail "PostgreSQL client tools were not found under C:\Program Files\PostgreSQL." }
$psql      = Join-Path $pgBin 'psql.exe'
$pgRestore = Join-Path $pgBin 'pg_restore.exe'
$verText   = (& $psql --version) -join ' '
$localMajor = 0
if ($verText -match '(\d+)\.') { $localMajor = [int]$Matches[1] }
Ok "PostgreSQL client $localMajor at $pgBin"

# Credentials: the same .env contract as START.bat, BACKUP-DATABASE.bat and VERIFY-BACKUP.ps1, so
# a machine whose local password has been changed does not fail here with an auth error that looks
# like a rehearsal failure. Nothing written down here is not already the documented development
# default; production supplies its own through /etc/traderakshak.env.
$userGiven = $PSBoundParameters.ContainsKey('PgUser')
$passGiven = $PSBoundParameters.ContainsKey('PgPassword')
if (-not $userGiven) { $PgUser = if ($env:POSTGRES_USER) { $env:POSTGRES_USER } else { 'postgres' } }
if (-not $passGiven) { $PgPassword = if ($env:POSTGRES_PASSWORD) { $env:POSTGRES_PASSWORD } else { '123456' } }
$envFile = Join-Path $AppDir '.env'
if (Test-Path $envFile) {
    foreach ($line in Get-Content $envFile) {
        if (-not $userGiven -and $line -match '^\s*POSTGRES_USER\s*=\s*(.+?)\s*$')     { $PgUser = $Matches[1] }
        if (-not $passGiven -and $line -match '^\s*POSTGRES_PASSWORD\s*=\s*(.+?)\s*$') { $PgPassword = $Matches[1] }
    }
}
$env:PGPASSWORD = $PgPassword

# ── 2b. The server's own version, when one was named ───────────────────────────
# Asked FIRST, before a 100 MB restore, so a mismatched dump costs a few seconds and not four
# minutes. The number comes from PREDEPLOY-BACKUP.sh --print-version on the server, which is the
# one place that knows how to read DATABASE_URL - this script does not parse it a second time.
$serverVersion = $null
if ($Server) {
    foreach ($t in 'ssh') {
        if (-not (Get-Command $t -ErrorAction SilentlyContinue)) { Fail "$t is not on this PC. Windows 10 and 11 ship OpenSSH; turn it on in Optional Features." }
    }
    $sshOpts = @('-o', 'BatchMode=yes', '-o', 'ConnectTimeout=15')
    if ($SshKey) {
        if (-not (Test-Path $SshKey)) { Fail "-SshKey not found: $SshKey" }
        $sshOpts = @('-i', $SshKey) + $sshOpts
    }
    $target = "$SshUser@$Server"
    Step "Asking $Server which Flyway version it is on"
    $remote = & ssh @sshOpts $target "cd '$RemoteDir' && ./PREDEPLOY-BACKUP.sh --print-version" 2>&1
    if ($LASTEXITCODE -ne 0) {
        $why = ($remote | Select-Object -First 3) -join ' / '
        Fail "Could not read the server's version: $why`n       Checked: ssh $target, and $RemoteDir/PREDEPLOY-BACKUP.sh on it."
    }
    # The script prints one number; anything else means it printed a message instead.
    $serverVersion = ($remote | Where-Object { $_ -match '^\s*\d+\s*$' } | Select-Object -First 1)
    if (-not $serverVersion) {
        $why = ($remote | Select-Object -First 3) -join ' / '
        Fail "The server did not return a version number: $why"
    }
    $serverVersion = $serverVersion.Trim()
    Ok "The server is on Flyway version $serverVersion."
}

# ── 3. The dump ────────────────────────────────────────────────────────────────
if (-not $Dump) {
    if (-not (Test-Path $BackupDir)) { Fail "No -Dump given and $BackupDir does not exist." }
    $newest = Get-ChildItem $BackupDir -Filter '*.dump' -ErrorAction SilentlyContinue |
              Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $newest) { Fail "No dump file in $BackupDir. Fetch one with COPY-SERVER-BACKUP.bat first." }
    $Dump = $newest.FullName
    Warn "No -Dump given, so using the newest file in $BackupDir."
    Warn "If that is a LOCAL pre-migration dump, this rehearses the local database, not the server's."
}
if (-not (Test-Path $Dump)) { Fail "Dump not found: $Dump" }
$dumpFile = Get-Item $Dump
$dumpMb = [math]::Round($dumpFile.Length / 1MB, 1)
Ok "Dump: $($dumpFile.Name)  ($dumpMb MB, written $($dumpFile.LastWriteTime))"

Step "Checking the dump is readable"
$list = & $pgRestore --list $Dump 2>&1
if ($LASTEXITCODE -ne 0) {
    # A dump from a NEWER server cannot be read by an older pg_restore, and the message says so
    # only obliquely. Name the likely cause rather than leaving the reader with "unsupported".
    $why = ($list | Select-Object -First 2) -join ' / '
    Fail "pg_restore cannot read it: $why`n       If the server runs a newer PostgreSQL than $localMajor, the restore needs that version's pg_restore."
}
$tablesInDump = @($list | Where-Object { $_ -match 'TABLE DATA' }).Count
Ok "Readable - $tablesInDump tables with data."

# ── 4. The migrations this build carries ───────────────────────────────────────
$migDir = Join-Path $AppDir 'backend\src\main\resources\db\migration\postgresql'
if (-not (Test-Path $migDir)) { Fail "Migrations not found at $migDir" }
$migFiles = @(Get-ChildItem $migDir -Filter 'V*.sql')
Ok "This build carries $($migFiles.Count) migration files."

# ── 5. The Flyway jars, taken out of the jar we already build ──────────────────
# No new dependency: flyway-core, its PostgreSQL module and the driver are already inside the
# application jar, so the rehearsal runs the SAME Flyway version the server will.
$jar = Get-ChildItem (Join-Path $AppDir 'backend\target') -Filter 'traderakshak-backend-*.jar' -ErrorAction SilentlyContinue |
       Where-Object { $_.Name -notlike '*.original' -and $_.Length -gt 1MB } |
       Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $jar) { Fail "No application jar in backend\target. Run START.bat or INSTALL.bat once to build it." }
$newestMig = ($migFiles | Sort-Object LastWriteTime -Descending | Select-Object -First 1).LastWriteTime
if ($jar.LastWriteTime -lt $newestMig) {
    Warn "The jar is older than the newest migration file. The migrations are read from disk, so"
    Warn "this still rehearses the right files - but the jar's Flyway version may be behind."
}

$libs = Join-Path $env:TEMP 'tr-rehearsal-libs'
if (Test-Path $libs) { Remove-Item $libs -Recurse -Force }
New-Item -ItemType Directory $libs | Out-Null
Step "Unpacking the libraries from $($jar.Name)"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($jar.FullName)
try {
    # Everything in BOOT-INF/lib, not a hand-picked list. The first version of this picked
    # flyway-core, its PostgreSQL module, the driver and slf4j - which COMPILED fine and then died
    # at run time on NoClassDefFoundError: jackson/databind/ObjectMapper, because Flyway 10 loads
    # its configuration extensions reflectively. A compile cannot catch that, and the next missing
    # transitive dependency would not be caught either. Unpacking the lot removes the guesswork;
    # it is a temporary folder that this script deletes when it finishes.
    foreach ($e in $zip.Entries) {
        if ($e.FullName -like 'BOOT-INF/lib/*' -and $e.Name -like '*.jar') {
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path $libs $e.Name), $true)
        }
    }
} finally { $zip.Dispose() }
$libCount = @(Get-ChildItem $libs -Filter *.jar).Count
foreach ($needed in 'flyway-core', 'flyway-database-postgresql', 'postgresql-') {
    if (-not (Get-ChildItem $libs -Filter "$needed*.jar")) { Fail "$needed is not in $($jar.Name). Rebuild the jar." }
}
Ok "$libCount libraries unpacked."

# ── 6. Java ────────────────────────────────────────────────────────────────────
$java = @(
    (Join-Path $AppDir 'jdk21\bin\java.exe'),
    'C:\Program Files\Java\jdk-21\bin\java.exe',
    'C:\Program Files\Java\jdk-17\bin\java.exe'
) | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $java) {
    $java = (Get-Command java -ErrorAction SilentlyContinue).Source
    if (-not $java) { Fail "Java was not found. INSTALL.bat puts a portable JDK in jdk21\." }
}
Ok "Java: $java"

# ── 7. Replace the scratch database ────────────────────────────────────────────
$probe = & $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname = '$Database'" 2>&1
$probeRc = $LASTEXITCODE
if ($probeRc -ne 0) {
    $why = ($probe | Select-Object -First 2) -join ' / '
    Fail "Cannot reach PostgreSQL at ${PgHost}:${PgPort} as ${PgUser}: $why"
}
$exists = @($probe | Where-Object { $_ -match '^\s*1\s*$' }).Count -gt 0
if ($exists -and -not $Yes) {
    Write-Host ""
    Write-Host "  The scratch database '$Database' already exists and will be DROPPED and rebuilt." -ForegroundColor Yellow
    $answer = Read-Host "  Type yes to continue"
    if ($answer -ne 'yes') { Write-Host "  Nothing was changed."; exit 0 }
}
if ($exists) {
    Step "Dropping the old copy"
    & $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -q -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '$Database' AND pid <> pg_backend_pid()" | Out-Null
    & $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -q -c "DROP DATABASE ""$Database""" | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail "Could not drop $Database. Close anything connected to it." }
}
Step "Creating '$Database'"
& $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -q -c "CREATE DATABASE ""$Database""" | Out-Null
if ($LASTEXITCODE -ne 0) { Fail "Could not create $Database." }
Ok "Empty copy created."

# ── 8. Restore ─────────────────────────────────────────────────────────────────
Step "Restoring the dump (this is the slow part)"
$logDir = Join-Path $AppDir 'logs'
if (-not (Test-Path $logDir)) { New-Item -ItemType Directory $logDir | Out-Null }
$restoreLog = Join-Path $logDir 'rehearsal-restore.log'
$t0 = Get-Date
# --no-owner / --no-privileges: the server's roles do not exist here, and without these every
# object comes with an ALTER OWNER that fails and buries the real errors.
& $pgRestore -h $PgHost -p $PgPort -U $PgUser -d $Database --no-owner --no-privileges $Dump 2>&1 |
    Out-File $restoreLog -Encoding utf8
$restoreErrors = @(Get-Content $restoreLog -ErrorAction SilentlyContinue | Where-Object { $_ -match 'error:' }).Count
Ok ("Restored in {0:n0} s." -f ((Get-Date) - $t0).TotalSeconds)
if ($restoreErrors -gt 0) {
    Warn "$restoreErrors restore messages contained 'error:' - see $restoreLog"
    Warn "A dump taken with pg_dump -Fc usually restores with a few harmless ones (extensions, roles)."
}

# ── 8b. Is this copy actually the server's? ────────────────────────────────────
# The dump's version can only be read once it is restored, so the comparison happens here. If it
# disagrees with the server, the rehearsal stops BEFORE applying anything: a local dump rehearsed
# under a -Server flag would be a false assurance, which is worse than no rehearsal at all.
$copyVersion = (& $psql -h $PgHost -p $PgPort -U $PgUser -d $Database -tAc "SELECT COALESCE(MAX(version::int), 0) FROM flyway_schema_history WHERE success AND version ~ '^[0-9]+$'" 2>&1 |
    Where-Object { $_ -match '^\s*\d+\s*$' } | Select-Object -First 1)
if ($copyVersion) { $copyVersion = $copyVersion.Trim() } else { $copyVersion = '(unreadable)' }
Ok "The copy is on Flyway version $copyVersion."

if ($Server) {
    if ($copyVersion -ne $serverVersion) {
        Write-Host ""
        Write-Host "  The dump is NOT this server's current state." -ForegroundColor Red
        Write-Host "    server : $serverVersion"
        Write-Host "    dump   : $copyVersion   ($($dumpFile.Name))"
        Write-Host ""
        Write-Host "  Rehearsing it would prove the wrong thing. Take a fresh dump from the server:" -ForegroundColor Red
        Write-Host "    .\COPY-SERVER-BACKUP.bat -User $SshUser -Key <your .pem>"
        if (-not $Keep) {
            & $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -q -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '$Database' AND pid <> pg_backend_pid()" | Out-Null
            & $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -q -c "DROP DATABASE ""$Database""" | Out-Null
        }
        Remove-Item $libs -Recurse -Force -ErrorAction SilentlyContinue
        Write-Host ""
        exit 3
    }
    Ok "The dump matches the server exactly. This is a true server rehearsal."
}
else {
    Warn "No -Server given, so this proves only what the dump holds - not what the server will do."
}

# ── 9. The rehearsal itself ────────────────────────────────────────────────────
Write-Host ""
Step "Applying this build's migrations to the copy"
Write-Host ""
$url = "jdbc:postgresql://${PgHost}:${PgPort}/${Database}"
$driver = Join-Path $AppDir 'tools\migration-rehearsal\Rehearse.java'
$out = & $java -cp "$libs\*" $driver $url $PgUser $PgPassword $migDir 2>&1
$rc = $LASTEXITCODE
$out | ForEach-Object { Write-Host "      $_" }
Write-Host ""

function Get-Field($name) {
    $line = $out | Where-Object { $_ -match "^$name=" } | Select-Object -First 1
    if ($line) { ($line -split '=', 2)[1] } else { '' }
}
$startVersion = Get-Field 'START_VERSION'
$endVersion   = Get-Field 'END_VERSION'
$appliedCount = Get-Field 'APPLIED_COUNT'
$elapsed      = Get-Field 'ELAPSED_SECONDS'
$outstanding  = @($out | Where-Object { $_ -match '^STILL_OUTSTANDING=' })

# ── 10. Verdict ────────────────────────────────────────────────────────────────
Write-Host "  Result" -ForegroundColor White
Write-Host "  ------"
Write-Host "  Started at version : $startVersion"
Write-Host "  Ended at version   : $endVersion"
Write-Host "  Migrations applied : $appliedCount  (in $elapsed s)"
Write-Host "  Copy               : $Database on ${PgHost}:${PgPort}"
Write-Host ""

if ($rc -ne 0) {
    Write-Host "  VERDICT: the migrations did NOT apply cleanly." -ForegroundColor Red
    Write-Host "  Do not deploy. The copy has been left in place so the failure can be examined:" -ForegroundColor Red
    Write-Host "    & '$psql' -U $PgUser -d $Database -c ""SELECT version, description, success, installed_on FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 10"""
    Write-Host ""
    Remove-Item $libs -Recurse -Force -ErrorAction SilentlyContinue
    exit 2
}

if ($outstanding.Count -gt 0) {
    Write-Host "  VERDICT: applied, but something is still outstanding." -ForegroundColor Yellow
    $outstanding | ForEach-Object { Write-Host "    $_" -ForegroundColor Yellow }
    Write-Host ""
}
else {
    if ($Server) {
        Write-Host "  VERDICT: every migration applied cleanly, on a copy proven to match $Server" -ForegroundColor Green
        Write-Host "  at version $serverVersion. The same set will apply there." -ForegroundColor Green
    }
    else {
        Write-Host "  VERDICT: every migration applied cleanly on this dump." -ForegroundColor Green
        Write-Host "  This says nothing about the server - re-run with -Server to check that." -ForegroundColor Yellow
    }
    Write-Host ""
    Write-Host "  This proves the SCHEMA change works on this data. It does not prove the"
    Write-Host "  application behaves - for that, work docs\enhancement\07-regression.md."
    Write-Host ""
}

# ── 11. Tidy up ────────────────────────────────────────────────────────────────
Remove-Item $libs -Recurse -Force -ErrorAction SilentlyContinue
if ($Keep) {
    Write-Host "  The copy was kept. Point the app at it to try the screens:" -ForegroundColor Cyan
    Write-Host "    set DATABASE_URL=$url"
    Write-Host "  Drop it when finished:"
    Write-Host "    & '$psql' -U $PgUser -d postgres -c 'DROP DATABASE ""$Database""'"
}
else {
    Step "Dropping the copy (-Keep leaves it in place)"
    & $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -q -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '$Database' AND pid <> pg_backend_pid()" | Out-Null
    & $psql -h $PgHost -p $PgPort -U $PgUser -d postgres -q -c "DROP DATABASE ""$Database""" | Out-Null
    Ok "Copy dropped. The real database was never opened."
}
Write-Host ""
exit 0
