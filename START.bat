@echo off
setlocal EnableDelayedExpansion

:: ---------------------------------------------------------------------------
:: Re-invoke once with stderr discarded.
::
:: Windows emits a spurious "The system cannot find the drive specified" on stderr
:: while spawning child processes in this environment. It is cosmetic - the commands
:: succeed, exit codes are correct and the application starts - but it surfaces at
:: unpredictable points and reads like a failure. It was traced to stderr (0 on stdout,
:: 1 on stderr) after silencing every individual spawn failed to remove it.
::
:: Nothing that matters is lost: this script reports through echo (stdout), a failed
:: build is caught by the errorlevel check and reported explicitly, and the application
:: writes its own output to logs\startup.log. Remove TR_STDERR_QUIET to see raw stderr.
::
:: stderr is CAPTURED, not discarded. It used to be "2>nul", and that threw away the one
:: thing needed when startup actually fails: Spring writes its "APPLICATION FAILED TO START"
:: banner and the whole stack trace to stderr, so a context failure left logs\startup.log
:: ending at "Error starting ApplicationContext" with no cause anywhere on disk. On
:: 2026-11-30 the application died between DataInitializer and SymbolSchemaGuard and there
:: was no way to tell why - the reason had been deleted by this line. The console stays as
:: quiet as before; the text now lands in a file instead of nowhere.
:: ---------------------------------------------------------------------------
if not defined TR_STDERR_QUIET (
    set "TR_STDERR_QUIET=1"
    if not exist "%~dp0logs" mkdir "%~dp0logs" 2>nul
    rem A START.bat that is already running the app keeps startup.err.log open for its
    rem whole life, so a second START (a double-click to open the app) failed on this
    rem redirect with "being used by another process" and closed before it could say
    rem "already running" and open the browser. When the file is held, use a spare one.
    set "TR_ERRLOG=%~dp0logs\startup.err.log"
    ((echo ===== %DATE% %TIME% : START.bat =====)>>"!TR_ERRLOG!") 2>nul || (
        set "TR_ERRLOG=%~dp0logs\startup.err.2.log"
        ((echo ===== %DATE% %TIME% : START.bat =====)>>"!TR_ERRLOG!") 2>nul || set "TR_ERRLOG=%~dp0logs\startup.err.!RANDOM!.log"
    )
    call "%~f0" %* 2>>"!TR_ERRLOG!"
    exit /b !errorlevel!
)

title TradeRakshak TM v11.5
cd /d "%~dp0"
set "APP_DIR=%~dp0"

echo.
echo  ================================================================
echo   TradeRakshak TM v11.5 - Starting...
echo  ================================================================
echo.
echo  CLOSE THIS WINDOW to stop the application.
echo  ================================================================
echo.

:: Find Java (portable first, then system)
set "JAVA_HOME=%APP_DIR%jdk21"
set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not exist "%JAVA_EXE%" if exist "C:\Program Files\Java\jdk-17\bin\java.exe" set "JAVA_EXE=C:\Program Files\Java\jdk-17\bin\java.exe"
if not exist "%JAVA_EXE%" set "JAVA_EXE=java"
if not exist "%APP_DIR%jdk21\bin\java.exe" set "JAVA_HOME="

:: Find Maven (downloaded by INSTALL.bat, or on the system PATH)
set "MVN_EXE=%APP_DIR%mvn_home\bin\mvn.cmd"
if not exist "%MVN_EXE%" set "MVN_EXE="
if not defined MVN_EXE where mvn >nul 2>nul && set "MVN_EXE=mvn"
:: Last resort: the Maven wrapper shipped in backend\ (downloads Maven once into %USERPROFILE%\.m2).
if not defined MVN_EXE if exist "%APP_DIR%backend\mvnw.cmd" set "MVN_EXE=%APP_DIR%backend\mvnw.cmd"
:: The new Strategy Builder runs its backtests in Node.js 20+ (Application Settings > New Strategy Builder).
where node >nul 2>nul || echo  [!] Node.js was not found. The app starts, but Strategy Builder backtests will not run until Node.js 20+ is installed.

