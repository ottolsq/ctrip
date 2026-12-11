# Local dev middleware (MySQL / Redis / RabbitMQ) container helper.
#
# Runs docker compose inside WSL2 from a Windows shell, so you do not have to
# type "wsl -d <distro> --cd /mnt/c/... -- docker compose ..." every time.
# Prereq: Docker Engine in WSL (see INSTALL.md) and .env at the repo root (copy .env.example).
#
# Usage:
#   .\middleware.ps1 up          start and show status
#   .\middleware.ps1 status      containers + port reachability + WSL liveness
#   .\middleware.ps1 logs mysql  follow logs of one service
#   .\middleware.ps1 down        stop, keep data volumes
#   .\middleware.ps1 reset       stop and delete data volumes (rebuild DB only)
#
# Note: keep this file ASCII-only. PowerShell 5.1 reads .ps1 as ANSI unless the
# file has a UTF-8 BOM, so non-ASCII text here breaks parsing after edits.

[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [ValidateSet('up', 'down', 'ps', 'logs', 'restart', 'reset', 'status')]
    [string]$Action = 'status',

    [Parameter(Position = 1)]
    [string]$Service,

    [string]$Distro = 'Ubuntu-24.04'
)

$ErrorActionPreference = 'Stop'

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$windowsPath = (Resolve-Path -LiteralPath $scriptDir).Path
if ($windowsPath -notmatch '^([A-Za-z]):\\(.*)$') {
    throw "Only Windows drive paths are supported, got: $windowsPath"
}
$linuxPath = "/mnt/$($Matches[1].ToLower())/$($Matches[2] -replace '\\', '/')"

# Env file: prefer <repo>/.env (shared with the backend), fall back to deploy/.env.
$repoRoot = Split-Path -Parent $windowsPath
$envFile = Join-Path $repoRoot '.env'
if (-not (Test-Path -LiteralPath $envFile)) {
    $legacyEnvFile = Join-Path $windowsPath '.env'
    if (Test-Path -LiteralPath $legacyEnvFile) {
        $envFile = $legacyEnvFile
        Write-Host "Note: using legacy $envFile; prefer moving it to $repoRoot\.env"
    }
}

if ($envFile -notmatch '^([A-Za-z]):\\(.*)$') {
    throw "Only Windows drive paths are supported, got: $envFile"
}
$linuxEnvFile = "/mnt/$($Matches[1].ToLower())/$($Matches[2] -replace '\\', '/')"

function Invoke-Compose {
    param([string[]]$ComposeArgs)
    $wslArgs = @('-d', $Distro, '--cd', $linuxPath, '--', 'docker', 'compose', '-f', 'docker-compose.dev.yml', '--env-file', $linuxEnvFile) + $ComposeArgs
    & wsl.exe @wslArgs
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose $($ComposeArgs -join ' ') failed (exit $LASTEXITCODE)"
    }
}

function Test-Ports {
    foreach ($port in 3306, 6379, 5672, 15672) {
        $ok = Test-NetConnection -ComputerName 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue
        "{0,-6} {1}" -f $port, $(if ($ok) { 'reachable' } else { 'unreachable' })
    }
}

switch ($Action) {
    'up' {
        if (-not (Test-Path -LiteralPath $envFile)) {
            throw "Missing $envFile. Copy .env.example at the repo root and set MYSQL_ROOT_PASSWORD first."
        }
        Invoke-Compose @('up', '-d')
        Invoke-Compose @('ps')
    }
    'down' { Invoke-Compose @('down') }
    'reset' { Invoke-Compose @('down', '-v') }
    'ps' { Invoke-Compose @('ps') }
    'restart' {
        if ($Service) { Invoke-Compose @('restart', $Service) } else { Invoke-Compose @('restart') }
    }
    'logs' {
        if ($Service) { Invoke-Compose @('logs', '-f', '--tail', '100', $Service) } else { Invoke-Compose @('logs', '-f', '--tail', '100') }
    }
    'status' {
        Invoke-Compose @('ps')
        '--- Windows-side ports ---'
        Test-Ports
        '--- WSL liveness ---'
        $probe = (wsl.exe -d $Distro -- echo alive 2>$null) -join ''
        if ($probe.Trim() -eq 'alive') {
            "WSL is up. If it idles out, host ports stop working; keep it alive with: wsl -d $Distro -- sleep infinity"
        } else {
            "WSL probe failed. Ports above may be unreachable until WSL starts."
        }
    }
}
