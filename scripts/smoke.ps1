<#
.SYNOPSIS
    LocalMind end-to-end smoke test.

.DESCRIPTION
    Hits an already-running instance and walks the happy path:
      health -> admin login -> merchant login -> public shop -> create order
      -> mock pay callback -> order status -> AI chat over SSE (first 200 chars).
    Prints one PASS/FAIL line per step and exits with code 1 if any step failed.

    Every JSON body is written to a temp file and handed to curl.exe via
    --data-binary "@file", so Windows PowerShell never has to quote JSON on the
    command line (the usual source of broken payloads on zh-CN systems).

    Requires: curl.exe (Windows 10+), a running app started with seed data
    enabled (default for the dev profile), and an AI key if the chat step is
    expected to produce deltas.

    Administrator credentials have no defaults: set SEED_ADMIN_PHONE /
    SEED_ADMIN_PASSWORD in the environment or pass -AdminPhone / -AdminPassword.

.PARAMETER BaseUrl
    Base URL of the running instance. Default: http://127.0.0.1:8080

.PARAMETER PaySecret
    Shared secret used by the mock pay callback signer. Default matches
    localmind.pay.secret in application.yml.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\smoke.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\smoke.ps1 -BaseUrl http://127.0.0.1:9090
#>
[CmdletBinding()]
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$AdminPhone = $env:SEED_ADMIN_PHONE,
    [string]$AdminPassword = $env:SEED_ADMIN_PASSWORD,
    [string]$MerchantPhone = '13900000001',
    [string]$MerchantPassword = 'Merchant@123',
    [string]$UserPhone = '13700000001',
    [string]$UserPassword = 'User@12345',
    [string]$PaySecret = 'localmind-dev-pay-secret'
)

$ErrorActionPreference = 'Stop'
$BaseUrl = $BaseUrl.TrimEnd('/')
if ([string]::IsNullOrWhiteSpace($AdminPhone) -or [string]::IsNullOrWhiteSpace($AdminPassword)) {
    Write-Host '[FAIL] Missing admin credentials: set SEED_ADMIN_PHONE and SEED_ADMIN_PASSWORD, or pass -AdminPhone / -AdminPassword.' -ForegroundColor Red
    exit 2
}

$script:Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$script:TmpRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('localmind-smoke-' + [guid]::NewGuid().ToString('N'))
$script:FailureCount = 0
$script:ShopId = $null
$script:ProductId = $null
$script:OrderNo = $null
$script:OrderAmount = $null
$script:UserToken = $null

New-Item -ItemType Directory -Force -Path $script:TmpRoot | Out-Null

function Write-Report {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][bool]$Passed,
        [string]$Detail = ''
    )
    $line = '{0} {1} {2}' -f $Name, '->', $Detail
    if ($Passed) {
        Write-Host ('[PASS] ' + $line) -ForegroundColor Green
    }
    else {
        Write-Host ('[FAIL] ' + $line) -ForegroundColor Red
        $script:FailureCount = $script:FailureCount + 1
    }
}

function Complete-Smoke {
    Remove-Item -Recurse -Force -Path $script:TmpRoot -ErrorAction SilentlyContinue
    Write-Host ''
    if ($script:FailureCount -eq 0) {
        Write-Host 'SMOKE PASS' -ForegroundColor Green
        exit 0
    }
    Write-Host ('SMOKE FAIL: {0} step(s) failed' -f $script:FailureCount) -ForegroundColor Red
    exit 1
}

function Write-JsonBody {
    param(
        [Parameter(Mandatory = $true)]$Value,
        [Parameter(Mandatory = $true)][string]$Name
    )
    $path = Join-Path $script:TmpRoot ($Name + '.json')
    $json = $Value | ConvertTo-Json -Depth 10 -Compress
    [System.IO.File]::WriteAllText($path, $json, $script:Utf8NoBom)
    return $path
}

function Read-JsonBody {
    param([Parameter(Mandatory = $true)][string]$Path)
    $text = [System.IO.File]::ReadAllText($Path)
    if ([string]::IsNullOrWhiteSpace($text)) {
        return $null
    }
    return $text | ConvertFrom-Json
}