:: The rule engine is built from tools\strategy-builder\src into THREE artefacts, and the Maven
:: build below rebuilds none of them. A change to the engine source that is not rebuilt is the
:: worst kind of stale: the browser gets the new catalogue while the server keeps the old
:: evaluator, so a filter the screen offers silently scores zero on the server. On 2026-12-21 the
:: server engine was two indicator outputs behind for exactly this reason. Checked before
:: anything starts, and rebuilt when Node is present.
set "ENGINE_STALE="
for /f %%E in ('powershell -NoProfile -ExecutionPolicy Bypass -Command "$r='%APP_DIR%'; $src=Join-Path $r 'tools\strategy-builder\src'; if(-not (Test-Path $src)){'NO';exit}; $newest=(Get-ChildItem $src -Recurse -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1).LastWriteTime; $out=@((Join-Path $r 'backend\src\main\resources\strategy-builder\engine.mjs'), (Join-Path $r 'frontend\src\assets\strategy-builder\strategy-builder.js'), (Join-Path $r 'frontend\src\assets\strategy-builder\rule-worker.js')); $stale=$false; foreach($o in $out){ if(-not (Test-Path $o)){$stale=$true} elseif((Get-Item $o).LastWriteTime -lt $newest){$stale=$true} }; if($stale){'YES'}else{'NO'}" 2^>nul') do set "ENGINE_STALE=%%E"
if "%ENGINE_STALE%"=="YES" (
    echo.
    echo  [!] The rule engine bundles are older than their source.
    where node >nul 2>nul
    if errorlevel 1 (
        echo      Node.js is needed to rebuild them. The app will start, but the Scanner and the
        echo      server may not agree on what a filter means. Install Node.js 20+ and start again.
    ) else (
        echo  [..] Rebuilding the rule engine ^(browser and server^)...
        pushd "%APP_DIR%tools\strategy-builder"
        call npm run build:embed --silent
        call npm run build:server --silent
        popd
        copy /y "%APP_DIR%tools\strategy-builder\dist-embed\script\*.js" "%APP_DIR%frontend\src\assets\strategy-builder\" >nul 2>nul
        copy /y "%APP_DIR%tools\strategy-builder\dist-embed\worker\*.js" "%APP_DIR%frontend\src\assets\strategy-builder\" >nul 2>nul
        echo  [OK] Rule engine rebuilt.
    )
)

:: Detect whether the code has changed since the last build.
::   exit 0 = JAR is up to date         → run as-is
::   exit 1 = only backend (Java) stale → fast rebuild (reuse Angular build)
::   exit 2 = no JAR / frontend stale   → full rebuild (Angular + backend)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$r='%APP_DIR%'; $jar=Get-ChildItem (Join-Path $r 'backend\target') -Filter 'traderakshak-backend-*.jar' -ErrorAction SilentlyContinue | Where-Object { $_.Name -notlike '*.original' -and $_.Length -gt 1MB } | Sort-Object LastWriteTime -Descending | Select-Object -First 1; if(-not $jar){exit 2}; $jt=$jar.LastWriteTime; function Newest($p){$i=foreach($x in $p){if(Test-Path $x){Get-ChildItem $x -Recurse -File -ErrorAction SilentlyContinue}}; if($i){($i | Sort-Object LastWriteTime -Descending | Select-Object -First 1).LastWriteTime}else{[datetime]::MinValue}}; $be=Newest @((Join-Path $r 'backend\src\main\java'),(Join-Path $r 'backend\pom.xml'),(Join-Path $r 'backend\src\main\resources\application.yml'),(Join-Path $r 'backend\src\main\resources\db'),(Join-Path $r 'backend\src\main\resources\logback-spring.xml'),(Join-Path $r 'backend\src\main\resources\access'),(Join-Path $r 'backend\src\main\resources\strategy-builder'),(Join-Path $r 'backend\src\main\resources\support-templates'),(Join-Path $r 'website\TradeRakshak_Website.html')); $fe=Newest @((Join-Path $r 'frontend\src'),(Join-Path $r 'frontend\package.json'),(Join-Path $r 'frontend\package-lock.json'),(Join-Path $r 'frontend\angular.json'),(Join-Path $r 'frontend\tailwind.config.js'),(Join-Path $r 'frontend\tsconfig.json'),(Join-Path $r 'frontend\tsconfig.app.json')); $dist=Test-Path (Join-Path $r 'frontend\dist\traderakshak-frontend\browser'); if((-not $dist) -or ($fe -gt $jt)){exit 2}; if($be -gt $jt){exit 1}; exit 0" 2>nul
set "BUILD_MODE=%errorlevel%"

