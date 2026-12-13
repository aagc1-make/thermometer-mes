<#
.SYNOPSIS
    OPS-04/05 JFR 火焰图采集脚本（支持 Docker Sidecar 模式与本机 JDK 21 PID 模式）
.EXAMPLE
    # 1) 容器模式（默认）：启动 profiler sidecar 采集 backend 容器 30 秒 CPU JFR 并输出火焰图
    .\scripts\capture-jfr-flamegraph.ps1 -Mode docker -Duration 30 -Prefix mes-cpu

    # 2) 本机模式：对指定 Java PID 采集 JFR 并生成交互式火焰图 HTML 与热点 Markdown
    .\scripts\capture-jfr-flamegraph.ps1 -Mode local -TargetPid 12345 -Duration 15 -Prefix local-cpu
#>
param(
    [ValidateSet("docker", "local")]
    [string]$Mode = "docker",
    [int]$Duration = 30,
    [string]$Prefix = "mes-profile",
    [int]$TargetPid = 0
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$OutDir = Join-Path $RepoRoot "perf\jfr"
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

if ($Mode -eq "docker") {
    Write-Host "[JFR] 启动 Docker profiler sidecar（采集 ${Duration}s，输出到 perf/jfr/）..."
    Push-Location $RepoRoot
    try {
        docker compose --profile profiler build profiler
        docker compose --profile profiler run --rm profiler $Duration $Prefix
    } finally {
        Pop-Location
    }
    exit 0
}

# Local mode: 需要本机安装 JDK 17/21（含 jcmd 与 jdk.jfr.consumer）
$Jcmd = Get-Command jcmd -ErrorAction SilentlyContinue
$Java = Get-Command java -ErrorAction SilentlyContinue
if (-not $Jcmd -or -not $Java) {
    $Jdk21 = "C:\Program Files\Java\jdk-21\bin"
    if (Test-Path (Join-Path $Jdk21 "jcmd.exe")) {
        $Jcmd = Get-Item (Join-Path $Jdk21 "jcmd.exe")
        $Java = Get-Item (Join-Path $Jdk21 "java.exe")
    } else {
        throw "未找到 jcmd/java（需 JDK 17/21），请将 JDK bin 加入 PATH 或使用 -Mode docker。"
    }
}

if ($TargetPid -le 0) {
    $line = & $Jcmd.FullName | Select-String -Pattern "KtgMesApplication|ktg-admin\.jar|app\.jar" | Select-Object -First 1
    if (-not $line) {
        throw "未自动发现 MES Java 进程，请通过 -TargetPid 手动指定目标 PID。"
    }
    $TargetPid = [int]($line.ToString().Trim().Split()[0])
}

$Stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$Base = Join-Path $OutDir "${Prefix}-${Stamp}"
$JfrFile = "${Base}.jfr"

Write-Host "[JFR] 本地模式：对 PID=${TargetPid} 采集 ${Duration}s，输出 ${JfrFile}..."
& $Jcmd.FullName $TargetPid JFR.start "name=mes-jfr-${Stamp}" "settings=profile" "duration=${Duration}s" "filename=${JfrFile}"
Start-Sleep -Seconds ($Duration + 2)

if (-not (Test-Path $JfrFile) -or (Get-Item $JfrFile).Length -eq 0) {
    & $Jcmd.FullName $TargetPid JFR.dump "name=mes-jfr-${Stamp}" "filename=${JfrFile}" | Out-Null
}

$GenSrc = Join-Path $RepoRoot "docker\profiler\JfrFlameGraphGenerator.java"
& $Java.FullName $GenSrc $JfrFile $Base

Write-Host "[JFR] 采集与转换完成："
Write-Host "  - $JfrFile"
Write-Host "  - ${Base}.folded"
Write-Host "  - ${Base}-flamegraph.html"
Write-Host "  - ${Base}-hotspots.md"
