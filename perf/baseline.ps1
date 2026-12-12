# =====================================================================
# MES 性能基线采集脚本（BASE-05）
#
# 用途：在改造前采集核心查询接口的 TPS、P50/P95/P99、错误率，形成可对比的基线。
# 前置：
#   1. 后端已启动（默认 http://127.0.0.1:8080），数据库已导入业务数据；
#   2. 临时关闭登录验证码：
#      redis-cli set sys_config:sys.account.captchaOnOff false
#      （压测结束后改回 true）
# 运行：
#   powershell -ExecutionPolicy Bypass -File perf\baseline.ps1
#   powershell -ExecutionPolicy Bypass -File perf\baseline.ps1 -Concurrency 20 -DurationSeconds 120
# =====================================================================
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$User = 'admin',
    [string]$Password = 'admin123',
    [int]$DurationSeconds = 60,
    [int]$Concurrency = 10,
    [int]$TimeoutSeconds = 30,
    [int]$ThinkMs = 10,
    [string]$OutputPath = ''
)

$ErrorActionPreference = 'Stop'

$endpoints = @(
    '/mes/pro/workorder/list?pageNum=1&pageSize=10',
    '/mes/pro/feedback/list?pageNum=1&pageSize=10',
    '/mes/wm/wmstock/list?pageNum=1&pageSize=10',
    '/mes/dv/machinery/list?pageNum=1&pageSize=10',
    '/mes/optimization/screen/region',
    '/mes/optimization/db/routing'
)

Write-Host "[1/4] 登录获取 token ..."
$loginBody = @{ username = $User; password = $Password } | ConvertTo-Json
$login = Invoke-RestMethod -Uri "$BaseUrl/login" -Method Post -ContentType 'application/json;charset=utf-8' -Body $loginBody
if (-not $login.token) {
    throw "登录失败：$($login.msg)。请确认验证码已关闭（sys_config:sys.account.captchaOnOff=false）"
}
$token = $login.token
Write-Host "      token 获取成功"

$fullUrls = $endpoints | ForEach-Object { $BaseUrl + $_ }

$deadline = [DateTime]::UtcNow.AddSeconds($DurationSeconds)

$worker = {
    param($cfg)
    Add-Type -AssemblyName System.Net.Http
    $results = New-Object System.Collections.ArrayList
    $handler = New-Object System.Net.Http.HttpClientHandler
    $handler.UseProxy = $false
    $client = New-Object System.Net.Http.HttpClient($handler)
    $client.Timeout = [TimeSpan]::FromSeconds($cfg.TimeoutSeconds)
    $client.DefaultRequestHeaders.Authorization =
        New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $cfg.Token)
    $rnd = New-Object System.Random
    while ([DateTime]::UtcNow -lt $cfg.Deadline) {
        $url = $cfg.Urls[$rnd.Next(0, $cfg.Urls.Count)]
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $ok = $false
        $code = 0
        try {
            $resp = $client.GetAsync($url).GetAwaiter().GetResult()
            $code = [int]$resp.StatusCode
            $null = $resp.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            $ok = $resp.IsSuccessStatusCode
        } catch {
            $ok = $false
            if (-not $cfg.ErrorText) { $cfg.ErrorText = $_.Exception.Message }
        }
        $sw.Stop()
        $null = $results.Add([pscustomobject]@{
            url  = $url
            ms   = [double]$sw.Elapsed.TotalMilliseconds
            ok   = $ok
            code = $code
        })
        if ($cfg.ThinkMs -gt 0) { Start-Sleep -Milliseconds $cfg.ThinkMs }
    }
    $client.Dispose()
    ,$results.ToArray()
}

Write-Host "[2/4] 启动 $Concurrency 个并发用户，持续 $DurationSeconds 秒 ..."
$pool = [runspacefactory]::CreateRunspacePool(1, $Concurrency, $Host)
$pool.Open()

$handles = @()
$workerCfg = @{
    Token          = $token
    Urls           = $fullUrls
    Deadline       = $deadline
    TimeoutSeconds = $TimeoutSeconds
    ThinkMs        = $ThinkMs
    ErrorText      = ''
}
for ($i = 0; $i -lt $Concurrency; $i++) {
    $ps = [powershell]::Create()
    $ps.RunspacePool = $pool
    $null = $ps.AddScript($worker).AddArgument($workerCfg)
    $handles += [pscustomobject]@{ PS = $ps; Handle = $ps.BeginInvoke() }
}