if "%BUILD_MODE%"=="0" goto :find_jar

if not defined MVN_EXE (
    if "%BUILD_MODE%"=="2" (
        echo  [!!] Application not built yet and Maven was not found.
        echo       Please run INSTALL.bat first.
    :: Release the start lock on the way out. A failed start used to keep it, so the very
    :: next click was refused with "already in progress" for a fault that had already ended.
    rmdir /s /q "%START_LOCK%" 2>nul
        pause
        exit /b 1
    )
    echo  [!] Code changed but Maven was not found - running the existing build.
    echo      Run INSTALL.bat to rebuild with your latest changes.
    goto :find_jar
)

echo.
if "%BUILD_MODE%"=="1" (
    echo  [..] Backend code changed - rebuilding ^(reusing Angular build^)...
    call "%MVN_EXE%" -f "%APP_DIR%backend\pom.xml" clean package -Dmaven.test.skip=true -Dfrontend.skip=true --no-transfer-progress
) else (
    echo  [..] Code changed - rebuilding application ^(this may take a few minutes^)...
    call "%MVN_EXE%" -f "%APP_DIR%backend\pom.xml" clean package -Dmaven.test.skip=true --no-transfer-progress
)
if errorlevel 1 (
    echo.
    echo  [!!] BUILD FAILED. See the messages above.
    echo       Starting the PREVIOUS build instead - your latest code changes are
    echo       NOT running until the build succeeds. Close this window to cancel.
    echo.
    timeout /t 10 /nobreak >nul 2>&1
)

:find_jar
:: Find runnable JAR: the NEWEST one, matching what INSTALL.bat builds and reports.
::
:: This used to take the LARGEST, to avoid the small .original library jar Maven leaves
:: behind during Spring Boot repackaging - but the filter already excludes that BY NAME,
:: so size was doing no work for its stated purpose while being actively wrong on a
:: version bump: with 11.5.0 and 11.6.0 both in target it launched whichever was bigger.
:: A jar can shrink between versions - dropping stale bundled assets does exactly that -
:: so the old build could win and the app would start on the version you did not build.
::
:: The size floor stays, as the guard against a half-written or stub jar.
set "JAR_FILE="
for /f "delims=" %%f in ('powershell -NoProfile -Command "$j=$null; foreach($f in @(Get-ChildItem -Path '%APP_DIR%backend\target' -Filter 'traderakshak-backend-*.jar' -ErrorAction SilentlyContinue)){ if($f.Name -notlike '*.original' -and $f.Length -gt 1MB -and (-not $j -or $f.LastWriteTime -gt $j.LastWriteTime)){$j=$f} }; if($j){$j.FullName}" 2^>nul') do set "JAR_FILE=%%f"

:: A jar over 1 MB is not necessarily one that can run. When Maven's repackage step fails -
:: most often because the application was still running and held the file - it leaves the PLAIN
:: jar behind: several megabytes, right name, no Spring Boot launcher inside. Starting that prints
:: only "no main manifest attribute", which says nothing about what to do next.
::
:: A repackaged jar stores its classes under BOOT-INF/, and a zip keeps its file names as plain
:: text, so findstr settles it in about 50 ms without unpacking anything. This was written with
:: PowerShell first; the quoting inside a for /f swallowed the result and the check passed the very
:: jar it exists to stop, which is why it is a single command now.
if defined JAR_FILE (
    findstr /m /c:"BOOT-INF/" "%JAR_FILE%" >nul 2>&1
    if errorlevel 1 (
        echo.
        echo  [ERROR] The build in backend\target cannot be started.
        echo       It is the plain jar Maven leaves behind when its repackage step fails, which
        echo       usually means the application was still running and held the file.
        echo.
        echo       Stop the application and build it again:
        echo           STOP.bat
        echo           cd backend ^&^& mvnw.cmd package -DskipTests
        echo.
        rmdir /s /q "%START_LOCK%" 2>nul
        pause
        exit /b 1
    )
)

