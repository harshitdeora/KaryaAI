# Lets a phone reach the server on this laptop without a cable, through a Cloudflare quick tunnel.
#
#   winget install Cloudflare.cloudflared      (once)
#   server\share.ps1
#
# While this runs, anyone who has both the address and the password can use the server and its Sarvam credits.
# The address is new every time. Ctrl+C closes it.
param([int]$Port = 8000, [string]$Cloudflared = "cloudflared", [string]$EnvFile = "")
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
if (-not $EnvFile) { $EnvFile = Join-Path $root ".env" }

if (-not (Get-Command $Cloudflared -ErrorAction SilentlyContinue)) {
    Write-Host "First install cloudflared: winget install Cloudflare.cloudflared, then open a new PowerShell window."
    exit 1
}
if (-not (Test-Path $EnvFile)) { Write-Host "There is no .env yet. See step 2 in the README."; exit 1 }

$line = @(Get-Content $EnvFile) -match '^\s*APP_TOKEN\s*=' | Select-Object -Last 1
$token = if ($line) { ($line -split '=', 2)[1].Trim().Trim('"', "'") } else { "" }
if ($token.Length -lt 16) {
    Write-Host "Put a password of at least 16 letters and numbers after APP_TOKEN= in .env, then restart the server. For example this new one:"
    Write-Host ("  " + [guid]::NewGuid().ToString("N"))
    exit 1
}

# The server that is running may have been started before the password was set. Then the internet must not reach it.
function Get-Status($headers) {
    try { [int](Invoke-WebRequest "http://127.0.0.1:$Port/v1/speech/none" -Headers $headers -UseBasicParsing -TimeoutSec 5).StatusCode }
    catch { if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 } }
}
$without = Get-Status @{}
if ($without -eq 0) { Write-Host "The server is not running on port $Port. Start it first, in another window. See step 2 in the README."; exit 1 }
if ($without -ne 401 -or (Get-Status @{ "X-Karya-Token" = $token }) -ne 404) {
    Write-Host "The server on port $Port does not ask for the password that is in .env. Restart it, then try again."
    exit 1
}

$log = Join-Path ([IO.Path]::GetTempPath()) "karya-tunnel-$PID.log"
$tunnel = Start-Process $Cloudflared "tunnel --url http://127.0.0.1:$Port" -RedirectStandardError $log -NoNewWindow -PassThru
try {
    $address = $null
    for ($i = 0; $i -lt 60 -and -not $address -and -not $tunnel.HasExited; $i++) {
        Start-Sleep -Milliseconds 500
        $found = Select-String -Path $log -Pattern 'https://[a-z0-9-]+\.trycloudflare\.com' -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($found) { $address = $found.Matches[0].Value }
    }
    if (-not $address) { Write-Host "Cloudflare gave no address. Its log: $log"; exit 1 }
    Write-Host ""
    Write-Host "In KaryaAI on the phone, open Settings > For testers and enter:"
    Write-Host "  Address:  $address"
    Write-Host "  Password: $token"
    Write-Host ""
    Write-Host "Keep this window open. Ctrl+C closes the address."
    $tunnel.WaitForExit()
} finally {
    if (-not $tunnel.HasExited) { Stop-Process -Id $tunnel.Id }
}
