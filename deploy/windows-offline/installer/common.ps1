Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$script:SpdServiceName = 'HospitalSPD'
$script:SpdRegistryPath = 'HKLM:\SOFTWARE\HospitalSPD'

function Test-SpdAdministrator {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Assert-SpdAdministrator {
    if (-not (Test-SpdAdministrator)) {
        throw '该操作需要管理员权限，请右键选择“以管理员身份运行”。'
    }
}

function Get-SpdInstallation {
    if (-not (Test-Path -LiteralPath $script:SpdRegistryPath)) {
        throw '未找到 HospitalSPD 安装信息，请先运行 安装SPD.bat。'
    }
    return Get-ItemProperty -LiteralPath $script:SpdRegistryPath
}

function ConvertTo-SpdPropertyValue([string]$Value) {
    if ($null -eq $Value) { return '' }
    return $Value.Replace('\', '\\').Replace("`r", '').Replace("`n", '\n')
}

function ConvertTo-SpdXmlValue([string]$Value) {
    return [Security.SecurityElement]::Escape($Value)
}

function New-SpdJwtSecret {
    $bytes = New-Object byte[] 64
    $generator = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $generator.GetBytes($bytes) } finally { $generator.Dispose() }
    return [Convert]::ToBase64String($bytes)
}

function Get-SpdExistingJwtSecret([string]$PropertiesPath) {
    if (-not (Test-Path -LiteralPath $PropertiesPath)) { return $null }
    $line = Get-Content -LiteralPath $PropertiesPath -Encoding UTF8 |
        Where-Object { $_ -match '^spd\.jwt\.secret=' } |
        Select-Object -First 1
    if ($null -eq $line) { return $null }
    $value = $line.Substring($line.IndexOf('=') + 1).Trim()
    try {
        $bytes = [Convert]::FromBase64String($value)
        if ($bytes.Length -ge 64) { return $value }
    } catch { }
    return $null
}

function Protect-SpdDataDirectory([string]$DataDir) {
    Assert-SpdAdministrator
    & icacls.exe $DataDir /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' '*S-1-5-19:(OI)(CI)M' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '无法设置 SPD 数据目录访问权限。' }
}

function Invoke-SpdDatabaseCommand {
    param(
        [Parameter(Mandatory)][string]$JavaExe,
        [Parameter(Mandatory)][string]$JarPath,
        [Parameter(Mandatory)][ValidateSet('validate', 'migrate', 'legacy-repair', 'bootstrap-admin')][string]$Command,
        [Parameter(Mandatory)][hashtable]$Environment
    )
    $startInfo = [Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $JavaExe
    $startInfo.Arguments = '-jar "' + $JarPath + '" --spd.command=' + $Command
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    foreach ($entry in $Environment.GetEnumerator()) {
        $startInfo.EnvironmentVariables[$entry.Key] = [string]$entry.Value
    }
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    if (-not $process.Start()) { throw '无法启动数据库迁移进程。' }
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    $exitCode = $process.ExitCode
    $process.Dispose()
    $combined = (($stdout, $stderr) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }) -join [Environment]::NewLine
    foreach ($secretName in @('SPD_FLYWAY_PASSWORD', 'SPD_DB_PASSWORD', 'SPD_JWT_SECRET', 'SPD_INITIAL_ADMIN_PASSWORD')) {
        if ($Environment.ContainsKey($secretName) -and -not [string]::IsNullOrEmpty($Environment[$secretName])) {
            $combined = $combined.Replace([string]$Environment[$secretName], '<redacted>')
        }
    }
    return [pscustomobject]@{ ExitCode = $exitCode; Output = $combined.Trim() }
}

function Assert-SpdVendorArtifact([string]$BundleRoot, [string]$RelativePath) {
    $manifest = Get-Content -LiteralPath (Join-Path $BundleRoot 'installer/vendor.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $entries = @($manifest | Where-Object { $_.path -ceq $RelativePath })
    if ($entries.Count -ne 1 -or $entries[0].sha256 -notmatch '^[a-fA-F0-9]{64}$') { throw '第三方组件清单无效。' }
    $root = [IO.Path]::GetFullPath($BundleRoot).TrimEnd('\') + '\'
    $path = [IO.Path]::GetFullPath((Join-Path $root $RelativePath))
    if (-not $path.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) { throw '第三方组件路径越界。' }
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "第三方组件缺失：$RelativePath" }
    $stream = [IO.File]::OpenRead($path)
    $algorithm = [Security.Cryptography.SHA256]::Create()
    try { $actual = ([BitConverter]::ToString($algorithm.ComputeHash($stream))).Replace('-', '') }
    finally { $algorithm.Dispose(); $stream.Dispose() }
    if ($actual -ine $entries[0].sha256) {
        throw "第三方组件缺失或 SHA-256 不匹配：$RelativePath"
    }
}

function Assert-SpdInstallSource([string]$BundleRoot, [string]$InstallDir) {
    $source = [IO.Path]::GetFullPath($BundleRoot).TrimEnd('\', '/') + '\'
    $target = [IO.Path]::GetFullPath($InstallDir).TrimEnd('\', '/') + '\'
    if ($source.StartsWith($target, [StringComparison]::OrdinalIgnoreCase) -or
            $target.StartsWith($source, [StringComparison]::OrdinalIgnoreCase)) {
        throw '离线包目录与安装目录不能相同或互相包含。请从新解压的完整离线包运行安装或升级。'
    }
    foreach ($relative in @('app/app.jar', 'app/web/index.html', 'runtime/jdk-17/bin/java.exe',
            'service/HospitalSPD.exe', 'service/HospitalSPD.xml', 'installer/common.ps1',
            'installer/install.ps1', 'installer/mysql.ps1', 'licenses/WinSW-LICENSE.txt', 'VERSION.txt')) {
        if (-not (Test-Path -LiteralPath (Join-Path $BundleRoot $relative) -PathType Leaf)) {
            throw "离线包不完整，已中止安装：$relative"
        }
    }
}

function Get-SpdListenerIds([int]$Port) {
    Get-NetTCPConnection -State Listen -ErrorAction Stop | Where-Object LocalPort -eq $Port |
        Select-Object -ExpandProperty OwningProcess -Unique
}

function Test-SpdJavaIdentity($ProcessInfo, [string]$InstallDir) {
    if (-not $ProcessInfo) { return $false }
    $java = Join-Path $InstallDir 'runtime\jdk-17\bin\java.exe'
    $jar = Join-Path $InstallDir 'app\app.jar'
    $command = '^\s*(?:"[^"]+"|\S+)\s+-Xrs\s+-jar\s+"' + [regex]::Escape($jar) + '"\s*$'
    return $ProcessInfo.ExecutablePath -ieq $java -and $ProcessInfo.CommandLine -match $command
}

function Test-SpdManagedListener([int]$Port, [string]$InstallDir) {
    $owners = @(Get-SpdListenerIds $Port)
    if ($owners.Count -ne 1) { return $false }
    $service = Get-CimInstance Win32_Service -Filter "Name='HospitalSPD'"
    if (-not $service -or $service.State -ne 'Running') { return $false }
    $listener = Get-CimInstance Win32_Process -Filter "ProcessId=$($owners[0])"
    if (-not (Test-SpdJavaIdentity $listener $InstallDir) -or $listener.ParentProcessId -ne $service.ProcessId) { return $false }
    $wrapper = Get-CimInstance Win32_Process -Filter "ProcessId=$($service.ProcessId)"
    return $wrapper -and $wrapper.ExecutablePath -ieq (Join-Path $InstallDir 'service\HospitalSPD.exe') -and
        $wrapper.CreationDate -le $listener.CreationDate
}

function Assert-SpdPortReleased([int]$Port, [string]$InstallDir, [switch]$CleanOrphan) {
    $deadline = (Get-Date).AddSeconds(10)
    do {
        $owners = @(Get-SpdListenerIds $Port)
        if (-not $owners.Count) { return }
        Start-Sleep -Milliseconds 400
    } while ((Get-Date) -lt $deadline)
    $occupied = "端口 $Port 仍被 PID $($owners -join ',') 占用，已中止操作。"
    if (-not $CleanOrphan -or $owners.Count -ne 1) { throw $occupied }
    $service = Get-CimInstance Win32_Service -Filter "Name='HospitalSPD'"
    $wrapper = Join-Path $InstallDir 'service\HospitalSPD.exe'
    if (-not $service -or $service.State -ne 'Stopped' -or $service.PathName.Trim('"') -ine $wrapper) { throw $occupied }
    # Pin the Windows process handle before verifying its identity to prevent PID reuse.
    $process = Get-Process -Id $owners[0] -ErrorAction Stop
    try {
        $null = $process.Handle
        $info = Get-CimInstance Win32_Process -Filter "ProcessId=$($process.Id)"
        if (-not (Test-SpdJavaIdentity $info $InstallDir)) { throw $occupied }
        $parent = Get-CimInstance Win32_Process -Filter "ProcessId=$($info.ParentProcessId)"
        if ($parent -and $parent.CreationDate -le $info.CreationDate) { throw $occupied }
        if ((Get-Service HospitalSPD).Status -ne 'Stopped' -or $process.HasExited) { throw $occupied }
        Write-Warning "清理本安装遗留的孤立 Java 进程 PID $($process.Id)，端口 $Port。"
        $process.Kill()
        if (-not $process.WaitForExit(10000)) { throw $occupied }
    } finally { $process.Dispose() }
    if (@(Get-SpdListenerIds $Port).Count) { throw $occupied }
}

function Register-SpdFailureAlert {
    $source = 'HospitalSPD-Recovery'
    if (-not [Diagnostics.EventLog]::SourceExists($source)) { New-EventLog -LogName Application -Source $source }
    $display = (Get-Service HospitalSPD).DisplayName
    $selector = "*[System[Provider[@Name='Service Control Manager'] and (EventID=7031 or EventID=7034)] and EventData[Data[@Name='param1']='$display']]"
    $query = "<QueryList><Query Id='0' Path='System'><Select Path='System'>$selector</Select></Query></QueryList>"
    $command = {
        $ErrorActionPreference = 'Stop'
        $name = (Get-Service HospitalSPD).DisplayName
        try {
            $events = @(Get-WinEvent -FilterHashtable @{LogName='System'; ProviderName='Service Control Manager';
                Id=7031,7034; StartTime=(Get-Date).AddMinutes(-5)} | Where-Object { $_.Properties[0].Value -eq $name })
        } catch {
            if ($_.FullyQualifiedErrorId -like 'NoMatchingEventsFound*') { exit 0 }
            throw
        }
        if ($events.Count -ge 3) {
            Write-EventLog -LogName Application -Source HospitalSPD-Recovery -EventId 9301 -EntryType Error -Message (
                "HospitalSPD terminated {0} times in five minutes. Inspect the service port owner and WinSW logs before restarting." -f $events.Count)
        }
        exit 0
    }
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command.ToString()))
    $triggerQuery = [Security.SecurityElement]::Escape($query)
    $shell = [Security.SecurityElement]::Escape((Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'))
    $task = @"
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <Triggers><EventTrigger><Enabled>true</Enabled><Subscription>$triggerQuery</Subscription></EventTrigger></Triggers>
  <Principals><Principal id="watch"><UserId>S-1-5-18</UserId></Principal></Principals>
  <Settings><MultipleInstancesPolicy>Queue</MultipleInstancesPolicy><DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries><StopIfGoingOnBatteries>false</StopIfGoingOnBatteries><ExecutionTimeLimit>PT1M</ExecutionTimeLimit></Settings>
  <Actions Context="watch"><Exec><Command>$shell</Command><Arguments>-NoProfile -NonInteractive -EncodedCommand $encoded</Arguments></Exec></Actions>
</Task>
"@
    Register-ScheduledTask -TaskName 'HospitalSPD-FailureAlert' -Xml $task -Force | Out-Null
}

function Wait-SpdHealth([int]$Port, [int]$TimeoutSeconds = 90, [string]$InstallDir) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $url = "http://127.0.0.1:$Port/api/health"
    do {
        try {
            $response = Invoke-RestMethod -Uri $url -TimeoutSec 3
            if ($response.code -eq 0 -and $response.data.status -eq 'UP' -and
                    (-not $InstallDir -or (Test-SpdManagedListener $Port $InstallDir))) { return $true }
        } catch { }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    return $false
}

function Get-SpdLanAddresses([int]$Port) {
    return @(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notlike '127.*' -and $_.PrefixOrigin -ne 'WellKnown' } |
        ForEach-Object { "http://$($_.IPAddress):$Port/api/" } |
        Sort-Object -Unique)
}

function Invoke-SpdService([ValidateSet('install', 'uninstall', 'start', 'stop', 'restart', 'status')][string]$Action,
        [string]$InstallDir) {
    $wrapper = Join-Path $InstallDir 'service\HospitalSPD.exe'
    if (-not (Test-Path -LiteralPath $wrapper)) { throw "服务包装器不存在：$wrapper" }
    & $wrapper $Action
    if ($LASTEXITCODE -ne 0) { throw "HospitalSPD 服务操作失败：$Action" }
    if ($Action -eq 'stop') {
        (Get-Service -Name $script:SpdServiceName).WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30))
    }
}
function Get-SpdReleaseMetadata([string]$InstallDir) {
    $metadata = [ordered]@{}
    foreach ($entry in ([ordered]@{ Version='VERSION.txt'; BuildRevision='BUILD_REVISION.txt'; MigrationVersion='MIGRATION_VERSION.txt' }).GetEnumerator()) {
        $path = Join-Path $InstallDir $entry.Value
        $metadata[$entry.Key] = if (Test-Path -LiteralPath $path -PathType Leaf) { (Get-Content -LiteralPath $path -Raw).Trim() } else { 'unknown' }
    }
    return [pscustomobject]$metadata
}