$samples = New-Object System.Collections.ArrayList
foreach ($h in $handles) {
    $out = $h.PS.EndInvoke($h.Handle)
    foreach ($item in $out) {
        if ($item -is [System.Collections.IEnumerable] -and $item -isnot [string]) {
            foreach ($row in $item) { $null = $samples.Add($row) }
        } elseif ($null -ne $item) {
            $null = $samples.Add($item)
        }
    }
    $h.PS.Dispose()
}
$pool.Close()
$pool.Dispose()

Write-Host "[3/4] 采样完成，共 $($samples.Count) 次请求，开始统计 ..."
if ($workerCfg.ErrorText) { Write-Host ("      采样异常：" + $workerCfg.ErrorText) -ForegroundColor Yellow }

if ($samples.Count -eq 0) {
    throw '没有采集到任何请求，请检查后端是否可访问'
}

$okSamples = @($samples | Where-Object { $_.ok })
$failCount = $samples.Count - $okSamples.Count
$sorted = @($samples | ForEach-Object { [double]$_.ms } | Sort-Object)

function Get-Percentile($values, [double]$p) {
    if ($values.Count -eq 0) { return 0 }
    $index = [math]::Ceiling($p * $values.Count) - 1
    if ($index -lt 0) { $index = 0 }
    if ($index -ge $values.Count) { $index = $values.Count - 1 }
    return [math]::Round([double]$values[$index], 2)
}

$p50 = Get-Percentile $sorted 0.50
$p95 = Get-Percentile $sorted 0.95
$p99 = Get-Percentile $sorted 0.99
$avg = [math]::Round((($sorted | Measure-Object -Average).Average), 2)
$tps = [math]::Round($samples.Count / $DurationSeconds, 2)
$errRate = [math]::Round(($failCount / $samples.Count) * 100, 2)

# 按接口统计
$byUrl = $samples | Group-Object url | ForEach-Object {
    $list = @($_.Group | ForEach-Object { [double]$_.ms } | Sort-Object)
    [pscustomobject]@{
        Url   = $_.Name.Replace($BaseUrl, '')
        Count = $_.Count
        Avg   = [math]::Round((($list | Measure-Object -Average).Average), 2)
        P95   = Get-Percentile $list 0.95
        Err   = @($_.Group | Where-Object { -not $_.ok }).Count
    }
}

$machine = "$env:COMPUTERNAME / $([System.Environment]::ProcessorCount) vCPU / " +
    "$([math]::Round([System.Environment]::WorkingSet / 1MB, 0)) MB 脚本进程内存"

$md = @()
$md += '# MES 性能基线报告（BASE-05）'
$md += ''
$md += ('- 采集时间：' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'))
$md += ('- 压测地址：' + $BaseUrl)
$md += ('- 并发用户：' + $Concurrency + '，持续：' + $DurationSeconds + ' 秒')
$md += ('- 执行机：' + $machine)
$md += ''
$md += '## 汇总指标'
$md += ''
$md += '| 指标 | 数值 |'
$md += '| --- | --- |'
$md += ('| 总请求数 | ' + $samples.Count + ' |')
$md += ('| 吞吐 TPS | ' + $tps + ' |')
$md += ('| 平均响应 | ' + $avg + ' ms |')
$md += ('| P50 | ' + $p50 + ' ms |')
$md += ('| P95 | ' + $p95 + ' ms |')
$md += ('| P99 | ' + $p99 + ' ms |')
$md += ('| 错误率 | ' + $errRate + ' % |')
$md += ''
$md += '## 分接口指标'
$md += ''
$md += '| 接口 | 请求数 | 平均 ms | P95 ms | 失败数 |'
$md += '| --- | --- | --- | --- | --- |'
foreach ($row in ($byUrl | Sort-Object Url)) {
    $md += ('| ' + $row.Url + ' | ' + $row.Count + ' | ' + $row.Avg + ' | ' + $row.P95 + ' | ' + $row.Err + ' |')
}
$md += ''

$text = $md -join "`r`n"
Write-Host "[4/4] 统计结果"
Write-Host $text

if ($OutputPath) {
    if ([System.IO.Path]::IsPathRooted($OutputPath)) { $full = $OutputPath }
    else { $full = Join-Path (Get-Location).Path $OutputPath }
    $dir = Split-Path -Parent $full
    if ($dir -and -not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir | Out-Null }
    [System.IO.File]::WriteAllText($full, $text, (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "      已写入 $full"
}
