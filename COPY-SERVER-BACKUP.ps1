<#
  COPY-SERVER-BACKUP.ps1  -  run on your PC after PREDEPLOY-BACKUP.sh said "SAFE TO DEPLOY".

  Copies the newest predeploy dump from the server to E:\TradeRakshak-Backups, then proves
  the copy is whole (same byte size as on the server) and readable (pg_restore --list).
  A backup that exists only on the server is lost with the server.

  Usage:
    .\COPY-SERVER-BACKUP.bat -User ubuntu -Key "C:\keys\server.pem"
    .\COPY-SERVER-BACKUP.bat -User ubuntu -Key "C:\keys\server.pem" -Server 13.201.233.79

  It only reads from the server: it lists the backup folder and downloads one file.
  Exit code 0 = copied and verified, 1 = not.
#>
param(
    [string]$Server = $(if ($env:TR_SERVER) { $env:TR_SERVER } else { '13.201.233.79' }),
    [string]$User   = $env:TR_SSH_USER,
    [string]$Key    = $env:TR_SSH_KEY,
    [string]$RemoteDir = '~/traderakshak-backups',
    [string]$LocalDir  = 'E:\TradeRakshak-Backups'
)

function Fail($msg) { Write-Host "  [!]  $msg" -ForegroundColor Red; exit 1 }
function Ok($msg)   { Write-Host "  [OK] $msg" -ForegroundColor Green }

if (-not $User -or -not $Key) {
    Fail "Give the SSH login: -User <name> -Key <path to .pem>  (or set TR_SSH_USER and TR_SSH_KEY)."
}
if (-not (Test-Path -LiteralPath $Key)) { Fail "Key file not found: $Key" }
foreach ($t in 'ssh', 'scp') {
    if (-not (Get-Command $t -ErrorAction SilentlyContinue)) {
        Fail "$t not found. Enable Windows 'OpenSSH Client' (Settings > System > Optional features)."
    }
}

$target = "$User@$Server"
$sshOpts = @('-i', $Key, '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=15')

Write-Host "  [..] Finding the newest backup on $Server"
$remote = (& ssh @sshOpts $target "ls -1t $RemoteDir/*-predeploy-*.dump 2>/dev/null | head -1").Trim()
if ($LASTEXITCODE -ne 0 -or -not $remote) {
    Fail "No predeploy backup found in $RemoteDir on the server. Run ./PREDEPLOY-BACKUP.sh there first."
}
$remoteSize = [int64]((& ssh @sshOpts $target "stat -c %s '$remote'").Trim())
Write-Host "  [..] $remote ($([math]::Round($remoteSize / 1MB, 1)) MB)"

New-Item -ItemType Directory -Force -Path $LocalDir | Out-Null
$local = Join-Path $LocalDir (Split-Path $remote -Leaf)
& scp @sshOpts "${target}:$remote" $local
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $local)) { Fail "Download failed." }

$localSize = (Get-Item -LiteralPath $local).Length
if ($localSize -ne $remoteSize) {
    Remove-Item -LiteralPath $local -Force
    Fail "Copy is $localSize bytes, server file is $remoteSize. Deleted the partial copy; run again."
}
Ok "Copied: $local"

$pgRestore = @(18, 17, 16, 15) | ForEach-Object { "C:\Program Files\PostgreSQL\$_\bin\pg_restore.exe" } |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if ($pgRestore) {
    $list = & $pgRestore --list $local 2>&1
    if ($LASTEXITCODE -ne 0) { Fail "pg_restore cannot read the copy: $($list | Select-Object -First 3)" }
    if (-not ($list -match 'TABLE DATA public broker_market_candles ')) { Fail "The copy has no candle data." }
    Ok "Readable by pg_restore ($(@($list | Where-Object { $_ -match 'TABLE DATA' }).Count) tables with data)."
} else {
    Write-Host "  [..] pg_restore not on this PC; size check only."
}

Write-Host ""
Write-Host "  Backup is safe on this PC. You can deploy now." -ForegroundColor Green
exit 0