if not defined JAR_FILE (
    echo  [!!] Application not built yet. Please run INSTALL.bat first.
    :: Release the start lock on the way out. A failed start used to keep it, so the very
    :: next click was refused with "already in progress" for a fault that had already ended.
    rmdir /s /q "%START_LOCK%" 2>nul
    pause
    exit /b 1
)

:: Load settings from .env
set "APP_PORT=8080"
:: Empty on purpose: without a JWT_SECRET in .env the application uses its own key in data\keys.
set "JWT_SECRET="
set "LOG_LEVEL=INFO"
set "DATABASE_URL=jdbc:postgresql://localhost:5432/traderakshak"
set "DB_DRIVER=org.postgresql.Driver"
set "POSTGRES_USER=postgres"
set "POSTGRES_PASSWORD=123456"
if exist ".env" (
    for /f "usebackq tokens=1,* delims==" %%a in (".env") do set "%%a=%%b"
)

:: .env spells it PORT, and INSTALL.bat maps it the same way. Without this the
:: port configured in .env was ignored and the app always came up on 8080.
if defined PORT set "APP_PORT=%PORT%"

set "SPRING_DATASOURCE_URL=%DATABASE_URL%"
set "SPRING_DATASOURCE_USERNAME=%POSTGRES_USER%"
set "SPRING_DATASOURCE_PASSWORD=%POSTGRES_PASSWORD%"
set "SPRING_DATASOURCE_DRIVER_CLASS_NAME=%DB_DRIVER%"

:: Refuse to start a second copy. The running JVM still holds logs\startup.log
:: open, so the redirect further down fails with "the process cannot access the
:: file", Java never launches, and the window prints "TradeRakshak stopped" - which
:: reads as START.bat being broken rather than as the app already running.
rem stderr is discarded here as well as stdout. This spawn emits a spurious "The system
rem cannot find the drive specified" on this machine - the command itself is correct
rem (errorlevel is right and the app starts), and only the errorlevel is used below, so
rem nothing real is hidden. It is bounded to this line by marker bisection.

:: A port check alone cannot stop two starts launched seconds apart: for the ~15 seconds
:: between launch and Java binding 8080, neither instance is listening yet, so both pass the
:: check and race. mkdir is atomic on NTFS - exactly one caller can create the directory - so
:: it closes that window. A lock older than 15 minutes is treated as stale, which recovers
:: automatically if a previous run was killed before it could clean up.
(netstat -ano 2>nul) | findstr /R /C:":%APP_PORT% .*LISTENING" >nul 2>&1
if not errorlevel 1 (
    echo.
    echo  ============================================================
    echo    TradeRakshak is ALREADY RUNNING on port %APP_PORT%
    echo.
    echo    Open it here:  http://localhost:%APP_PORT%
    echo.
    echo.
    echo    To RESTART instead, close this window, run STOP.bat, then START.bat.
    echo  ============================================================
    echo.
    :: Clicking START and getting only a refusal reads as "Start is broken". The app
    :: is up, so do the thing the click was actually asking for and open it.
    start "" /b powershell -NoProfile -WindowStyle Hidden -Command "Start-Process 'http://localhost:%APP_PORT%'" >nul 2>&1
    echo    Opening it in your browser...
echo.
echo    Volume Breakout: OFF until you enable it in Settings.
echo      volbreakout.enabled / auto.buy / auto.sell = false, mode = PAPER
echo      positionmonitor.enabled = false
echo    Nothing is finalized, no position is opened and no order is sent
echo    while those are off. Charges are now computed at Dhan's published
echo    rates, so net P/L no longer equals gross.
echo.
    echo.
    :: Wait, but never indefinitely.
    ::
    :: This was a bare "pause". Double-clicked that is right - the message needs reading - but
    :: started from a script or a scheduler, with a console attached and nothing to type into it,
    :: pause blocks forever: the window sits holding the message while nothing runs, which looks
    :: exactly like a start that hung. timeout returns on its own, so an unattended start always
    :: finishes. When stdin is redirected timeout refuses to run at all, and the fallback pause
    :: reads EOF and returns immediately, which is the behaviour wanted there too.
    timeout /t 15 /nobreak >nul 2>&1
    if errorlevel 1 pause
    exit /b 0
)

