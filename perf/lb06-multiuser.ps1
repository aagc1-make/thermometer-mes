# =====================================================================
# LB-06 multi-user concurrent login & load distribution check
#
# Prerequisites:
#   1. 30 users created: scripts/lb06-users.sql (lb01~lb30, password admin123)
#   2. captcha disabled: docker exec ktg-redis redis-cli set sys_config:sys.account.captchaOnOff false
#   3. access through Nginx (default http://localhost:18000/prod-api)
#
# Run:
#   powershell -ExecutionPolicy Bypass -File perf\lb06-multiuser.ps1
#
# Output: login success rate, request success rate, X-Upstream distribution
# =====================================================================
param(
    [string]$BaseUrl = 'http://localhost:18000/prod-api',
    [string]$Password = 'admin123',
    [int]$Users = 30,
    [int]$RequestsPerUser = 5
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http

$base = $BaseUrl.TrimEnd('/')
Write-Host "[1/3] concurrent login for $Users accounts ..."

$tasks = @()
$labels = @()
for ($i = 1; $i -le $Users; $i++) {
    $name = 'lb' + $i.ToString('00')
    $client = New-Object System.Net.Http.HttpClient
    $client.Timeout = [TimeSpan]::FromSeconds(30)
    $body = '{"username":"' + $name + '","password":"' + $Password + '"}'
    $content = New-Object System.Net.Http.StringContent($body, [Text.Encoding]::UTF8, 'application/json')
    $tasks += $client.PostAsync("$base/login", $content)
    $labels += $name
}
[Threading.Tasks.Task]::WaitAll($tasks)

$tokens = @{}
$loginOk = 0
for ($i = 0; $i -lt $tasks.Count; $i++) {
    $resp = $tasks[$i].Result
    $json = $resp.Content.ReadAsStringAsync().Result | ConvertFrom-Json
    if ($json.code -eq 200 -and $json.token) {
        $tokens[$labels[$i]] = $json.token
        $loginOk++
    }
    else {
        Write-Host ("      login failed " + $labels[$i] + ": " + $json.msg)
    }
}
Write-Host "      login success $loginOk / $Users"

Write-Host "[2/3] each account requests /getInfo $RequestsPerUser times ..."
$upstream = @{}
$requestOk = 0
$requestTotal = 0
foreach ($name in $tokens.Keys) {
    $client = New-Object System.Net.Http.HttpClient
    $client.Timeout = [TimeSpan]::FromSeconds(30)
    $client.DefaultRequestHeaders.Authorization =
        New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $tokens[$name])
    for ($r = 0; $r -lt $RequestsPerUser; $r++) {
        $resp = $client.GetAsync("$base/getInfo").Result
        $requestTotal++
        $body = $resp.Content.ReadAsStringAsync().Result
        try {
            $json = $body | ConvertFrom-Json
            if ($resp.IsSuccessStatusCode -and $json.code -eq 200) {
                $requestOk++
            }
        }
        catch {
            # non-JSON response counts as failure
        }
        $values = $null
        if ($resp.Headers.TryGetValues('X-Upstream', [ref]$values)) {
            $key = ($values | Select-Object -First 1)
            if ($upstream.ContainsKey($key)) { $upstream[$key] = $upstream[$key] + 1 }
            else { $upstream[$key] = 1 }
        }
    }
}

Write-Host "[3/3] result"
Write-Host ("      loginOk=" + $loginOk + "/" + $Users)
Write-Host ("      requestOk=" + $requestOk + "/" + $requestTotal)
foreach ($key in $upstream.Keys) {
    Write-Host ("      X-Upstream " + $key + ": " + $upstream[$key])
}

$result = [ordered]@{
    loginOk      = $loginOk
    loginTotal   = $Users
    requestOk    = $requestOk
    requestTotal = $requestTotal
    upstream     = $upstream
}
$result | ConvertTo-Json -Depth 4 | Set-Content -Path 'perf/lb06-multiuser-result.json' -Encoding UTF8
Write-Host "      written to perf/lb06-multiuser-result.json"
