<#
.SYNOPSIS
    下载 LocalMind 便携版依赖（Redis / Kafka / Elasticsearch / IK）。
.DESCRIPTION
    全部解压到 <repo>\.devstack 下，不写注册表、不装服务、不需要管理员权限。
    MySQL 不在此下载：直接复用本机 MySQL 8.0 的二进制（见 scripts/dev-up.ps1）。
    脚本可重复执行：已下载且大小合理的文件会跳过。
.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\fetch-devstack.ps1
#>
[CmdletBinding()]
param(
    [string]$Root,
    [string]$Include = '',
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($Root)) {
    $scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
    $Root = Join-Path $scriptDir '..\.devstack'
}
Write-Host "devstack root: $Root"
$downloads = Join-Path $Root 'downloads'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null

$items = @(
    @{ Name = 'Redis-x64-5.0.14.1.zip';                 Url = 'https://ghfast.top/https://github.com/tporadowski/redis/releases/download/v5.0.14.1/Redis-x64-5.0.14.1.zip'; MinMB = 3 }
    @{ Name = 'kafka_2.13-3.8.0.tgz';                   Url = 'https://mirrors.huaweicloud.com/apache/kafka/3.8.0/kafka_2.13-3.8.0.tgz'; MinMB = 100 }
    @{ Name = 'elasticsearch-8.15.0-windows-x86_64.zip'; Url = 'https://artifacts.elastic.co/downloads/elasticsearch/elasticsearch-8.15.0-windows-x86_64.zip'; MinMB = 400 }
    @{ Name = 'elasticsearch-analysis-ik-8.15.0.zip';   Url = 'https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-8.15.0.zip'; MinMB = 4 }
)

$curl = Get-Command curl.exe -ErrorAction SilentlyContinue
if (-not $curl) { throw 'curl.exe not found (Windows 10+ ships it; check PATH)' }

foreach ($item in $items) {
    if ($Include -and ($item.Name -notmatch $Include)) { continue }
    $out = Join-Path $downloads $item.Name
    if (-not $Force -and (Test-Path $out) -and ((Get-Item $out).Length -ge ($item.MinMB * 1MB))) {
        Write-Host ('[skip] {0} ({1:N1} MB)' -f $item.Name, ((Get-Item $out).Length / 1MB))
        continue
    }
    Write-Host ('[get ] {0}' -f $item.Name)
    & $curl.Source -L --fail --ssl-no-revoke --retry 3 --retry-delay 2 --connect-timeout 20 -o $out $item.Url
    if ($LASTEXITCODE -ne 0) { throw "download failed: $($item.Name)" }
    $len = (Get-Item $out).Length
    if ($len -lt ($item.MinMB * 1MB)) { throw "download too small: $($item.Name) ($len bytes)" }
    Write-Host ('[ok  ] {0} {1:N1} MB' -f $item.Name, ($len / 1MB))
}

Write-Host ''
Get-ChildItem $downloads | Sort-Object Name |
    ForEach-Object { '{0,-45} {1,8:N1} MB' -f $_.Name, ($_.Length / 1MB) }
