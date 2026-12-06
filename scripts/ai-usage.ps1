<#
.SYNOPSIS
    Read-only AI token usage report for LocalMind v1.2.

.DESCRIPTION
    Queries the ai_usage table through mysql.exe and prints:
      * total tokens recorded so far
      * tokens recorded today
      * top N models grouped by model name

    The script issues SELECT statements only and never writes to the
    database. It is compatible with Windows PowerShell 5.1.

.PARAMETER Top
    Number of models to list (1-1000). Default: 10.

.PARAMETER MySqlPath
    Full path to mysql.exe.

.PARAMETER Server
    MySQL host. Default: 127.0.0.1.

.PARAMETER Port
    MySQL port. Default: 3307.

.PARAMETER User
    MySQL user. Default: localmind.

.PARAMETER Database
    MySQL database. Default: localmind.

.PARAMETER Password
    MySQL password. Default: localmind. Passed through MYSQL_PWD so it does
    not appear on the mysql.exe command line.

.EXAMPLE
    .\ai-usage.ps1

.EXAMPLE
    .\ai-usage.ps1 -Top 5
#>
[CmdletBinding()]
param(
    [ValidateRange(1, 1000)]
    [int]$Top = 10,

    [string]$MySqlPath = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe',

    [string]$Server = '127.0.0.1',

    [int]$Port = 3307,

    [string]$User = 'localmind',

    [string]$Database = 'localmind',

    [string]$Password = 'localmind'
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $MySqlPath -PathType Leaf)) {
    Write-Error "mysql.exe not found: $MySqlPath"
    exit 1
}

$connectionArgs = @(
    "--host=$Server",
    "--port=$Port",
    "--user=$User",
    "--database=$Database",
    '--default-character-set=utf8mb4',
    '--connect-timeout=5',
    '--batch',
    '--raw',
    '--skip-column-names'
)

function Invoke-LocalMindQuery {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Sql
    )

    $arguments = $connectionArgs + @("--execute=$Sql")
    $output = & $MySqlPath @arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "mysql.exe failed with exit code $LASTEXITCODE : $output"
    }
    return @($output)
}

function Format-TokenCount {
    param([Parameter(Mandatory = $true)][string]$Raw)

    $value = 0L
    if ([long]::TryParse($Raw.Trim(), [ref]$value)) {
        return ('{0:N0}' -f $value)
    }
    return $Raw
}

$previousPassword = $env:MYSQL_PWD
$env:MYSQL_PWD = $Password

try {
    $totalRaw = @(Invoke-LocalMindQuery -Sql 'SELECT COALESCE(SUM(total_tokens), 0) FROM ai_usage;')
    $todayRaw = @(Invoke-LocalMindQuery -Sql 'SELECT COALESCE(SUM(total_tokens), 0) FROM ai_usage WHERE created_at >= CURDATE();')
    $modelSql = "SELECT model, COALESCE(SUM(total_tokens), 0) AS tokens, COUNT(*) AS calls FROM ai_usage GROUP BY model ORDER BY tokens DESC LIMIT $Top;"
    $modelRows = @(Invoke-LocalMindQuery -Sql $modelSql)

    $totalText = if ($totalRaw.Count -gt 0) { $totalRaw[0] } else { '0' }
    $todayText = if ($todayRaw.Count -gt 0) { $todayRaw[0] } else { '0' }

    Write-Host 'LocalMind AI usage (read-only)'
    Write-Host ("Database : {0}@{1}:{2}" -f $Database, $Server, $Port)
    Write-Host ''
    Write-Host ("Total tokens : {0}" -f (Format-TokenCount -Raw $totalText))
    Write-Host ("Today tokens : {0}" -f (Format-TokenCount -Raw $todayText))
    Write-Host ''
    Write-Host ("Top {0} models by tokens:" -f $Top)
    Write-Host ("{0,-32} {1,14} {2,10}" -f 'MODEL', 'TOKENS', 'CALLS')

    if ($modelRows.Count -eq 0) {
        Write-Host '(no usage rows)'
    }
    else {
        foreach ($row in $modelRows) {
            if ([string]::IsNullOrWhiteSpace($row)) {
                continue
            }
            $columns = $row -split "`t"
            if ($columns.Count -lt 3) {
                continue
            }
            $model = $columns[0].Trim()
            if ([string]::IsNullOrEmpty($model)) {
                $model = '(unknown)'
            }
            $tokens = Format-TokenCount -Raw $columns[1]
            $calls = $columns[2].Trim()
            Write-Host ("{0,-32} {1,14} {2,10}" -f $model, $tokens, $calls)
        }
    }
}
finally {
    if ($null -eq $previousPassword) {
        Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    }
    else {
        $env:MYSQL_PWD = $previousPassword
    }
}
