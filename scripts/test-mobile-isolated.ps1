param([int]$Port = 13316, [switch]$Quota, [switch]$DeliveryUI, [switch]$BusinessUI,
      [switch]$ReceivingApproval)
$ErrorActionPreference = 'Stop'
if ($Port -eq 3306 -or $Port -lt 1 -or $Port -gt 65535) { throw 'Choose a valid non-development port.' }
if ($ReceivingApproval -and ($Port -lt 10000 -or $Quota -or $DeliveryUI -or $BusinessUI)) {
    throw 'Receiving approval requires a dedicated five-digit test port and no other suite switches.'
}
$repo = Split-Path -Parent $PSScriptRoot
$mysqlBase = 'C:\Program Files\MySQL\MySQL Server 8.4'
$mysqld = Join-Path $mysqlBase 'bin\mysqld.exe'
$mysql = Join-Path $mysqlBase 'bin\mysql.exe'
$mysqladmin = Join-Path $mysqlBase 'bin\mysqladmin.exe'
$runtime = Join-Path $repo ('output\mobile-mysql-' + [guid]::NewGuid().ToString('N'))
$data = Join-Path $runtime 'data'
New-Item -ItemType Directory -Path $data -Force | Out-Null
$testPassword = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$server = $null
$actual = $null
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
    $env:SPD_MYSQL_INTEGRATION_TESTS = 'true'
    $env:SPD_TEST_MYSQL_URL = "jdbc:mysql://127.0.0.1:$Port/"
    $env:SPD_TEST_MYSQL_USERNAME = 'root'
    $env:SPD_TEST_MYSQL_PASSWORD = $testPassword
    $tests = 'MobileMysqlAcceptanceTest'
    if ($ReceivingApproval) {
        $env:SPD_RECEIVING_ISOLATED_TESTS = 'true'
        $env:SPD_TEST_MYSQL_DATADIR = $data
        $tests = 'ReceivingApprovalMysqlAcceptanceTest'
    }
    if ($Quota) {
        if ($BusinessUI) { $env:SPD_QUOTA_UI_TESTS = 'true' }
        if ($DeliveryUI) { $env:SPD_DELIVERY_UI_TESTS = 'true' }
        $env:SPD_PRICING_MYSQL_TESTS = 'true'
        $tests += ',QuotaPackagePricingMysqlTest,DeliveryMysqlAcceptanceTest'
    }
    $env:SPD_JWT_SECRET = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
    Push-Location (Join-Path $repo 'backend')
    try {
        # Windows PowerShell treats native stderr warnings as errors under Stop.
        $ErrorActionPreference = 'Continue'
        & .\mvnw.cmd "-Dtest=$tests" test *> (Join-Path $runtime 'acceptance.log')
        $testExitCode = $LASTEXITCODE
    } finally { $ErrorActionPreference = 'Stop'; Pop-Location }
    Get-Content (Join-Path $runtime 'acceptance.log') -Tail 26
    Write-Host "Acceptance log: $runtime\acceptance.log"
} finally {
    if ($null -ne $server) {
        $owned = @(Get-CimInstance Win32_Process -Filter "Name='mysqld.exe'" | Where-Object {
            ($_.ProcessId -eq $server.Id -or $_.ParentProcessId -eq $server.Id) -and
            $_.ExecutablePath -eq $mysqld -and $_.CommandLine -and $_.CommandLine.Contains($data)
        })
        if ($owned.Count -gt 0 -and $actual -and [IO.Path]::GetFullPath($actual).TrimEnd('\') -eq $data) {
            try {
                & $mysqladmin --no-defaults --protocol=TCP --host=127.0.0.1 "--port=$Port" --user=root shutdown 2>$null
            } catch { Write-Warning 'Graceful shutdown failed; checking owned processes.' }
        }
        foreach ($process in $owned) {
            $running = Get-Process -Id $process.ProcessId -ErrorAction SilentlyContinue
            if ($running -and -not $running.WaitForExit(10000)) {
                $current = Get-CimInstance Win32_Process -Filter "ProcessId=$($process.ProcessId)"
                if ($current -and $current.CreationDate -eq $process.CreationDate -and
                    $current.ExecutablePath -eq $mysqld -and $current.CommandLine.Contains($data)) {
                    $running.Kill()
                    $null = $running.WaitForExit(10000)
                }
            }
        }
        $remaining = Get-CimInstance Win32_Process -Filter "Name='mysqld.exe'" |
            Where-Object { $_.ExecutablePath -eq $mysqld -and $_.CommandLine -and $_.CommandLine.Contains($data) }
        if ($remaining -or [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $Port) {
            throw "Temporary MySQL cleanup incomplete. Check $data and port $Port."
        }
    }
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    Remove-Item Env:SPD_TEST_MYSQL_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:SPD_RECEIVING_ISOLATED_TESTS, Env:SPD_TEST_MYSQL_DATADIR -ErrorAction SilentlyContinue
}
exit $testExitCode
