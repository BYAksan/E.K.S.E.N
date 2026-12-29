$ErrorActionPreference = "Stop"

$AgentRoot = Split-Path -Parent $PSScriptRoot
$VenvDir = Join-Path $AgentRoot ".venv"
$PythonExe = Join-Path $VenvDir "Scripts\python.exe"
$PythonWExe = Join-Path $VenvDir "Scripts\pythonw.exe"
$TaskName = "VisionMediaAgent"
$ConfigFile = Join-Path $env:APPDATA "vision-media-agent\config.json"

Write-Host "Installing E.K.S.E.N Media Agent in $AgentRoot..."

if (Get-Command uv -ErrorAction SilentlyContinue) {
    if (-not (Test-Path $PythonExe)) {
        & uv venv $VenvDir --python python
    }
    & uv pip install --python $PythonExe -e $AgentRoot
} else {
    if (-not (Test-Path $PythonExe)) {
        & python -m venv $VenvDir
    }
    & $PythonExe -m pip install --upgrade pip
    & $PythonExe -m pip install -e $AgentRoot
}

if (-not (Test-Path $PythonWExe)) {
    throw "pythonw.exe was not found at $PythonWExe"
}

$Action = New-ScheduledTaskAction `
    -Execute $PythonWExe `
    -Argument "-m vision_media_agent.cli run" `
    -WorkingDirectory $AgentRoot

$Trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME

$Settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -RestartCount 3 `
    -RestartInterval (New-TimeSpan -Minutes 1) `
    -ExecutionTimeLimit (New-TimeSpan -Days 0) `
    -Hidden

Register-ScheduledTask `
    -TaskName $TaskName `
    -Action $Action `
    -Trigger $Trigger `
    -Settings $Settings `
    -Description "Headless E.K.S.E.N PC Media Agent (SMTC -> E.K.S.E.N Kiosk)" `
    -Force | Out-Null

Write-Host "Registered windowless Scheduled Task '$TaskName' ($PythonWExe -m vision_media_agent.cli run)."

if (Test-Path $ConfigFile) {
    Start-ScheduledTask -TaskName $TaskName
    Write-Host "Started '$TaskName' using existing config at $ConfigFile."
} else {
    Write-Host ""
    Write-Host "Next step (one-time pairing):"
    Write-Host "  $VenvDir\Scripts\vision-media-agent.exe pair --pin <6_DIGIT_PIN>"
    Write-Host "Then start the background task:"
    Write-Host "  Start-ScheduledTask -TaskName $TaskName"
}
