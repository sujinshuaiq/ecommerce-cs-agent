#requires -Version 7.0
param([guid]$TicketId, [string]$Reply)
$ErrorActionPreference = 'Stop'
$desk = Join-Path (Split-Path -Parent $PSScriptRoot) 'target/desk'
if (!$TicketId) {
    if (!(Test-Path -LiteralPath $desk)) { Write-Host '暂无工单'; return }
    foreach ($file in Get-ChildItem -LiteralPath $desk -File -Filter '*.txt') {
        $id = $file.BaseName
        if ($id -notmatch '^[a-f0-9-]{36}$' -or $file.LinkType) { continue }
        if (!(Test-Path -LiteralPath (Join-Path $desk "$id.reply"))) {
            Write-Host "[$id]"
            Get-Content -LiteralPath $file.FullName -Encoding UTF8
        }
    }
    return
}
if (!(Test-Path -LiteralPath (Join-Path $desk "$TicketId.txt") -PathType Leaf)) { throw '未找到工单' }
if (!$Reply) { $Reply = Read-Host '输入给买家的回复，勿填写密钥、地址或联系方式' }
if ([string]::IsNullOrWhiteSpace($Reply) -or $Reply.Length -gt 2000) { throw '请输入 1–2000 字的回复' }
$target = Join-Path $desk "$TicketId.reply"
$temp = Join-Path $desk "$([guid]::NewGuid()).tmp"
try {
    [IO.File]::WriteAllText($temp, $Reply)
    [IO.File]::Move($temp, $target, $false)
    Write-Host '回复已登记'
} finally {
    if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp }
}
