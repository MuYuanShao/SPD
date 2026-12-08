$ErrorActionPreference = 'Stop'
$common = Join-Path $PSScriptRoot '../deploy/windows-offline/installer/common.ps1'
. ([scriptblock]::Create((Get-Content $common -Raw -Encoding UTF8)))
$root = 'C:\Program Files\HospitalSPD'
$started = Get-Date
$java = [pscustomobject]@{ ProcessId=201; ParentProcessId=200; CreationDate=$started
    ExecutablePath="$root\runtime\jdk-17\bin\java.exe"; CommandLine="`"$root\runtime\jdk-17\bin\java.exe`" -Xrs -jar `"$root\app\app.jar`"" }
$wrapper = [pscustomobject]@{ ExecutablePath="$root\service\HospitalSPD.exe"; CreationDate=$started.AddSeconds(-1) }
function Get-SpdListenerIds { 201 }
function Get-CimInstance($ClassName,$Filter) {
    if ($ClassName -eq 'Win32_Service') { return [pscustomobject]@{State='Running';ProcessId=200} }
    if ($Filter -eq 'ProcessId=201') { return $java }
    if ($Filter -eq 'ProcessId=200') { return $wrapper }
}
if (-not (Test-SpdManagedListener 1818 $root)) { throw 'Expected managed Java listener' }
$java.ParentProcessId = 99
if (Test-SpdManagedListener 1818 $root) { throw 'Orphan accepted as healthy' }
$java.ParentProcessId = 200
$java.CommandLine = 'java -Xrs -jar "C:\ERP\app.jar"'
if (Test-SpdJavaIdentity $java $root) { throw 'Different JAR matched SPD' }

# Exercise the exact encoded action generated for Task Scheduler in an isolated runspace.
function Get-Service { [pscustomobject]@{DisplayName='fixture'} }
function Register-ScheduledTask($TaskName,$Xml,[switch]$Force) { $script:definition = [xml]$Xml }
$register = (Get-Command Register-SpdFailureAlert).ScriptBlock.ToString()
$register = $register.Replace("if (-not [Diagnostics.EventLog]::SourceExists(`$source))", 'if ($false)')
. ([scriptblock]::Create($register))
$action = [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String(($definition.Task.Actions.Exec.Arguments -split ' ')[-1]))
foreach ($count in 2,3) {
    $ps = [PowerShell]::Create()
    try {
        $null = $ps.AddScript(@"
function Get-Service { [pscustomobject]@{DisplayName='fixture'} }
function Get-WinEvent { foreach (`$n in 1..$count) { [pscustomobject]@{Properties=@([pscustomobject]@{Value='fixture'})} } }
function Write-EventLog { 'alarm' }
"@)
        $null = $ps.Invoke()
        $ps.Commands.Clear()
        $result = @($ps.AddScript($action).Invoke())
        if ($ps.HadErrors -or ($result -contains 'alarm') -ne ($count -ge 3)) { throw "Threshold failed for $count events" }
    } finally { $ps.Dispose() }
}
'PASS: managed listener, orphan/foreign rejection and 2/3 event threshold'
