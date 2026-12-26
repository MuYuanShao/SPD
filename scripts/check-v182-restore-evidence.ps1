param(
    [Parameter(Mandatory)][string]$RehearsalBackup,
    [Parameter(Mandatory)][string]$CloneDirectory,
    [Parameter(Mandatory)][string]$PreChangeBackup,
    [ValidateSet("182","200")][string]$Version="182"
)
# Offline evidence only. This script never connects to a database or authorizes a restore.
$ErrorActionPreference = 'Stop'
function Get-VerifiedDump([string]$Directory) {
    $file = Get-Item -LiteralPath (Join-Path $Directory 'ispd.sql')
    $expected = (Get-Content -LiteralPath (Join-Path $Directory 'sha256.txt') -Raw).Trim()
    if (!$file.Length -or (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ne $expected) {
        throw '备份为空或校验值不符'
    }
    return $file
}
$tables = if ($Version -eq "200") { 196 } else { 179 }
$source = Get-VerifiedDump $RehearsalBackup
$before = Get-VerifiedDump $PreChangeBackup
$copy = Get-Item -LiteralPath (Join-Path $CloneDirectory 'restore.sql')
$log = Get-Item -LiteralPath (Join-Path $CloneDirectory 'clone.log')
if ($before.FullName -eq $source.FullName -or $source.LastWriteTimeUtc -gt $copy.LastWriteTimeUtc -or
    $copy.LastWriteTimeUtc -gt $log.LastWriteTimeUtc -or $log.LastWriteTimeUtc -gt $before.LastWriteTimeUtc) {
    throw '未找到演练完成后的独立变更前备份'
}
$sql = [IO.File]::ReadAllText($source.FullName) -replace '(/\*!\d+ )DEFINER=`[^`]+`@`[^`]+`','$1DEFINER=CURRENT_USER'
if (![string]::Equals($sql,[IO.File]::ReadAllText($copy.FullName),[StringComparison]::Ordinal)) {
    throw '演练输入与备份不一致'
}
if ((Get-Item -LiteralPath (Join-Path $CloneDirectory 'restore.err')).Length -or
    (Get-Content -LiteralPath $log.FullName -Tail 1) -notmatch "^Validated $Version $tables [0-9./]+$") {
    throw "恢复有错误输出或未找到 V$Version 演练校验结果"
}
Write-Output "V$Version 演练输入、校验记录和两份备份一致性检查通过。独立授权未核验，不能据此执行生产恢复。"
