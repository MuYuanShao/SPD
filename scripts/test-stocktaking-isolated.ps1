param([int]$Port = 15388, [switch]$BusinessUI, [switch]$Regression)
if ($Regression) {
    if ($BusinessUI) { throw "Run -Regression and -BusinessUI separately" }
    $Port = 34317
}
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
Set-Location $repo
# Use a new PowerShell process so temporary credentials never replace settings in the caller.
if (-not (Get-Command Get-CimInstance -ErrorAction SilentlyContinue)) { throw "CIM is required for owned process cleanup" }
$null = Get-CimInstance Win32_Process -Filter "ProcessId=$PID"
$report = 'backend/target/surefire-reports/TEST-com.hospital.spd.supplychain.service.StocktakingScannerTest.xml'
if (!(Test-Path $report)) { throw "Run mvn -f backend/pom.xml -Dtest=StocktakingScannerTest test first" }
$xml = [xml](Get-Content -Raw $report)
$cp = ($xml.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
if (!$cp) { throw "Missing test classpath" }
foreach ($p in @(11818,11820 | Where-Object { !$Regression })) {
    if ([System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $p) { throw "Port $p already in use" }
}
$mysqlBase = 'C:\Program Files\MySQL\MySQL Server 8.4'
$mysqld = Join-Path $mysqlBase 'bin\mysqld.exe'
$mysql = Join-Path $mysqlBase 'bin\mysql.exe'
$mysqladmin = Join-Path $mysqlBase 'bin\mysqladmin.exe'
$runtime = Join-Path $repo ('output\stocktaking-mysql-' + [guid]::NewGuid().ToString('N'))
Write-Host $runtime
$data = Join-Path $runtime 'data'
New-Item -ItemType Directory -Path $data -Force | Out-Null
$testPassword = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$server = $null
$testExitCode = 1
if ([System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $Port) {
    throw "Test port $Port is occupied. Choose another isolated port."
}
try {
    & $mysqld --no-defaults "--basedir=$mysqlBase" "--datadir=$data" --initialize-insecure "--log-error=$runtime\initialize.log"
    if ($LASTEXITCODE -ne 0) { throw "Isolated MySQL initialization failed: $runtime" }
    $args = @('--no-defaults', "--basedir=`"$mysqlBase`"", "--datadir=`"$data`"", '--bind-address=127.0.0.1',
        "--port=$Port", '--mysqlx=OFF', '--skip-log-bin', '--secure-file-priv=NULL', '--persisted-globals-load=OFF',
        "--log-error=`"$runtime\server.log`"")
    $server = Start-Process -FilePath $mysqld -ArgumentList $args -WindowStyle Hidden -PassThru
    $env:MYSQL_PWD = ''
    $ready = $false
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        $server.Refresh()
        if ($server.HasExited) { throw "Isolated MySQL exited: $runtime\server.log" }
        $probe = New-Object System.Net.Sockets.TcpClient
        try {
            $probe.Connect('127.0.0.1', $Port)
            $ready = $true
            break
        } catch [System.Net.Sockets.SocketException] {
            # Startup is still in progress.
        } finally { $probe.Dispose() }
        Start-Sleep -Milliseconds 500
    }
    if (-not $ready) { throw 'Isolated MySQL startup timed out' }
    # Check the server's own data path in addition to the process identity.
    $owner = Get-CimInstance Win32_Process -Filter "Name='mysqld.exe'" | Where-Object {
        ($_.ProcessId -eq $server.Id -or $_.ParentProcessId -eq $server.Id) -and
        $_.ExecutablePath -eq $mysqld -and $_.CommandLine -and $_.CommandLine.Contains($data)
    }
    if (-not $owner) { throw 'Cannot verify the temporary MySQL process' }
    $actual = & $mysql --no-defaults --protocol=TCP --host=127.0.0.1 "--port=$Port" --user=root --batch --raw --skip-column-names -e "SELECT @@datadir"
    if ($LASTEXITCODE -ne 0 -or [IO.Path]::GetFullPath($actual).TrimEnd('\') -ne $data) {
        throw 'Test listener belongs to a different data directory. Refusing connection.'
    }
    "ALTER USER 'root'@'localhost' IDENTIFIED BY '$testPassword';" |
        & $mysql --no-defaults --protocol=TCP --host=127.0.0.1 "--port=$Port" --user=root --batch
    if ($LASTEXITCODE -ne 0) { throw 'Isolated MySQL password initialization failed' }
    $env:MYSQL_PWD = $testPassword

    $dir=$runtime
    function Invoke-FixtureSql($sql) { $sql | & $mysql --no-defaults --protocol=TCP --host=127.0.0.1 "--port=$Port" --user=root --batch --default-character-set=utf8mb4; if($LASTEXITCODE){throw "SQL failed"} }
    Invoke-FixtureSql 'CREATE DATABASE pdverify CHARACTER SET utf8mb4;'
    $env:SPD_DB_URL="jdbc:mysql://127.0.0.1:$Port/pdverify?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai"
    $env:SPD_DB_USERNAME='root'
    $env:SPD_DB_PASSWORD=$testPassword
    $env:SPD_JWT_SECRET=[guid]::NewGuid().ToString('N')+[guid]::NewGuid().ToString('N')
    $env:SPD_E2E_USERNAME='admin'
    $env:SPD_E2E_PASSWORD='Ab1!'+[guid]::NewGuid().ToString('N')
    $env:TEMP=$runtime
    $env:TMP=$runtime
    $java="$repo\.tools\jdk-17\bin\java.exe"
    ('-Xmx512m -cp "'+$cp.Replace('\','/')+'"')|Set-Content "$dir/java.args"
    if ($Regression) {
        Invoke-FixtureSql 'CREATE DATABASE ispd; CREATE DATABASE ispd_commitcheck; CREATE DATABASE ispd_rollbackcheck;'
        & $java "@$dir/java.args" "$PSScriptRoot/stocktaking/RegressionSeed.java" *> "$dir/regression-seed.log"
        if ($LASTEXITCODE) { throw "See $dir/regression-seed.log" }
        $env:JAVA_HOME = "$repo\.tools\jdk-17"
        $env:SPD_TEST_MYSQL_URL="jdbc:mysql://127.0.0.1:$Port/"
        $env:SPD_TEST_MYSQL_USERNAME='root'
        $env:SPD_TEST_MYSQL_PASSWORD=$testPassword
        $env:SPD_APPROVAL_MIGRATION_TEST = 'true'
        $env:SPD_COMMIT_CHECK = 'ispd_commitcheck'
        $env:SPD_ROLLBACK_SMOKE = 'ispd_rollbackcheck'
        # Preload Byte Buddy for Mockito when the Windows JVM cannot self-attach.
        $agent = $cp.Split(';') | Where-Object { $_ -match 'byte-buddy-agent-[0-9.]+\.jar$' } | Select-Object -First 1
        if (!$agent) { throw "Byte Buddy agent missing from test classpath" }
        Push-Location backend
        try {
            & .\mvnw.cmd "-Dspring.profiles.active=local" "-DargLine=-Xmx640m -javaagent:`"$agent`"" "-Dtest=CatalogFlowMigrationMysqlTest,BusinessCommitSmokeTest,BusinessRollbackSmokeTest" test *> "$dir/regression.log"
            $testExitCode = $LASTEXITCODE
            if (!$testExitCode) {
                $env:SPD_MYSQL_INTEGRATION_TESTS='true'
                try {
                    & .\mvnw.cmd "-DargLine=-Xmx640m -javaagent:`"$agent`"" "-Dtest=DeliveryMysqlAcceptanceTest#bindAndBillOnce+bindTertiaryUdi+missingSupplierRollsBackBilling+legacyBindingDeductsOnReceipt+conflictingBillingReceiptSurvivesRollback+bindingAndReturnExcludeEachOther" test *> "$dir/billing.log"
                    $testExitCode = $LASTEXITCODE
                    if (!(Select-String -Path "$dir/billing.log" -Quiet -Pattern 'Tests run: 6, Failures: 0, Errors: 0, Skipped: 0')) {
                        throw "Incomplete billing run. See $dir/billing.log"
                    }
                } finally { Remove-Item Env:SPD_MYSQL_INTEGRATION_TESTS -ErrorAction SilentlyContinue }
            }
        } finally { Pop-Location }
        Select-String -Path "$dir/regression.log" -Pattern 'MIGRATION VERIFIED|SMOKE_OK|Tests run:|BUILD (SUCCESS|FAILURE)' | ForEach-Object { $_.Line }
        if ($testExitCode -or !(Select-String -Path "$dir/regression.log" -Quiet -Pattern 'Tests run: 5, Failures: 0, Errors: 0, Skipped: 0')) {
            throw "Incomplete regression run. See $dir/regression.log"
        }
        return
    }
    & $java "@$dir/java.args" "$PSScriptRoot/stocktaking/Seed.java" "$Port" *> "$dir/scanseed.log"
    if($LASTEXITCODE){Get-Content "$dir/scanseed.log" -Tail 8;throw 'seed failed'}
    $app=Start-Process $java -ArgumentList "@$dir/java.args","com.hospital.spd.SpdApplication","--spring.flyway.target=latest","--server.port=11818","--server.address=127.0.0.1" -WindowStyle Hidden -PassThru -RedirectStandardOutput "$dir/scanapp.log" -RedirectStandardError "$dir/scanerr.log"
    try {
        foreach($i in 1..90){
            if($app.HasExited){throw 'app exited'}
            try {Invoke-RestMethod http://127.0.0.1:11818/api/health -TimeoutSec 2 | Out-Null;break}catch{Start-Sleep 1}
        }
        if($i -eq 90){throw 'timeout'}
        Invoke-FixtureSql 'use pdverify;select version,success from flyway_schema_history order by installed_rank desc limit 5;select count(*) from warehouse;select count(*) from product;select count(*) from inventory_balance;'
        & "$PSScriptRoot/stocktaking/exercise.ps1"
        if ($BusinessUI) {
            npm run test:smoke:business-ui -- --config scripts/stocktaking/playwright.config.ts --reporter=list --workers=1 --global-timeout=360000 --output "$runtime/smoke" *> "$runtime/smoke.log"
            $smokeExit=$LASTEXITCODE
            Get-Content "$runtime/smoke.log" -Tail 12
            if ($smokeExit) { throw "Business smoke failed" }
        }
        $testExitCode=0
    }finally{if(!$app.HasExited){$app.Kill();$app.WaitForExit()}}
} finally {
    if ($null -ne $server) {
        $owned = @(Get-CimInstance Win32_Process -Filter "Name='mysqld.exe'" | Where-Object {
            ($_.ProcessId -eq $server.Id -or $_.ParentProcessId -eq $server.Id) -and
            $_.ExecutablePath -eq $mysqld -and $_.CommandLine -and $_.CommandLine.Contains($data)
        })
        if ($owned.Count -gt 0 -and $actual -and [IO.Path]::GetFullPath($actual).TrimEnd('\') -eq $data) {
            & $mysqladmin --no-defaults --protocol=TCP --host=127.0.0.1 "--port=$Port" --user=root shutdown 2>$null
        }
        foreach ($process in $owned) {
            $running = Get-Process -Id $process.ProcessId -ErrorAction SilentlyContinue
            if ($running -and -not $running.WaitForExit(10000)) { $running.Kill() }
        }
        $server.WaitForExit(10000) | Out-Null
    }
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    Remove-Item Env:SPD_TEST_MYSQL_PASSWORD -ErrorAction SilentlyContinue
    Get-CimInstance Win32_Process -Filter "Name='mysqld.exe'" | Select-Object ProcessId,CreationDate,CommandLine
    if ([System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $Port){throw "port occupied"}
}
exit $testExitCode