function Invoke-Curl {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Url,
        [string]$BodyFile,
        [string]$Token,
        [string]$OutFile,
        [int]$TimeoutSec = 30
    )
    if ([string]::IsNullOrEmpty($OutFile)) {
        $OutFile = Join-Path $script:TmpRoot ('resp-' + [guid]::NewGuid().ToString('N') + '.out')
    }
    $curlArgs = @('-sS', '--max-time', "$TimeoutSec", '-X', $Method, '-o', $OutFile, '-w', '%{http_code}')
    if (-not [string]::IsNullOrEmpty($Token)) {
        $curlArgs += @('-H', "Authorization: Bearer $Token")
    }
    if (-not [string]::IsNullOrEmpty($BodyFile)) {
        $curlArgs += @('-H', 'Content-Type: application/json', '--data-binary', "@$BodyFile")
    }
    $curlArgs += $Url

    $raw = & curl.exe @curlArgs 2>$null
    $text = ''
    if ($null -ne $raw) {
        $text = (($raw | Out-String) -replace '\s', '')
    }
    if ($text -notmatch '^\d{3}$') {
        return [pscustomobject]@{ Status = 0; Body = $OutFile }
    }
    return [pscustomobject]@{ Status = [int]$text; Body = $OutFile }
}

function Get-HmacHex {
    param(
        [Parameter(Mandatory = $true)][string]$Secret,
        [Parameter(Mandatory = $true)][string]$Content
    )
    $hmac = New-Object System.Security.Cryptography.HMACSHA256
    try {
        $hmac.Key = [System.Text.Encoding]::UTF8.GetBytes($Secret)
        $bytes = $hmac.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($Content))
    }
    finally {
        $hmac.Dispose()
    }
    return ([System.BitConverter]::ToString($bytes)).Replace('-', '').ToLowerInvariant()
}

function Get-AccessToken {
    param(
        [Parameter(Mandatory = $true)][string]$Phone,
        [Parameter(Mandatory = $true)][string]$Password,
        [Parameter(Mandatory = $true)][string]$Label
    )
    $body = Write-JsonBody -Value ([ordered]@{ phone = $Phone; password = $Password }) -Name ('login-' + $Label)
    $resp = Invoke-Curl -Method 'POST' -Url ($BaseUrl + '/api/v1/auth/login') -BodyFile $body
    if ($resp.Status -ne 200) {
        throw ('login HTTP ' + $resp.Status)
    }
    $payload = Read-JsonBody -Path $resp.Body
    if ($null -eq $payload -or $null -eq $payload.data -or [string]::IsNullOrEmpty($payload.data.accessToken)) {
        throw 'login returned no accessToken'
    }
    return [string]$payload.data.accessToken
}

Write-Host ''
Write-Host ('LocalMind smoke test -> ' + $BaseUrl) -ForegroundColor Cyan
Write-Host ''

# ---------------------------------------------------------------- 1. health
try {
    $health = Invoke-Curl -Method 'GET' -Url ($BaseUrl + '/actuator/health')
    $healthBody = Read-JsonBody -Path $health.Body
    if ($health.Status -eq 200 -and $null -ne $healthBody -and $healthBody.status -eq 'UP') {
        Write-Report -Name 'health' -Passed $true -Detail 'HTTP 200 status=UP'
    }
    else {
        Write-Report -Name 'health' -Passed $false -Detail ('HTTP ' + $health.Status)
        Complete-Smoke
    }
}
catch {
    Write-Report -Name 'health' -Passed $false -Detail $_.Exception.Message
    Write-Host 'Is the app running? Try: powershell -NoProfile -ExecutionPolicy Bypass -File scripts\dev-up.ps1' -ForegroundColor Yellow
    Complete-Smoke
}

# ----------------------------------------------------------- 2. admin login
try {
    $adminToken = Get-AccessToken -Phone $AdminPhone -Password $AdminPassword -Label 'admin'
    Write-Report -Name 'admin-login' -Passed $true -Detail ('token length ' + $adminToken.Length)
}
catch {
    Write-Report -Name 'admin-login' -Passed $false -Detail $_.Exception.Message
}

# -------------------------------------------------------- 3. merchant login
try {
    $merchantToken = Get-AccessToken -Phone $MerchantPhone -Password $MerchantPassword -Label 'merchant'
    Write-Report -Name 'merchant-login' -Passed $true -Detail ('token length ' + $merchantToken.Length)
}
catch {
    Write-Report -Name 'merchant-login' -Passed $false -Detail $_.Exception.Message
}

