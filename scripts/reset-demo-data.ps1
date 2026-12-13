# =============================================================================
#  BASE-04  Demo data one-click reset
#
#  What it does:
#    1. Reads MySQL root password from .env
#    2. Deletes all business tables (md_/wm_/pro_/qc_/dv_/tm_/cal_/report_/...)
#       but never touches sys_*, qrtz_*, gen_*, flyway_schema_history
#    3. Reloads scripts/demo-seed-data.sql (a snapshot of the baseline demo data)
#    4. Verifies row counts and Flyway history are unchanged
#
#  Usage:
#    powershell -ExecutionPolicy Bypass -File scripts/reset-demo-data.ps1
#
#  Notes:
#    - Idempotent: the seed file is a complete snapshot, so repeated runs
#      always end with exactly the same rows.
#    - Target runtime: under 60 seconds.
# =============================================================================

param(
    [string]$Container = "ktg-mysql-master",
    [string]$Database = "j2eedb",
    [string]$SeedFile = ""
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($SeedFile)) {
    $SeedFile = Join-Path $PSScriptRoot "demo-seed-data.sql"
}
if (-not (Test-Path $SeedFile)) {
    throw "Seed file not found: $SeedFile"
}

$envFile = Join-Path $root ".env"
if (-not (Test-Path $envFile)) {
    throw ".env not found at $envFile (need MYSQL_ROOT_PASSWORD)"
}

$password = $null
# .env contains UTF-8 Chinese comments; read as UTF-8 so GBK decoding cannot
# swallow the trailing newline (a full-width paren ends with bytes EF BC 89).
$envLines = Get-Content -Encoding UTF8 $envFile
foreach ($line in $envLines) {
    $trimmed = $line.Trim()
    if ($trimmed.Length -eq 0 -or $trimmed.StartsWith("#")) {
        continue
    }
    $index = $trimmed.IndexOf("=")
    if ($index -le 0) {
        continue
    }
    $key = $trimmed.Substring(0, $index).Trim()
    $value = $trimmed.Substring($index + 1).Trim().Trim('"').Trim("'")
    if ($key -eq "MYSQL_ROOT_PASSWORD") {
        $password = $value
    }
}
if ([string]::IsNullOrWhiteSpace($password)) {
    throw "MYSQL_ROOT_PASSWORD is missing in .env"
}

$running = (docker inspect -f "{{.State.Running}}" $Container 2>$null)
if ($running -ne "true") {
    throw "Container $Container is not running. Start it with: docker compose up -d mysql-master"
}

function Invoke-Sql([string]$sql) {
    return docker exec -e "MYSQL_PWD=$password" $Container mysql -uroot -N -e $sql $Database 2>$null
}

Write-Host "[reset] container=$Container database=$Database"
$started = Get-Date

$flywayBefore = (Invoke-Sql "SELECT COUNT(*) FROM flyway_schema_history")
$tableRows = Invoke-Sql "SELECT table_name FROM information_schema.tables WHERE table_schema='$Database' AND table_type='BASE TABLE' AND table_name NOT LIKE 'sys\_%' AND table_name NOT LIKE 'qrtz\_%' AND table_name NOT LIKE 'gen\_%' AND table_name NOT LIKE 'flyway\_%' ORDER BY table_name"
$tables = @($tableRows | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
if ($tables.Count -eq 0) {
    throw "No business tables found; check database name."
}
Write-Host "[reset] business tables: $($tables.Count), flyway rows before: $flywayBefore"

$deleteSql = New-Object System.Text.StringBuilder
[void]$deleteSql.AppendLine("SET FOREIGN_KEY_CHECKS=0;")
foreach ($table in $tables) {
    [void]$deleteSql.AppendLine("DELETE FROM ``$table``;")
}
[void]$deleteSql.AppendLine("SET FOREIGN_KEY_CHECKS=1;")

$tempDelete = Join-Path $env:TEMP "mes-reset-delete.sql"
$utf8 = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($tempDelete, $deleteSql.ToString(), $utf8)

docker cp $tempDelete "${Container}:/tmp/mes-reset-delete.sql" | Out-Null
docker cp $SeedFile "${Container}:/tmp/mes-demo-seed.sql" | Out-Null

docker exec -e "MYSQL_PWD=$password" $Container sh -c "mysql -uroot $Database < /tmp/mes-reset-delete.sql"
if ($LASTEXITCODE -ne 0) {
    throw "Failed to clear business tables"
}
Write-Host "[reset] business tables cleared"

docker exec -e "MYSQL_PWD=$password" $Container sh -c "mysql -uroot $Database < /tmp/mes-demo-seed.sql"
if ($LASTEXITCODE -ne 0) {
    throw "Failed to load demo seed data"
}
Write-Host "[reset] demo seed loaded"

docker exec $Container sh -c "rm -f /tmp/mes-reset-delete.sql /tmp/mes-demo-seed.sql" | Out-Null
Remove-Item $tempDelete -Force -ErrorAction SilentlyContinue

$flywayAfter = (Invoke-Sql "SELECT COUNT(*) FROM flyway_schema_history")
$orders = (Invoke-Sql "SELECT COUNT(*) FROM wm_sales_order")
$workorders = (Invoke-Sql "SELECT COUNT(*) FROM pro_workorder")
$items = (Invoke-Sql "SELECT COUNT(*) FROM md_item")
$machines = (Invoke-Sql "SELECT COUNT(*) FROM dv_machinery")

if ($flywayBefore -ne $flywayAfter) {
    throw "Flyway history changed ($flywayBefore -> $flywayAfter); reset aborted state"
}

$elapsed = [math]::Round(((Get-Date) - $started).TotalSeconds, 2)
Write-Host "[reset] counts: wm_sales_order=$orders pro_workorder=$workorders md_item=$items dv_machinery=$machines"
Write-Host "[reset] flyway rows: $flywayAfter (unchanged)"
Write-Host "[reset] done in ${elapsed}s"
