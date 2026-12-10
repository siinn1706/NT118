param([switch]$SkipInstall, [switch]$CheckOnly, [string]$LogFile)

# Celery beat enqueues the periodic jobs in backend/app/tasks/__init__.py (reminders, medication pauses,
# account purge, blob cleanup). It runs as its own process because Celery refuses the embedded
# `worker -B` scheduler on Windows. Run exactly one beat, or every job is enqueued twice.
# The queue worker installs the shared backend virtual environment, so beat never installs and waits for it.

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$BackendDir = Join-Path $Root "backend"
$PythonExe = Join-Path $BackendDir ".venv\Scripts\python.exe"

function Test-CeleryInstalled {
    if (-not (Test-Path $PythonExe)) { return $false }
    & $PythonExe -c "import celery" 2>$null
    return $LASTEXITCODE -eq 0
}

if (-not $CheckOnly) {
    $deadline = (Get-Date).AddMinutes(15)
    while (-not (Test-CeleryInstalled)) {
        if ((Get-Date) -gt $deadline) {
            throw "[Queue Beat] Celery is not installed in $BackendDir\.venv. Start the queue worker first."
        }
        Write-Host "[Queue Beat] Waiting for the queue worker to install backend dependencies..." -ForegroundColor Yellow
        Start-Sleep -Seconds 10
    }
}

& (Join-Path $PSScriptRoot "start-python-service.ps1") `
    -ServiceName "Queue Beat" `
    -ServiceDir $BackendDir `
    -LogPrefix "queue-beat" `
    -StartCommand "celery -A app.tasks:celery_app beat --loglevel=info --schedule celerybeat-schedule" `
    -SkipInstall -CheckOnly:$CheckOnly -LogFile $LogFile
