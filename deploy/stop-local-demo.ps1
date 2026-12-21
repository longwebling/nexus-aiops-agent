$root = Split-Path -Parent $PSScriptRoot
$pidFile = Join-Path $root "runtime-data\demo-pids.json"

if (-not (Test-Path $pidFile)) {
    Write-Host "No running demo PID file found at $pidFile"
    exit 0
}

$items = Get-Content $pidFile -Raw | ConvertFrom-Json
foreach ($item in $items) {
    $p = Get-Process -Id $item.Pid -ErrorAction SilentlyContinue
    if ($null -ne $p) {
        Stop-Process -Id $item.Pid -Force -ErrorAction SilentlyContinue
        Write-Host "[STOPPED] $($item.Name) PID=$($item.Pid)"
    } else {
        Write-Host "[ALREADY EXITED] $($item.Name) PID=$($item.Pid)"
    }
}
Remove-Item -Path $pidFile -Force -ErrorAction SilentlyContinue
Write-Host "All Nexus AIOps Agent local demo processes stopped."