# ------------------------------------------------------- 4. user login + shop
try {
    $script:UserToken = Get-AccessToken -Phone $UserPhone -Password $UserPassword -Label 'user'
    Write-Report -Name 'user-login' -Passed $true -Detail ('token length ' + $script:UserToken.Length)
}
catch {
    Write-Report -Name 'user-login' -Passed $false -Detail $_.Exception.Message
}

try {
    $shopResp = Invoke-Curl -Method 'GET' -Url ($BaseUrl + '/api/v1/shops?page=1&size=5')
    $shopBody = Read-JsonBody -Path $shopResp.Body
    if ($shopResp.Status -ne 200) {
        throw ('HTTP ' + $shopResp.Status)
    }
    # 过滤掉 JSON 里可能出现的 null 元素，保证后面取到的 id 是可用的
    $shops = @($shopBody.data.records) | Where-Object { $null -ne $_ -and $null -ne $_.id }
    if ($shops.Count -eq 0) {
        throw 'no shop returned; is localmind.seed.enabled=true?'
    }
    $script:ShopId = [long]$shops[0].id
    Write-Report -Name 'public-shop-list' -Passed $true -Detail ('shopId=' + $script:ShopId + ' name=' + $shops[0].name)
}
catch {
    Write-Report -Name 'public-shop-list' -Passed $false -Detail $_.Exception.Message
}

try {
    if ($null -eq $script:ShopId) {
        throw 'shopId unknown, skipped'
    }
    $productResp = Invoke-Curl -Method 'GET' -Url ($BaseUrl + '/api/v1/shops/' + $script:ShopId + '/products?page=1&size=10')
    $productBody = Read-JsonBody -Path $productResp.Body
    if ($productResp.Status -ne 200) {
        throw ('HTTP ' + $productResp.Status)
    }
    $onShelf = @($productBody.data.records) | Where-Object { $null -ne $_ -and $_.status -eq 1 }
    if ($onShelf.Count -eq 0) {
        throw 'no on-shelf product for this shop'
    }
    $script:ProductId = [long]$onShelf[0].id
    Write-Report -Name 'public-shop-detail' -Passed $true -Detail ('productId=' + $script:ProductId + ' name=' + $onShelf[0].name)
}
catch {
    Write-Report -Name 'public-shop-detail' -Passed $false -Detail $_.Exception.Message
}

# -------------------------------------------------------------- 5. new order
try {
    if ($null -eq $script:ShopId -or $null -eq $script:ProductId) {
        throw 'shop/product unknown, skipped'
    }
    if ([string]::IsNullOrEmpty($script:UserToken)) {
        throw 'user token missing, skipped'
    }
    $orderPayload = [ordered]@{
        shopId = $script:ShopId
        items  = @([ordered]@{ productId = $script:ProductId; quantity = 1 })
    }
    $orderBody = Write-JsonBody -Value $orderPayload -Name 'create-order'
    $orderResp = Invoke-Curl -Method 'POST' -Url ($BaseUrl + '/api/v1/orders') -BodyFile $orderBody -Token $script:UserToken
    if ($orderResp.Status -ne 200) {
        throw ('HTTP ' + $orderResp.Status + ' body ' + [System.IO.File]::ReadAllText($orderResp.Body))
    }
    $orderJson = Read-JsonBody -Path $orderResp.Body
    $script:OrderNo = [string]$orderJson.data.orderNo
    if ([string]::IsNullOrEmpty($script:OrderNo)) {
        throw 'orderNo missing in response'
    }
    # Keep the amount exactly as the server printed it: the sign is computed over
    # amount.toPlainString(), and 26.00 must not be re-serialized as 26.
    $rawOrder = [System.IO.File]::ReadAllText($orderResp.Body)
    if ($rawOrder -notmatch '"payAmount"\s*:\s*"?([0-9]+(?:\.[0-9]+)?)"?') {
        throw 'payAmount not found in order response'
    }
    $script:OrderAmount = [string]$matches[1]
    Write-Report -Name 'create-order' -Passed $true -Detail ('orderNo=' + $script:OrderNo + ' payAmount=' + $script:OrderAmount)
}
catch {
    Write-Report -Name 'create-order' -Passed $false -Detail $_.Exception.Message
}

