# Serves the production stack through the named Cloudflare tunnel until this window is closed.
param(
    [string]$ApiUrl = "https://api.healthos.io.vn",
    [string]$WebUrl = "https://healthos.io.vn",
    [int]$LlmProxyPort = 20128,
    [switch]$Build,
    [switch]$CheckOnly,
    [string]$LogFile
)

$ErrorActionPreference = "Stop"

Import-Module (Join-Path $PSScriptRoot "healthos-common.psm1") -Force

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$ComposeFile = Join-Path $RepoRoot "infra\docker\docker-compose.prod.yml"
$ComposeEnvFile = Join-Path $RepoRoot "infra\docker\.env.prod"

function Test-HttpOk {
    param([string]$Url)
    try {
        return (Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 10).StatusCode -eq 200
    }
    catch {
        return $false
    }
}

function Wait-Until {
    param([scriptblock]$Condition, [string]$What, [int]$TimeoutSeconds)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while (-not (& $Condition)) {
        if ((Get-Date) -gt $deadline) { throw "[Prod] $What is not ready after $TimeoutSeconds s." }
        Start-Sleep -Seconds 3
    }
    Write-Host "[Prod] $What is ready." -ForegroundColor Green
}

function Test-DockerRunning {
    # Windows PowerShell turns redirected stderr into a terminating error under "Stop".
    $ErrorActionPreference = "SilentlyContinue"
    docker info *> $null
    return $LASTEXITCODE -eq 0
}

function Test-LlmProxyListening {
    return [bool](Get-NetTCPConnection -LocalPort $LlmProxyPort -State Listen -ErrorAction SilentlyContinue)
}

function Start-LlmProxy {
    if (Test-LlmProxyListening) {
        Write-Host "[Prod] LLM proxy is listening on port $LlmProxyPort." -ForegroundColor Green
        return
    }
    $shim = Get-Command "9router.cmd" -ErrorAction SilentlyContinue
    $cli = if ($shim) { Join-Path (Split-Path $shim.Source) "node_modules\9router\cli.js" }
    if (-not $cli -or -not (Test-Path $cli)) {
        Write-Warning "[Prod] Nothing listens on port $LlmProxyPort and 9router is not installed: AI chat will not answer."
        return
    }
    Start-Process -FilePath "node.exe" -ArgumentList "`"$cli`"", "--tray", "--skip-update" -WindowStyle Hidden
    try {
        Wait-Until { Test-LlmProxyListening } "LLM proxy" 60
    }
    catch {
        Write-Warning "$($_.Exception.Message) AI chat will not answer."
    }
}

function Show-PublicStatus {
    $ok = $true
    foreach ($url in "$ApiUrl/health/ready", "$WebUrl/vi") {
        if (Test-HttpOk $url) {
            Write-Host "[Prod] OK    $url" -ForegroundColor Green
        }
        else {
            Write-Host "[Prod] DOWN  $url" -ForegroundColor Red
            $ok = $false
        }
    }
    return $ok
}

Start-HealthOSTranscript -LogFilePath (Resolve-LogFilePath -RepoRoot $RepoRoot -DefaultName "prod" -RequestedPath $LogFile)

if ($CheckOnly) {
    if (-not (Test-LlmProxyListening)) { Write-Warning "[Prod] LLM proxy is not listening on port $LlmProxyPort." }
    if (Show-PublicStatus) { exit 0 } else { exit 1 }
}

foreach ($command in "docker", "cloudflared") {
    if (-not (Test-CommandAvailable $command)) { throw "[Prod] $command was not found on PATH." }
}
if (-not (Test-Path $ComposeEnvFile)) {
    throw "[Prod] Missing $ComposeEnvFile. Run: node infra/scripts/render-env.mjs --target prod"
}

if (-not (Test-DockerRunning)) {
    Write-Host "[Prod] Starting Docker Desktop..." -ForegroundColor Cyan
    Start-Process -FilePath (Join-Path $env:ProgramFiles "Docker\Docker\Docker Desktop.exe")
    Wait-Until { Test-DockerRunning } "Docker" 300
}

Start-LlmProxy

# Emergency QR and NFC links must open the web app this tunnel serves; Compose prefers this over .env.prod.
$env:APP_URL = $WebUrl
$composeArgs = Get-ComposeArgs -ComposeFile $ComposeFile -ComposeEnvFile $ComposeEnvFile
$upArgs = if ($Build) { "up", "-d", "--build" } else { "up", "-d" }
docker compose @composeArgs @upArgs
if ($LASTEXITCODE -ne 0) { throw "[Prod] docker compose failed." }
Wait-Until { Test-HttpOk "http://127.0.0.1:8000/health/ready" } "Core API" 300
Wait-Until { Test-HttpOk "http://127.0.0.1:3000/vi" } "Web app" 300

while ($true) {
    Write-Host "[Prod] Opening the tunnel..." -ForegroundColor Cyan
    $tunnel = Start-Process -FilePath "cloudflared" -ArgumentList "tunnel", "run" -NoNewWindow -PassThru
    try {
        Start-Sleep -Seconds 8
        $null = Show-PublicStatus
        Write-Host "[Prod] Keep this window open. Closing it stops the tunnel." -ForegroundColor Yellow
        $tunnel.WaitForExit()
    }
    finally {
        if (-not $tunnel.HasExited) { $tunnel.Kill() }
    }
    Write-Warning "[Prod] The tunnel stopped. Restarting in 5 s."
    Start-Sleep -Seconds 5
}