:: Checked AFTER the already-running test above, deliberately. A lock left behind by a start
:: that never cleaned up (window closed, machine slept, a shell job killed) must not stop us
:: opening a browser at an app that is plainly running - that made START look broken when all
:: the click needed was the browser. The lock guards only the race between two FRESH starts.
set "START_LOCK=%APP_DIR%runtime-tmp\.starting"
if not exist "%APP_DIR%runtime-tmp" mkdir "%APP_DIR%runtime-tmp" 2>nul
mkdir "%START_LOCK%" 2>nul
if errorlevel 1 (
    for /f %%A in ('powershell -NoProfile -Command "$d=Get-Item '%START_LOCK%' -EA SilentlyContinue; if($d -and ((Get-Date)-$d.CreationTime).TotalMinutes -lt 15){'BUSY'}else{'STALE'}" 2^>nul') do set "LOCK_STATE=%%A"
    if "!LOCK_STATE!"=="BUSY" (
        echo.
        echo  ============================================================
        echo    Another TradeRakshak start is already in progress.
        echo.
        echo    Wait for it to finish, then open  http://localhost:%APP_PORT%
        echo    If nothing starts, delete this folder and try again:
        echo      %START_LOCK%
        echo  ============================================================
        echo.
        pause
        exit /b 0
    )
    echo  [..] Clearing a stale start lock from an earlier run.
    rmdir /s /q "%START_LOCK%" 2>nul
    mkdir "%START_LOCK%" 2>nul
)


:: PostgreSQL readiness, tablespace and database all live in db-setup.bat so
:: INSTALL.bat and START.bat cannot drift apart again.
call "%~dp0db-setup.bat"
if errorlevel 1 (
    :: Release the start lock on the way out. A failed start used to keep it, so the very
    :: next click was refused with "already in progress" for a fault that had already ended.
    rmdir /s /q "%START_LOCK%" 2>nul
    pause
    exit /b 1
)

:: Back up before Flyway can alter the schema. Only when a migration file is newer
:: than the newest backup - so an ordinary restart is not slowed by a dump it does
:: not need, but a schema change never runs against an unprotected database.
set "NEED_BACKUP="
for /f %%B in ('powershell -NoProfile -Command "$m=$null; foreach($x in @(Get-ChildItem '%APP_DIR%backend\src\main\resources\db\migration' -Recurse -File -ErrorAction SilentlyContinue)){if(-not $m -or $x.LastWriteTime -gt $m.LastWriteTime){$m=$x}}; $b=$null; foreach($y in @(Get-ChildItem 'E:\TradeRakshak-Backups\traderakshak-*.dump' -ErrorAction SilentlyContinue)){if(-not $b -or $y.LastWriteTime -gt $b.LastWriteTime){$b=$y}}; if($m -and (-not $b -or $m.LastWriteTime -gt $b.LastWriteTime)){'YES'}else{'NO'}"') do set "NEED_BACKUP=%%B"
if "%NEED_BACKUP%"=="YES" (
    echo  [..] Schema change detected - backing up before it is applied.
    call "%~dp0BACKUP-DATABASE.bat" premigration
    if errorlevel 1 (
        echo.
        echo  [!] The pre-migration backup FAILED. Not starting.
        echo      Applying a schema change with no backup is how data gets lost.
        echo      Fix the backup, or start anyway with:  set SKIP_MIGRATION_BACKUP=1
        echo.
        if not "%SKIP_MIGRATION_BACKUP%"=="1" (
            :: Release the start lock on the way out. A failed start used to keep it, so the
            :: very next click was refused with "already in progress" long after the fault ended.
            rmdir /s /q "%START_LOCK%" 2>nul
            pause
            exit /b 1
        )
    )
)

