<#
.SYNOPSIS
    Stop the LocalMind local MySQL instance (default port 3307).
.DESCRIPTION
    Tries mysqladmin shutdown first; falls back to killing the process listening on the port.
    Never touches an existing MySQL on 3306.
#>
[CmdletBinding()]
param(
    [string]$MysqlBase = 'C:\Program Files\MySQL\MySQL Server 8.0',
    [int]$MysqlPort = 3307
)

$ErrorActionPreference = 'Continue'
$mysqladmin = Join-Path $MysqlBase 'bin\mysqladmin.exe'

function Test-Port([int]$Port) {
    try {
        $client = New-Object System.Net.Sockets.TcpClient
        $async = $client.BeginConnect('127.0.0.1', $Port, $null, $null)
        if ($async.AsyncWaitHandle.WaitOne(300)) {
            $client.EndConnect($async)
            $client.Close()
            return $true
        }
        $client.Close()
    } catch { }
    return $false
}

if (-not (Test-Port $MysqlPort)) {
    Write-Host "Port $MysqlPort is not listening; nothing to stop"
    exit 0
}

if (Test-Path $mysqladmin) {
    & $mysqladmin --host=127.0.0.1 --port=$MysqlPort --user=root --protocol=TCP shutdown 2>&1 | Out-Null
    Start-Sleep -Seconds 2
}

if (Test-Port $MysqlPort) {
    $conn = Get-NetTCPConnection -LocalPort $MysqlPort -State Listen -ErrorAction SilentlyContinue
    if ($conn) {
        Stop-Process -Id $conn.OwningProcess -Force -ErrorAction SilentlyContinue
        Write-Host "Force-stopped PID $($conn.OwningProcess) on port $MysqlPort"
    }
} else {
    Write-Host "MySQL stopped (port $MysqlPort)"
}