# ------------------------------------------------- 6. mock payment callback
try {
    if ([string]::IsNullOrEmpty($script:OrderNo) -or [string]::IsNullOrEmpty($script:OrderAmount)) {
        throw 'order unknown, skipped'
    }
    $payNo = 'SMOKE' + (Get-Date -Format 'yyyyMMddHHmmss') + (Get-Random -Minimum 1000 -Maximum 9999)
    $sign = Get-HmacHex -Secret $PaySecret -Content ($script:OrderNo + $script:OrderAmount + $payNo + 'SUCCESS')
    $payJson = '{"orderNo":"' + $script:OrderNo + '","payNo":"' + $payNo + '","amount":' + $script:OrderAmount + ',"status":"SUCCESS","sign":"' + $sign + '"}'
    $payBody = Join-Path $script:TmpRoot 'pay-callback.json'
    [System.IO.File]::WriteAllText($payBody, $payJson, $script:Utf8NoBom)
    $payResp = Invoke-Curl -Method 'POST' -Url ($BaseUrl + '/api/v1/pay/mock-callback') -BodyFile $payBody -Token $script:UserToken
    if ($payResp.Status -ne 200) {
        throw ('HTTP ' + $payResp.Status + ' body ' + [System.IO.File]::ReadAllText($payResp.Body))
    }
    $payResult = Read-JsonBody -Path $payResp.Body
    if ($null -eq $payResult -or $payResult.code -ne 0) {
        throw ('business code ' + $payResult.code + ' ' + $payResult.message)
    }
    Write-Report -Name 'mock-pay-callback' -Passed $true -Detail ('payNo=' + $payNo)
}
catch {
    Write-Report -Name 'mock-pay-callback' -Passed $false -Detail $_.Exception.Message
}

# ----------------------------------------------------------- 7. order status
try {
    if ([string]::IsNullOrEmpty($script:OrderNo)) {
        throw 'order unknown, skipped'
    }
    $detailResp = Invoke-Curl -Method 'GET' -Url ($BaseUrl + '/api/v1/orders/' + $script:OrderNo) -Token $script:UserToken
    if ($detailResp.Status -ne 200) {
        throw ('HTTP ' + $detailResp.Status)
    }
    $detailJson = Read-JsonBody -Path $detailResp.Body
    $status = [string]$detailJson.data.status
    if ($status -eq 'PAID' -or $status -eq 'COMPLETED') {
        Write-Report -Name 'order-status' -Passed $true -Detail ('status=' + $status)
    }
    else {
        Write-Report -Name 'order-status' -Passed $false -Detail ('status=' + $status + ' expected PAID')
    }
}
catch {
    Write-Report -Name 'order-status' -Passed $false -Detail $_.Exception.Message
}

# ------------------------------------------------------------- 8. AI chat SSE
try {
    if ([string]::IsNullOrEmpty($script:UserToken)) {
        throw 'user token missing, skipped'
    }
    $chatPayload = [ordered]@{
        shopId   = $script:ShopId
        question = 'What is the signature dish of this shop?'
    }
    $chatBody = Write-JsonBody -Value $chatPayload -Name 'ai-chat'
    $sseOut = Join-Path $script:TmpRoot 'ai-chat.sse'
    $sseArgs = @(
        '-sS', '-N', '--max-time', '60',
        '-X', 'POST',
        '-H', ("Authorization: Bearer " + $script:UserToken),
        '-H', 'Content-Type: application/json',
        '-H', 'Accept: text/event-stream',
        '--data-binary', "@$chatBody",
        '-o', $sseOut,
        ($BaseUrl + '/api/v1/ai/chat')
    )
    & curl.exe @sseArgs 2>$null | Out-Null

    $sse = ''
    if (Test-Path -LiteralPath $sseOut) {
        $sse = [System.IO.File]::ReadAllText($sseOut)
    }
    $preview = $sse
    if ($preview.Length -gt 200) {
        $preview = $preview.Substring(0, 200)
    }
    $preview = ($preview -replace "`r", ' ') -replace "`n", ' | '

    if ([string]::IsNullOrEmpty($sse) -or $sse -notmatch '(?m)^event:') {
        throw ('no SSE event received; preview=' + $preview)
    }
    if ($sse -match '(?m)^event:error' -and $sse -notmatch '(?m)^event:delta') {
        throw ('SSE returned only error event; preview=' + $preview)
    }
    Write-Report -Name 'ai-chat-sse' -Passed $true -Detail ('preview=' + $preview)
}
catch {
    Write-Report -Name 'ai-chat-sse' -Passed $false -Detail $_.Exception.Message
}

Complete-Smoke