:: JVM heap. Defaults suit a desktop; on a small server set JAVA_HEAP_OPTS in .env,
:: e.g. JAVA_HEAP_OPTS=-Xms160m -Xmx320m -XX:+UseSerialGC -Xss512k
::
:: On the Linux server use start-server.sh instead of launching the jar by hand.
:: `java -jar traderakshak.jar` passes NO heap argument, so the JVM takes its default
:: ceiling of a quarter of host RAM - about 512 MB on a 2 GB box - and the daily-bars
:: load then dies with an OutOfMemoryError inside Hibernate's row assembly. That error
:: does not look like one in the log: the bars loader catches Exception, so only an
:: Error escapes to print a stack, and the preceding GC thrash shows up as the same
:: query taking 11 seconds one hour and 33 the next.
::
:: Sized to THIS machine at every start (RAM and CPUs), unless .env pins a value:
::   under 3 GB RAM   heap 768m  Serial  DB pool 6   web threads 25
::   under 6 GB       heap 1536m G1      DB pool 10  web threads 40
::   larger           heap = 25% of RAM (max 4 GB), G1, DB pool 15, web threads 60
:: A desktop shares its memory with the browser and PostgreSQL, hence a quarter, not more.
set "TR_RAM_MB=" & set "TR_HEAP=" & set "TR_GC=" & set "TR_POOL=" & set "TR_THREADS=" & set "TR_CPUS="
for /f "tokens=1-6" %%a in ('powershell -NoProfile -Command "$r=[int]((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory/1MB); $c=[Environment]::ProcessorCount; if($r -lt 3072){$h=768;$g='serial';$p=6;$t=25}elseif($r -lt 6144){$h=1536;$g='g1';$p=10;$t=40}else{$h=[Math]::Min(4096,[int]($r*0.25));$g='g1';$p=15;$t=60}; if($c -le 1){$g='serial'}; $p=[Math]::Max(4,[Math]::Min($p,$c*4)); @($r,$c,$h,$g,$p,$t) -join ' '"') do (
    set "TR_RAM_MB=%%a" & set "TR_CPUS=%%b" & set "TR_HEAP=%%c" & set "TR_GC=%%d" & set "TR_POOL=%%e" & set "TR_THREADS=%%f"
)
if not defined TR_HEAP (set "TR_HEAP=2048" & set "TR_GC=g1" & set "TR_POOL=8" & set "TR_THREADS=25")
if "%TR_GC%"=="serial" (set "TR_GC_OPT=-XX:+UseSerialGC") else (set "TR_GC_OPT=-XX:+UseG1GC")
set /a TR_XMS=%TR_HEAP%/3
if %TR_XMS% LSS 256 set "TR_XMS=256"
if not defined JAVA_HEAP_OPTS set "JAVA_HEAP_OPTS=-Xms%TR_XMS%m -Xmx%TR_HEAP%m %TR_GC_OPT% -XX:MaxMetaspaceSize=256m -Xss512k"
if not defined DB_POOL_MAX set "DB_POOL_MAX=%TR_POOL%"
if not defined DB_POOL_MIN set "DB_POOL_MIN=2"
if not defined SERVER_THREADS_MAX set "SERVER_THREADS_MAX=%TR_THREADS%"
echo  Machine:    %TR_RAM_MB% MB RAM, %TR_CPUS% CPU(s)
echo  JVM:        %JAVA_HEAP_OPTS%
echo  DB pool:    max %DB_POOL_MAX%   web threads: max %SERVER_THREADS_MAX%

if not exist "%APP_DIR%logs" mkdir "%APP_DIR%logs"
if not exist "%APP_DIR%runtime-tmp" mkdir "%APP_DIR%runtime-tmp"

:: Open the browser once the app has had time to come up.
::
:: This was removed for a while when a stray "The system cannot find the drive specified"
:: was being hunted. That message turned out to be netstat's stderr inside a pipeline
:: (where "2>&1" binds to findstr, not netstat), which is fixed at the source now - and
:: this script also discards stderr wholesale via TR_STDERR_QUIET. So the launcher is
:: safe to run again, and clicking START does what it looks like it should do.
start "" /b powershell -NoProfile -WindowStyle Hidden -Command "Start-Sleep -Seconds 25; Start-Process 'http://localhost:%APP_PORT%'" >nul 2>&1

