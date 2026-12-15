# =====================================================================
# QA-01 核心链路回归脚本（P0 / P1）
#   运行前提：docker compose 已拉起（默认读取 .env 端口，可通过参数覆盖）
#   用法：
#     powershell -ExecutionPolicy Bypass -File scripts/regression-core.ps1
#   输出：控制台逐项 PASS/FAIL + 汇总通过率；任一 FAIL 时退出码 1
# =====================================================================
param(
    [string]$FrontUrl,
    [string]$ApiBase,
    [string]$MinioUrl,
    [string]$User = "admin",
    [string]$Pass = "admin123",
    [ValidateCount(3, 3)][int[]]$BackendPorts
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path "$PSScriptRoot\..").Path
# 与 Compose 一致，进程环境优先于 .env；仅读取公开端口、对象存储 URL 与功能开关。
$settings = @{}
$envFile = Join-Path $repoRoot ".env"
if (Test-Path $envFile) {
    foreach ($line in Get-Content -LiteralPath $envFile) {
        if ($line -match '^\s*(FRONTEND_PORT|BACKEND[23]?_PORT|MINIO_PUBLIC_URL|MINIO_PORT|MES_LB_ALGORITHM|MES_MQ_ENABLED)\s*=\s*([^#]+)') {
            $settings[$Matches[1]] = $Matches[2].Trim().Trim('"').Trim("'")
        }
    }
}
function Get-Setting($key, $fallback) {
    $value = [Environment]::GetEnvironmentVariable($key)
    if ($value) { return $value }
    if ($settings[$key]) { return $settings[$key] }
    return $fallback
}
if (-not $FrontUrl) { $FrontUrl = "http://localhost:$(Get-Setting FRONTEND_PORT 80)" }
if (-not $ApiBase) { $ApiBase = "$($FrontUrl.TrimEnd('/'))/prod-api" }
if (-not $MinioUrl) { $MinioUrl = Get-Setting MINIO_PUBLIC_URL "http://localhost:$(Get-Setting MINIO_PORT 9100)" }
if (-not $BackendPorts) {
    $BackendPorts = @((Get-Setting BACKEND_PORT 8080), (Get-Setting BACKEND2_PORT 8082), (Get-Setting BACKEND3_PORT 8083))
}
$algorithm = Get-Setting MES_LB_ALGORITHM round_robin
$mqEnabled = (Get-Setting MES_MQ_ENABLED true) -in @("true", "1", "yes", "on")
$curl = (Get-Command curl -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
$tmp = Join-Path ([IO.Path]::GetTempPath()) "mes-regression"
if (-not (Test-Path $tmp)) { New-Item -ItemType Directory -Path $tmp | Out-Null }

$script:results = @()
function Assert($name, $script, $check) {
    try {
        $data = & $script
        $ok = & $check $data
        $script:results += [pscustomobject]@{ Name = $name; Pass = [bool]$ok; Detail = "" }
        if ($ok) { Write-Host ("PASS  " + $name) -ForegroundColor Green }
        else { Write-Host ("FAIL  " + $name) -ForegroundColor Red }
    }
    catch {
        $script:results += [pscustomobject]@{ Name = $name; Pass = $false; Detail = $_.Exception.Message }
        Write-Host ("FAIL  " + $name + "  -> " + $_.Exception.Message) -ForegroundColor Red
    }
}

Write-Host "== 登录 ==" -ForegroundColor Cyan
$token = $env:MES_REGRESSION_TOKEN
if (-not $token) {
    $loginBody = @{ username = $User; password = $Pass } | ConvertTo-Json -Compress
    $login = Invoke-RestMethod -Uri "$ApiBase/login" -Method Post -Body $loginBody -ContentType "application/json"
    $token = $login.token
    if (-not $token) { throw "登录失败。如启用验证码，请先正常登录，再通过 MES_REGRESSION_TOKEN 传入本次会话令牌。" }
}
$headers = @{ Authorization = "Bearer $token" }

$opt = "$ApiBase/mes/optimization"

# ---------------- P0 ----------------
Assert "BASE-01 三实例健康检查" {
    $status = @()
    foreach ($p in $BackendPorts) {
        $r = Invoke-RestMethod -Uri "http://localhost:$p/mes/optimization/health" -TimeoutSec 10
        $status += $r.code
    }
    $status
} { param($d) ($d -join ",") -eq "200,200,200" }

Assert "BASE-02 Flyway 迁移记录存在" {
    $out = 'SELECT COUNT(*) FROM flyway_schema_history;' | docker exec -i ktg-mysql-master sh -c 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot -N --database=$MYSQL_DATABASE'
    if ($LASTEXITCODE -ne 0) { throw "无法读取主库 Flyway 迁移记录" }
    [int](($out | Where-Object { $_ -match '^\d+$' } | Select-Object -Last 1))
} { param($d) $d -ge 3 }

Assert "BASE-05 性能基线报告存在" {
    Test-Path (Join-Path $repoRoot "perf/baseline-result.md")
} { param($d) $d }

Assert "BASE-06 环境自检 4 项以上 UP" {
    Invoke-RestMethod -Uri "$opt/env/check" -Headers $headers
} {
    param($d)
    $up = @($d.data.components | Where-Object { $_.status -eq "UP" })
    $rabbit = @($d.data.components | Where-Object { $_.name -eq "rabbitmq" })
    $expected = if ($mqEnabled) { "UP" } else { "SKIP" }
    return ($d.code -eq 200 -and $up.Count -ge 4 -and $rabbit.Count -eq 1 -and $rabbit[0].status -eq $expected)
}

Assert "CACHE-01 缓存命中统计可查" {
    Invoke-RestMethod -Uri "$opt/cache/stats" -Headers $headers
} { param($d) $d.code -eq 200 -and $null -ne $d.data.hitRate }

Assert "CACHE-06 缓存看板可查" {
    Invoke-RestMethod -Uri "$opt/cache/dashboard" -Headers $headers
} { param($d) $d.code -eq 200 -and $null -ne $d.data }

Assert "DB-01/02/05 读写分离路由" {
    Invoke-RestMethod -Uri "$opt/db/routing" -Headers $headers
} {
    param($d)
    $db = $d.data
    $master = $db.master
    if ($d.code -ne 200 -or $db.slaveReads.Count -ne 4 -or
        [string]::IsNullOrWhiteSpace($master.host) -or [string]::IsNullOrWhiteSpace($master.schema) -or
        [int]$master.port -le 0) { return $false }

    # 三个容器使用相同的 schema 和端口，必须比较 @@hostname 才能区分节点。
    foreach ($read in @($db.transactionRead, $db.forUpdate)) {
        if ($read.host -ne $master.host -or $read.port -ne $master.port -or
            $read.schema -ne $master.schema) { return $false }
    }
    $replicas = @()
    foreach ($read in $db.slaveReads) {
        if ([string]::IsNullOrWhiteSpace($read.host) -or $read.host -eq $master.host -or
            $read.schema -ne $master.schema -or [int]$read.port -le 0) { return $false }
        $replicas += $read.host
    }
    Write-Host "DB master=$($master.host) replicas=$($replicas -join ',')"
    return (@($replicas | Sort-Object -Unique).Count -eq 2)
}

Assert "LB-01 对象存储上传并回读" {
    $file = Join-Path $tmp "regression-probe.txt"
    Set-Content -Path $file -Value ("QA-01 probe " + (Get-Date -Format "yyyyMMddHHmmss")) -Encoding ASCII
    $json = & $curl -sS -H "Authorization: Bearer $token" -F "file=@$file" "$ApiBase/common/upload"
    $obj = $json | ConvertFrom-Json
    $code = 0
    if ($obj.url -and ([uri]$obj.url).GetLeftPart([UriPartial]::Authority) -eq ([uri]$MinioUrl).GetLeftPart([UriPartial]::Authority)) {
        $code = (& $curl -sS -o (Join-Path $tmp "probe-download.txt") -w "%{http_code}" $obj.url)
    }
    [pscustomobject]@{ storage = $obj.storage; url = $obj.url; code = $code }
} { param($d) $d.storage -eq "minio" -and "$($d.code)" -eq "200" }

Assert "LB-02 Nginx 分流 ($algorithm)" {
    $ups = @()
    for ($i = 0; $i -lt 6; $i++) {
        $resp = Invoke-WebRequest -Uri "$FrontUrl/prod-api/mes/optimization/health" -UseBasicParsing
        $upstream = [string]$resp.Headers["X-Upstream"]
        if (-not $upstream -or $upstream -match ',') { throw "Nginx 未返回单一 X-Upstream 或发生重试" }
        $ups += $upstream
    }
    @($ups | Sort-Object -Unique).Count
} {
    param($d)
    if ($algorithm -eq "ip_hash") { return ($d -eq 1) }
    return ($d -ge 2)
}

Assert "UI-01 前端首页可访问" {
    $resp = Invoke-WebRequest -Uri "$FrontUrl/" -UseBasicParsing
    [pscustomobject]@{ code = $resp.StatusCode; body = $resp.Content }
} { param($d) $d.code -eq 200 -and $d.body -match 'id=app|id="app"' }

Assert "UI-05 大屏聚合接口" {
    Invoke-RestMethod -Uri "$opt/screen/summary" -Headers $headers
} { param($d) $d.code -eq 200 -and $null -ne $d.data.orderCount }

# ---------------- P1 ----------------
Assert "BASE-03 降级总闸可查" {
    Invoke-RestMethod -Uri "$opt/degrade" -Headers $headers
} { param($d) $d.code -eq 200 -and $null -ne $d.data }

Assert "API-01 OpenAPI 文档" {
    Invoke-RestMethod -Uri "$ApiBase/v3/api-docs"
} { param($d) (($d.paths.PSObject.Properties | Measure-Object).Count) -gt 100 }

Assert "SEC-01 未授权访问被拦截" {
    $resp = Invoke-WebRequest -Uri "$opt/metrics" -UseBasicParsing
    $resp.Content | ConvertFrom-Json
} { param($d) $d.code -eq 401 }

Assert "DB-03 从库延迟监控" {
    Invoke-RestMethod -Uri "$opt/db/replica" -Headers $headers
} { param($d) $d.code -eq 200 -and (($d.data.nodes.PSObject.Properties | Measure-Object).Count) -eq 2 }

Assert "DB-04 主从演练状态" {
    Invoke-RestMethod -Uri "$opt/db/failover/status" -Headers $headers
} { param($d) $d.code -eq 200 -and $d.data.master.up -eq $true }

Assert "LB-05 定时任务分布式锁" {
    Invoke-RestMethod -Uri "$opt/job/lock" -Headers $headers
} { param($d) $d.code -eq 200 }

Assert "MQ-01~04 消息配置与 Outbox" {
    $cfg = Invoke-RestMethod -Uri "$opt/mq/config" -Headers $headers
    $ob = Invoke-RestMethod -Uri "$opt/mq/outbox?limit=5" -Headers $headers
    $dlq = Invoke-RestMethod -Uri "$opt/mq/dlq" -Headers $headers
    [pscustomobject]@{ cfg = $cfg.code; enabled = $cfg.data.mqEnabled; outbox = $ob.code; dlq = $dlq.code }
} {
    param($d)
    $d.cfg -eq 200 -and $d.enabled -is [bool] -and $d.enabled -eq $mqEnabled -and $d.outbox -eq 200 -and $d.dlq -eq 200
}

Assert "COMP-02 SXSSF 小样本导出" {
    Invoke-RestMethod -Uri "$opt/export/sxssf/benchmark?rows=1000" -Headers $headers
} { param($d) $d.code -eq 200 -and $d.data.within30s -eq $true }

Assert "COMP-04 组件复用清单" {
    Invoke-RestMethod -Uri "$opt/component/demo" -Headers $headers
} { param($d) $d.code -eq 200 -and [int]$d.data.summary.total -eq 9 }

Assert "COMP-05 导入模板可下载" {
    $code = & $curl -sS -o (Join-Path $tmp "template.xlsx") -w "%{http_code}" -H "Authorization: Bearer $token" "$opt/import/template"
    $size = (Get-Item (Join-Path $tmp "template.xlsx")).Length
    [pscustomobject]@{ code = $code; size = $size }
} { param($d) "$($d.code)" -eq "200" -and $d.size -gt 1000 }

Assert "COMP-07 异步导出任务完成" {
    $sub = Invoke-RestMethod -Uri "$opt/export/async?rows=2000" -Method Post -Headers $headers
    $taskId = $sub.data.taskId
    $state = $null
    for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Milliseconds 800
        $state = Invoke-RestMethod -Uri "$opt/export/async/$taskId" -Headers $headers
        if ($state.data.fileReady -eq $true) { break }
    }
    [pscustomobject]@{ taskId = $taskId; status = $state.data.status; ready = $state.data.fileReady }
} { param($d) $d.ready -eq $true }

