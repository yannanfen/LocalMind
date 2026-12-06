<#
.SYNOPSIS
    VR-12 real SSE chat smoke test for LocalMind.

.DESCRIPTION
    Logs in with a seeded account, calls POST /api/v1/ai/chat with curl.exe -N,
    prints every SSE line, and reports first-token latency, event count and
    whether a done event arrived. Exits non-zero on failure.

    Requirements: Windows PowerShell 5.1, curl.exe (Windows 10+), and a running
    LocalMind instance. The default question is Chinese; it is built from code
    points below so this file stays pure ASCII for PowerShell 5.1.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ai-chat-smoke.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ai-chat-smoke.ps1 `
        -BaseUrl http://127.0.0.1:18080 -Question "What is the refund policy"
#>
[CmdletBinding()]
param(
    [string]$BaseUrl = 'http://127.0.0.1:18080',
    [string]$Phone = '13700000001',
    [string]$Password = 'User@12345',
    [string]$Question = '',
    [long]$ShopId = 1
)

$ErrorActionPreference = 'Stop'
$BaseUrl = $BaseUrl.TrimEnd('/')

# Default question: "tui kuan gui ding shi shen me" (refund policy wording).
# Built from Unicode code points to keep the script file ASCII-only.
if ([string]::IsNullOrWhiteSpace($Question)) {
    $Question = [string]::Concat(
        [char]0x9000, [char]0x6B3E, [char]0x89C4, [char]0x5B9A,
        [char]0x662F, [char]0x4EC0, [char]0x4E48)
}

Write-Host ('LocalMind AI chat smoke -> ' + $BaseUrl) -ForegroundColor Cyan

try {
    $loginBody = @{ phone = $Phone; password = $Password } | ConvertTo-Json -Compress
    $login = Invoke-RestMethod -Uri ($BaseUrl + '/api/v1/auth/login') -Method Post `
        -ContentType 'application/json' -Body $loginBody
}
catch {
    Write-Host ('login failed: ' + $_.Exception.Message) -ForegroundColor Red
    exit 1
}

$token = $null
if ($null -ne $login -and $null -ne $login.data) {
    $token = $login.data.accessToken
}
if ([string]::IsNullOrEmpty($token) -and $null -ne $login) {
    $token = $login.accessToken
}
if ([string]::IsNullOrEmpty($token)) {
    Write-Host 'login failed: no accessToken in response' -ForegroundColor Red
    exit 1
}

# Never print the full token.
$tokenPreview = $token.Substring(0, [Math]::Min(8, $token.Length)) + '****'
Write-Host ('token: ' + $tokenPreview)
Write-Host ('question: ' + $Question)

$chatBody = @{ conversationId = $null; shopId = $ShopId; question = $Question } | ConvertTo-Json -Compress
$bodyFile = [System.IO.Path]::GetTempFileName()
$utf8NoBom = New-Object System.Text.UTF8Encoding -ArgumentList $false
[System.IO.File]::WriteAllText($bodyFile, $chatBody, $utf8NoBom)

$state = [pscustomobject]@{
    FirstTokenMs = -1
    EventCount   = 0
    Done         = $false
    ErrorEvent   = $false
}
$curlExit = 0
$watch = [System.Diagnostics.Stopwatch]::StartNew()

try {
    & curl.exe -N -sS --max-time 180 -X POST ($BaseUrl + '/api/v1/ai/chat') `
        -H ('Authorization: Bearer ' + $token) `
        -H 'Content-Type: application/json' `
        -H 'Accept: text/event-stream' `
        --data-binary ('@' + $bodyFile) 2>&1 | ForEach-Object {
            $line = [string]$_
            Write-Host $line
            if ($line -match '^event:\s*(\S+)') {
                $eventName = $Matches[1].Trim()
                $state.EventCount++
                if ($eventName -eq 'delta' -and $state.FirstTokenMs -lt 0) {
                    $state.FirstTokenMs = $watch.ElapsedMilliseconds
                }
                if ($eventName -eq 'done') {
                    $state.Done = $true
                }
                if ($eventName -eq 'error') {
                    $state.ErrorEvent = $true
                }
            }
        }
    $curlExit = $LASTEXITCODE
}
catch {
    # The server closes the SSE response right after the done event, so curl may
    # report exit 18 ("transfer closed with outstanding data"). A completed,
    # error-free stream is still a success.
    if ($state.Done -and -not $state.ErrorEvent) {
        $curlExit = 0
    }
    else {
        Write-Host ('curl failed: ' + $_.Exception.Message) -ForegroundColor Red
        $curlExit = 1
    }
}
finally {
    $watch.Stop()
    Remove-Item -LiteralPath $bodyFile -Force -ErrorAction SilentlyContinue
}

Write-Host ''
if ($state.FirstTokenMs -ge 0) {
    Write-Host ('first token: ' + $state.FirstTokenMs + ' ms')
}
else {
    Write-Host 'first token: n/a'
}
Write-Host ('events: ' + $state.EventCount + ', done: ' + $state.Done +
    ', elapsed: ' + $watch.ElapsedMilliseconds + ' ms')

if ($curlExit -ne 0 -and -not ($state.Done -and -not $state.ErrorEvent -and
        ($curlExit -eq 18 -or $curlExit -eq 56))) {
    Write-Host ('FAILED: curl exit code ' + $curlExit) -ForegroundColor Red
    exit $curlExit
}
if (-not $state.Done) {
    Write-Host 'FAILED: stream ended without a done event' -ForegroundColor Red
    exit 1
}
if ($state.ErrorEvent) {
    Write-Host 'FAILED: stream contained an error event' -ForegroundColor Red
    exit 1
}

Write-Host 'OK: SSE stream completed' -ForegroundColor Green
exit 0