:: Launch ??? Java runs in foreground so closing this window stops the app
echo.
echo  Open browser at:  http://localhost:%APP_PORT%
echo  Login: superadmin@traderakshak.local ^(new database: first password is in data\FIRST-LOGIN.txt^)
echo  Startup log: %APP_DIR%logs\startup.log
echo.
echo  Candles:    1 hour, bars start 09:15 10:15 11:15 12:15 13:15 14:15 15:15 ^(livecandle.interval.minutes^)
echo  Trade legs: BUY 15:15  ^|  SELL the next trading day's close
echo              Both legs sit on a bar start. At 2 hours only 15:15 did - a 10:15
echo              lookup silently resolved to the 11:15 bar and priced the trade an
echo              hour late ^(V54^). At 1 hour both land exactly.
echo  Calendar:   NSE trading holidays are fetched on startup when the year is empty,
echo              then refreshed daily at 06:00 IST. Without them the data-health
echo              panel reports every holiday as a session missing its candles.
echo  Stopping:   use STOP.bat, or close this window. Either way the open candle is
echo              saved on the way out; Task Manager End-task loses up to an hour.
echo.
echo  ================================================================
echo   CLOSE THIS WINDOW = STOP THE APPLICATION
echo  ================================================================
echo.
:: Release the start lock as soon as the app listens on its port. It used to be released only after
:: java exited, and closing this window (the normal way to stop) skips that line, so the next START
:: within 15 minutes said "Another start is already in progress". Once the port is open, the
:: already-running check above stops a second start, so the lock is no longer needed.
start "" /b powershell -NoProfile -Command "$t=(Get-Date).AddMinutes(10); while((Get-Date) -lt $t){ if(Get-NetTCPConnection -LocalPort %APP_PORT% -State Listen -EA SilentlyContinue){break}; Start-Sleep -Seconds 2 }; Remove-Item -LiteralPath '%START_LOCK%' -Recurse -Force -EA SilentlyContinue" >nul 2>&1
"%JAVA_EXE%" %JAVA_HEAP_OPTS% ^
  --add-opens=java.base/sun.nio.ch=ALL-UNNAMED ^
  -Djava.net.preferIPv4Stack=true ^
  -Djava.io.tmpdir="%APP_DIR%runtime-tmp" ^
  -Dspring.profiles.active=dev ^
  -DPORT=%APP_PORT% ^
  -DJWT_SECRET=%JWT_SECRET% ^
  -DDATABASE_URL=%DATABASE_URL% ^
  -DPOSTGRES_USER=%POSTGRES_USER% ^
  -DPOSTGRES_PASSWORD=%POSTGRES_PASSWORD% ^
  -DDB_DRIVER=%DB_DRIVER% ^
  "-Dspring.datasource.url=%DATABASE_URL%" ^
  "-Dspring.datasource.username=%POSTGRES_USER%" ^
  "-Dspring.datasource.password=%POSTGRES_PASSWORD%" ^
  "-Dspring.datasource.driver-class-name=%DB_DRIVER%" ^
  -Dspring.flyway.enabled=true ^
  -DCORS_ORIGINS=http://localhost:%APP_PORT% ^
  -jar "%JAR_FILE%" > "%APP_DIR%logs\startup.log" 2>&1

if errorlevel 1 (
    echo.
    echo  [!!] TradeRakshak could not start. See logs\startup.log
    echo.
    echo  Last startup details:
    powershell -NoProfile -Command "Get-Content -Path '%APP_DIR%logs\startup.log' -Tail 40"
    echo.
    echo  If the log says "Unable to establish loopback connection",
    echo  Windows networking/Winsock is blocking Java local server startup.
    echo  Open Command Prompt as Administrator, run:
    echo      netsh winsock reset
    echo  Then restart Windows and run START.bat again.
)

echo.
rmdir /s /q "%START_LOCK%" 2>nul
echo  ================================================================
echo   TradeRakshak stopped. Your data is saved.
echo  ================================================================
echo.
pause
