# 离线执行 regression-core.ps1 中的校验块。无需登录、Docker 或 Pester。
$ErrorActionPreference = "Stop"
$errors = $null
$path = (Resolve-Path "$PSScriptRoot/../regression-core.ps1").Path
$ast = [System.Management.Automation.Language.Parser]::ParseFile($path, [ref]$null, [ref]$errors)
if ($errors.Count) { throw ($errors -join [Environment]::NewLine) }
function Get-Check($id) {
    $command = $ast.Find({
        param($node)
        $node -is [System.Management.Automation.Language.CommandAst] -and
            $node.GetCommandName() -eq "Assert" -and $node.CommandElements[1].Value.StartsWith($id)
    }, $true)
    if (-not $command) { throw "找不到回归项 $id" }
    return $command.CommandElements[3].ScriptBlock.GetScriptBlock()
}
function Expect($name, $actual, $expected) {
    if ($actual -isnot [bool] -or $actual -ne $expected) { throw "$name 期望 $expected，实际 $actual" }
    Write-Host "PASS $name"
}
function New-Node($nodeName) { return @{ host = $nodeName; schema = "j2eedb"; port = 3306 } }

$route = Get-Check DB-01
$db = @{
    master = New-Node master
    transactionRead = New-Node master
    forUpdate = New-Node master
    slaveReads = @((New-Node s1), (New-Node s2), (New-Node s1), (New-Node s2))
}
$response = @{ code = 200; data = $db }
Expect "一主两从" (& $route $response) $true
$db.transactionRead.host = "s1"
Expect "事务读从库" (& $route $response) $false
$db.transactionRead.host = "master"
$db.forUpdate.host = "s2"
Expect "锁查询落从库" (& $route $response) $false
$db.forUpdate.host = "master"
$db.slaveReads[0].host = "master"
Expect "从库读回退主库" (& $route $response) $false
$db.slaveReads[0].host = "s2"
$db.slaveReads[2].host = "s2"
Expect "只命中一台从库" (& $route $response) $false
Expect "缺失节点字段" (& $route @{code=200; data=@{slaveReads=@(1,2,3,4)}}) $false

$health = Get-Check BASE-06
$mqEnabled = $true
$components = @("mysql-master", "mysql-slave", "redis", "memcached", "rabbitmq", "neo4j") |
    ForEach-Object { [pscustomobject]@{ name = $_; status = "UP" } }
$response = @{code = 200; data = @{ components = $components }}
Expect "组件可用" (& $health $response) $true
$components[4].status = "SKIP"
Expect "已启用 MQ 时不允许跳过" (& $health $response) $false
$mqEnabled = $false
Expect "关闭 MQ" (& $health $response) $true
$components[4].status = "UP"
Expect "关闭 MQ 时不允许仍为 UP" (& $health $response) $false
$components[4].status = "SKIP"
$components[0].status = $components[1].status = "DOWN"
Expect "可用组件少于四个" (& $health $response) $false

$config = Get-Check MQ-01
$mq = @{cfg=200; enabled=$false; outbox=200; dlq=200}
Expect "MQ 关闭且配置相符" (& $config $mq) $true
$mq.enabled = $true
Expect "MQ 实际开关与预期不同" (& $config $mq) $false
$mqEnabled = $true
Expect "MQ 开启且配置相符" (& $config $mq) $true

$lb = Get-Check LB-02
foreach ($algorithm in @("round_robin", "least_conn", "ip_hash")) {
    Expect "$algorithm 单一节点" (& $lb 1) ($algorithm -eq "ip_hash")
    Expect "$algorithm 多个节点" (& $lb 3) ($algorithm -ne "ip_hash")
}
