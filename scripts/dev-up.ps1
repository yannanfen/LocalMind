<#
.SYNOPSIS
    Start LocalMind local dependencies on Windows (no Docker).
.DESCRIPTION
    Currently MySQL on port 3307:
      - reuses the local MySQL 8.0 binaries (default C:\Program Files\MySQL\MySQL Server 8.0);
      - does NOT download anything, register a service, or touch an existing 3306 instance;
      - data dir: <repo>\.devstack\mysql\data;
      - first run: --initialize-insecure, then create database/user; reruns are idempotent.
    Usage:
      powershell -NoProfile -ExecutionPolicy Bypass -File scripts\dev-up.ps1
      powershell -NoProfile -ExecutionPolicy Bypass -File scripts\dev-up.ps1 -MysqlPort 3307
#>
[CmdletBinding()]
param(
    [string]$MysqlBase = 'C:\Program Files\MySQL\MySQL Server 8.0',
    [int]$MysqlPort = 3307,
    [string]$DbName = 'localmind',
    [string]$DbUser = 'localmind',
    [string]$DbPassword = 'localmind'
)

$ErrorActionPreference = 'Continue'
$repo = Split-Path -Parent $PSScriptRoot
$root = Join-Path $repo '.devstack'
$data = Join-Path $root 'mysql\data'
$logs = Join-Path $root 'logs'
$logFile = Join-Path $logs 'mysql.err'

$mysqld = Join-Path $MysqlBase 'bin\mysqld.exe'
$mysql = Join-Path $MysqlBase 'bin\mysql.exe'
if (-not (Test-Path $mysqld)) {
    throw "mysqld not found: $mysqld. Pass -MysqlBase <dir> with your MySQL 8.0 install."
}

New-Item -ItemType Directory -Force -Path $data, $logs | Out-Null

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

function Wait-Port([int]$Port, [int]$TimeoutSec = 90) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        if (Test-Port $Port) { return $true }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

if (Test-Port $MysqlPort) {
    Write-Host "[skip] MySQL already listening on $MysqlPort"
} else {
    if (-not (Test-Path (Join-Path $data 'mysql'))) {
        Write-Host "[init] initializing data dir $data"
        & $mysqld --no-defaults '--initialize-insecure' "--basedir=$MysqlBase" "--datadir=$data" '--console' 2>&1 | Out-Null
        if (-not (Test-Path (Join-Path $data 'mysql'))) {
            throw "MySQL init failed; make sure $data is empty or deletable"
        }
    }

    Write-Host "[run ] starting MySQL on $MysqlPort (log: $logFile)"
    $arguments = @(
        '--no-defaults',
        "--basedir=`"$MysqlBase`"",
        "--datadir=`"$data`"",
        "--port=$MysqlPort",
        '--bind-address=127.0.0.1',
        '--mysqlx=OFF',
        "--log-error=`"$logFile`"",
        "--pid-file=`"$(Join-Path $logs 'mysql.pid')`""
    )
    Start-Process -FilePath $mysqld -ArgumentList $arguments -WindowStyle Hidden | Out-Null
    if (-not (Wait-Port $MysqlPort)) {
        Get-Content $logFile -Tail 20 -ErrorAction SilentlyContinue
        throw "MySQL did not start on port $MysqlPort"
    }
}

# Idempotent database/user setup (root has empty password on this fresh instance).
$sql = @'
CREATE DATABASE IF NOT EXISTS __DB__ DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS '__USER__'@'%' IDENTIFIED BY '__PWD__';
GRANT ALL PRIVILEGES ON __DB__.* TO '__USER__'@'%';
FLUSH PRIVILEGES;
'@
$sql = $sql.Replace('__DB__', $DbName).Replace('__USER__', $DbUser).Replace('__PWD__', $DbPassword)
$sql | & $mysql --host=127.0.0.1 --port=$MysqlPort --user=root --protocol=TCP 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "Failed to create database/user (root may already have a password); create them manually."
}

$env:MYSQL_PWD = $DbPassword
& $mysql --host=127.0.0.1 --port=$MysqlPort --user=$DbUser --protocol=TCP -e "SELECT COUNT(*) AS tables_now FROM information_schema.tables WHERE table_schema='$DbName' AND table_name IN ('user','merchant','shop','product');"
Remove-Item Env:\MYSQL_PWD -ErrorAction SilentlyContinue

Write-Host ""
Write-Host "MySQL ready: 127.0.0.1:$MysqlPort db=$DbName user=$DbUser"
Write-Host "Run app: `$env:MYSQL_PORT='$MysqlPort'; java -jar localmind-bootstrap/target/localmind-bootstrap-0.1.0-SNAPSHOT.jar"
