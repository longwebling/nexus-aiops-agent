param(
    [ValidateSet("gateway", "standalone")]
    [string]$Profile = "gateway",
    [string]$GatewayApiKey = "sk-aegis-dev-123456",
    [switch]$EnableTargetLiveGatewayCall
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$runtimeDir = Join-Path $root "runtime-data"
$logDir = Join-Path $runtimeDir "demo-logs"
$pidFile = Join-Path $runtimeDir "demo-pids.json"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Wait-Health($name, $url, $timeoutSec) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        $code = & curl.exe -s -o NUL -w "%{http_code}" $url
        if ($code -eq "200") {
            Write-Host "[READY] $name -> $url"
            return
        }
        Start-Sleep -Seconds 2
    }
    throw "Service $name did not become healthy at $url within ${timeoutSec}s"
}

if ($Profile -eq "gateway") {
    $gwCode = & curl.exe -s -o NUL -w "%{http_code}" "http://localhost:8080/actuator/health"
    if ($gwCode -ne "200") {
        throw "aegis-llm-gateway is not reachable on http://localhost:8080 (HTTP=$gwCode). Start Project 1 first or run with -Profile standalone."
    }
    Write-Host "[OK] Project 1 aegis-llm-gateway is UP on http://localhost:8080"
}

$liveFlag = if ($EnableTargetLiveGatewayCall) { "true" } else { "false" }

$services = @(
    @{ Name = "target-demo-service"; Jar = "target-demo-service\target\target-demo-service-0.1.0-SNAPSHOT.jar"; Jvm = @("-Xms128m", "-Xmx256m"); Args = @("--nexus.target.gateway.api-key=$GatewayApiKey", "--nexus.target.gateway.live-call-enabled=$liveFlag"); Health = "http://localhost:8082/actuator/health" },
    @{ Name = "mcp-log-server";      Jar = "mcp-servers\mcp-log-server\target\mcp-log-server-0.1.0-SNAPSHOT.jar"; Jvm = @("-Xms64m", "-Xmx192m"); Args = @(); Health = "http://localhost:8091/actuator/health" },
    @{ Name = "mcp-mysql-server";    Jar = "mcp-servers\mcp-mysql-server\target\mcp-mysql-server-0.1.0-SNAPSHOT.jar"; Jvm = @("-Xms64m", "-Xmx192m"); Args = @(); Health = "http://localhost:8092/actuator/health" },
    @{ Name = "mcp-git-server";      Jar = "mcp-servers\mcp-git-server\target\mcp-git-server-0.1.0-SNAPSHOT.jar"; Jvm = @("-Xms64m", "-Xmx192m"); Args = @(); Health = "http://localhost:8093/actuator/health" },
    @{ Name = "mcp-metrics-server";  Jar = "mcp-servers\mcp-metrics-server\target\mcp-metrics-server-0.1.0-SNAPSHOT.jar"; Jvm = @("-Xms64m", "-Xmx192m"); Args = @(); Health = "http://localhost:8094/actuator/health" },
    @{ Name = "mcp-ops-server";      Jar = "mcp-servers\mcp-ops-server\target\mcp-ops-server-0.1.0-SNAPSHOT.jar"; Jvm = @("-Xms64m", "-Xmx192m"); Args = @(); Health = "http://localhost:8095/actuator/health" }
)

$started = @()
foreach ($svc in $services) {
    $jarPath = Join-Path $root $svc.Jar
    if (-not (Test-Path $jarPath)) {
        throw "Missing JAR: $jarPath. Run 'mvn clean package -DskipTests' first."
    }
    $outLog = Join-Path $logDir "$($svc.Name).out.log"
    $errLog = Join-Path $logDir "$($svc.Name).err.log"
    $argList = $svc.Jvm + @("-jar", $jarPath) + $svc.Args
    $p = Start-Process -FilePath "java" -ArgumentList $argList -WorkingDirectory $root -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
    $started += @{ Name = $svc.Name; Pid = $p.Id; Health = $svc.Health }
    Write-Host "[STARTED] $($svc.Name) PID=$($p.Id)"
}

foreach ($svc in $services) {
    Wait-Health $svc.Name $svc.Health 60
}

$apiJar = Join-Path $root "agent-api\target\agent-api-0.1.0-SNAPSHOT.jar"
$apiArgs = @("-Xms128m", "-Xmx384m", "-jar", $apiJar, "--spring.profiles.active=$Profile")
if ($Profile -eq "gateway") {
    $apiArgs += "--nexus.llm.api-key=$GatewayApiKey"
}
$apiProc = Start-Process -FilePath "java" -ArgumentList $apiArgs -WorkingDirectory $root `
    -RedirectStandardOutput (Join-Path $logDir "agent-api.out.log") `
    -RedirectStandardError (Join-Path $logDir "agent-api.err.log") `
    -PassThru -WindowStyle Hidden
$started += @{ Name = "agent-api"; Pid = $apiProc.Id; Health = "http://localhost:8081/actuator/health" }
Write-Host "[STARTED] agent-api ($Profile) PID=$($apiProc.Id)"
Wait-Health "agent-api" "http://localhost:8081/actuator/health" 60

$started | ConvertTo-Json -Depth 3 | Set-Content -Path $pidFile -Encoding UTF8

Write-Host "`n============================================================"
Write-Host " Nexus AIOps Agent local demo cluster is READY ($Profile)"
Write-Host " - agent-api:           http://localhost:8081"
Write-Host " - target-demo-service: http://localhost:8082"
Write-Host " - aegis-llm-gateway:   http://localhost:8080 (Console: http://localhost:5173)"
Write-Host " - Start frontend:      cd agent-web ; npm run dev (http://localhost:5174)"
Write-Host " - Stop backend:        .\deploy\stop-local-demo.ps1"
Write-Host "============================================================"
