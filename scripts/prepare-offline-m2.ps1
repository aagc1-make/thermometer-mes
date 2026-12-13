<#
.SYNOPSIS
    COMP-01 离线 Maven 仓库预置脚本：将仓库内附带的 Log4j2 2.17.2 构件同步到本机 Maven 仓库。
.DESCRIPTION
    将 backend/ktg-mes/offline-m2/ 下的 log4j-core / log4j-slf4j-impl / log4j-jul /
    log4j-layout-template-json (2.17.2) 及关联 POM 同步到目标 Maven 本地仓库（默认 ~/.m2/repository），
    以便在纯离线环境直接执行 mvn -o test / package。
.EXAMPLE
    .\scripts\prepare-offline-m2.ps1
    .\scripts\prepare-offline-m2.ps1 -M2Repo "D:\.m2\repo" -VerifyOffline
#>
param(
    [string]$M2Repo = (Join-Path $env:USERPROFILE ".m2\repository"),
    [switch]$VerifyOffline
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$SourceDir = Join-Path $RepoRoot "backend\ktg-mes\offline-m2"

if (-not (Test-Path $SourceDir)) {
    throw "未找到离线构件目录：$SourceDir"
}

New-Item -ItemType Directory -Force -Path $M2Repo | Out-Null

$files = Get-ChildItem -Path $SourceDir -Recurse -File
$copied = 0
foreach ($file in $files) {
    $rel = $file.FullName.Substring($SourceDir.Length).TrimStart('\', '/')
    $dest = Join-Path $M2Repo $rel
    $destParent = Split-Path -Parent $dest
    if (-not (Test-Path $destParent)) {
        New-Item -ItemType Directory -Force -Path $destParent | Out-Null
    }
    Copy-Item -Path $file.FullName -Destination $dest -Force
    $copied++
}

Write-Host "[offline-m2] 已同步 $copied 个 Log4j2 2.17.2 离线构件文件到：$M2Repo"

$required = @(
    "org\apache\logging\log4j\log4j-core\2.17.2\log4j-core-2.17.2.jar",
    "org\apache\logging\log4j\log4j-slf4j-impl\2.17.2\log4j-slf4j-impl-2.17.2.jar",
    "org\apache\logging\log4j\log4j-jul\2.17.2\log4j-jul-2.17.2.jar",
    "org\apache\logging\log4j\log4j-layout-template-json\2.17.2\log4j-layout-template-json-2.17.2.jar",
    "org\springframework\boot\spring-boot-starter-log4j2\2.5.12\spring-boot-starter-log4j2-2.5.12.jar"
)

foreach ($rel in $required) {
    $p = Join-Path $M2Repo $rel
    if (-not (Test-Path $p)) {
        throw "缺失关键离线构件：$p"
    }
}
Write-Host "[offline-m2] 校验通过：4 个 Log4j2 2.17.2 核心构件 + spring-boot-starter-log4j2 均已就绪。"

if ($VerifyOffline) {
    $pom = Join-Path $RepoRoot "backend\ktg-mes\pom.xml"
    Write-Host "[offline-m2] 执行离线编译校验：mvn -o test-compile ..."
    mvn -f $pom -o -B "-Dmaven.repo.local=$M2Repo" "-Dlombok.version=1.18.34" test-compile
    if ($LASTEXITCODE -ne 0) {
        throw "离线编译校验失败，退出码：$LASTEXITCODE"
    }
    Write-Host "[offline-m2] 离线编译校验通过。"
}