Assert "GRAPH-00/01/03 图谱状态与总览" {
    $st = Invoke-RestMethod -Uri "$opt/graph/status" -Headers $headers
    $ov = Invoke-RestMethod -Uri "$opt/graph/overview" -Headers $headers
    [pscustomobject]@{ status = $st.code; nodes = $ov.data.nodes.Count }
} { param($d) $d.status -eq 200 -and $d.nodes -gt 0 }

Assert "OPS-01 Prometheus 指标" {
    Invoke-WebRequest -Uri "$opt/metrics" -Headers $headers -UseBasicParsing
} { param($d) $d.StatusCode -eq 200 -and $d.Content -match "mes_jvm" }

Assert "OPS-02 慢 SQL TopN" {
    Invoke-RestMethod -Uri "$opt/monitor/slow-sql" -Headers $headers
} { param($d) $d.code -eq 200 }

Assert "OPS-03 日志检索" {
    Invoke-RestMethod -Uri "$opt/monitor/logs/search?limit=5" -Headers $headers
} { param($d) $d.code -eq 200 }

Assert "OPS-05 告警通道状态" {
    Invoke-RestMethod -Uri "$opt/alert/status" -Headers $headers
} { param($d) $d.code -eq 200 -and $null -ne $d.data.webhookConfigured }

Assert "DOC-02/DOC-04/OPS-04 交付文档齐全" {
    $files = "实训4-3/莫贵赐/DOC-02-主从故障演练报告-V1.0.md",
             "实训4-3/莫贵赐/DOC-04-组件复用清单-V1.0.md",
             "实训4-3/莫贵赐/OPS-04-瓶颈分析与优化报告-V1.0.md"
    ($files | Where-Object { -not (Test-Path (Join-Path $repoRoot $_)) }).Count
} { param($d) $d -eq 0 }

# ---------------- 汇总 ----------------
$total = $script:results.Count
$passed = ($script:results | Where-Object { $_.Pass }).Count
Write-Host ""
Write-Host ("回归结果：" + $passed + "/" + $total + " 通过，通过率 " + [math]::Round($passed * 100 / $total, 1) + "%") -ForegroundColor Cyan
$script:results | Where-Object { -not $_.Pass } | ForEach-Object {
    Write-Host ("  FAIL " + $_.Name + " " + $_.Detail) -ForegroundColor Red
}
if ($passed -ne $total) { exit 1 }
