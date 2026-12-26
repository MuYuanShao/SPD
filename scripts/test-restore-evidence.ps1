param(
    [Parameter(Mandatory)][string]$RehearsalBackup,
    [Parameter(Mandatory)][string]$CloneDirectory,
    [Parameter(Mandatory)][string]$PreChangeBackup
)
# 只读隔离演练。身份由测试数据模拟，不产生生产授权。
$ErrorActionPreference = 'Stop'
function Test-RestoreEvidence([long]$Applicant,[long]$Reviewer,[string]$Before) {
    if ($Applicant -le 0 -or $Reviewer -le 0 -or $Applicant -eq $Reviewer) { throw '需独立授权' }
    if (!(Test-Path -LiteralPath (Join-Path $Before 'ispd.sql') -PathType Leaf)) { throw '缺少恢复前备份' }
    & "$PSScriptRoot/check-v182-restore-evidence.ps1" -RehearsalBackup $RehearsalBackup -CloneDirectory $CloneDirectory -PreChangeBackup $Before -Version 200
}
function Assert-RestoreBlocked([scriptblock]$Action,[string]$Expected) {
    try { & $Action } catch {
        if ($_.Exception.Message -ne $Expected) { throw }
        Write-Output "已拒绝 $Expected"
        return
    }
    throw "未阻止 $Expected"
}
Assert-RestoreBlocked { Test-RestoreEvidence 1 1 $PreChangeBackup } '需独立授权'
Assert-RestoreBlocked { Test-RestoreEvidence 1 2 (Join-Path $CloneDirectory 'missing-backup') } '缺少恢复前备份'
Test-RestoreEvidence 1 2 $PreChangeBackup
