# Lets a phone use KaryaAI without a cable, from anywhere. Starts the server if it is not running, gives it an address on the
# internet through a free Cloudflare tunnel, and shows a code to scan in the app.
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
    # Just after the install, this window does not know the program yet.
    $Cloudflared = @("${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe", "$env:ProgramFiles\cloudflared\cloudflared.exe") |
        Where-Object { Test-Path $_ } | Select-Object -First 1
    if (-not $Cloudflared) { Write-Host "First install cloudflared: winget install Cloudflare.cloudflared"; exit 1 }
}
$python = Join-Path $root ".venv\Scripts\python.exe"
if (-not (Test-Path $EnvFile) -or -not (Test-Path $python)) { Write-Host "KaryaAI is not set up yet. See steps 1 and 2 in the README."; exit 1 }

function Read-Token {
    $line = @(Get-Content $EnvFile -Encoding UTF8) -match '^\s*APP_TOKEN\s*=' | Select-Object -Last 1
    if ($line) { ($line -split '=', 2)[1].Trim().Trim('"', "'") } else { "" }
}
$token = Read-Token
if (-not $token) {
    # Without a password, the server refuses everyone outside this laptop. So make one.
    $text = [IO.File]::ReadAllText($EnvFile)
    $bytes = New-Object byte[] 16
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $new = "APP_TOKEN=" + (($bytes | ForEach-Object { $_.ToString("x2") }) -join "")
    if ($text -match '(?m)^[ \t]*APP_TOKEN[ \t]*=[^\r\n]*') { $text = $text -replace '(?m)^[ \t]*APP_TOKEN[ \t]*=[^\r\n]*', $new }
    else { $text = $text.TrimEnd() + "`r`n$new`r`n" }
    [IO.File]::WriteAllText($EnvFile, $text, (New-Object Text.UTF8Encoding $false))
    $token = Read-Token
    Write-Host "Made a password for the server and saved it in .env."
}
if ($token -notmatch '^[A-Za-z0-9_-]{16,128}$') {
    Write-Host "APP_TOKEN in .env must have at least 16 letters and numbers. Empty it, and this script makes a good one."
    exit 1
}

function Get-Status($url, $headers) {
    try { [int](Invoke-WebRequest "$url/v1/speech/none" -Headers $headers -UseBasicParsing -TimeoutSec 5).StatusCode }
    catch { if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 } }
}
$local = "http://127.0.0.1:$Port"
$password = @{ "X-Karya-Token" = $token }
$server = $null
$tunnel = $null
$log = Join-Path ([IO.Path]::GetTempPath()) "karya-tunnel-$PID.log"
$serverLog = Join-Path ([IO.Path]::GetTempPath()) "karya-server-$PID.log"
try {
    if ((Get-Status $local @{}) -eq 0) {
        Write-Host "Starting the server..."
        $server = Start-Process $python "-m uvicorn karya.api:app --app-dir server --port $Port" -WorkingDirectory $root -WindowStyle Hidden -RedirectStandardError $serverLog -PassThru
        for ($i = 0; $i -lt 40 -and (Get-Status $local @{}) -eq 0; $i++) {
            if ($server.HasExited) { Write-Host "The server did not start. Its log: $serverLog"; exit 1 }
            Start-Sleep -Milliseconds 500
        }
    }
    # A server that was running already may have been started before the password was set. Then the internet must not reach it.
    if ((Get-Status $local @{}) -ne 401 -or (Get-Status $local $password) -ne 404) {
        Write-Host "The server on port $Port does not ask for the password that is in .env. Close its window, then run this again."
        exit 1
    }

    Write-Host "Asking Cloudflare for an address..."
    $tunnel = Start-Process $Cloudflared "tunnel --no-autoupdate --url $local" -RedirectStandardError $log -WindowStyle Hidden -PassThru
    $address = $null
    for ($i = 0; $i -lt 60 -and -not $address -and -not $tunnel.HasExited; $i++) {
        Start-Sleep -Milliseconds 500
        $found = Select-String -Path $log -Pattern 'https://[a-z0-9-]+\.trycloudflare\.com' -ErrorAction SilentlyContinue |
            Where-Object { $_.Matches[0].Value -ne "https://api.trycloudflare.com" } | Select-Object -First 1
        if ($found) { $address = $found.Matches[0].Value }
    }
    if (-not $address) { Write-Host "Cloudflare gave no address. Its log: $log"; exit 1 }

    # A phone that asks too early is told that there is no such address, and remembers that for a while.
    # So ask Cloudflare itself until the name is known, and only then show it.
    $name = $address.Substring(8)
    for ($i = 0; $i -lt 45; $i++) {
        try {
            $known = Invoke-RestMethod "https://1.1.1.1/dns-query?name=$name&type=A" -Headers @{ accept = "application/dns-json" } -TimeoutSec 5
            if ($known -is [byte[]]) { $known = [Text.Encoding]::UTF8.GetString($known) | ConvertFrom-Json }
            if ($known.Answer) { break }
        } catch { }
        Start-Sleep -Seconds 1
    }
    $ready = $false
    for ($i = 0; $i -lt 15 -and -not $ready; $i++) {
        $ready = (Get-Status $address $password) -eq 404
        if (-not $ready) { Start-Sleep -Seconds 1 }
    }

    $env:APP_TOKEN = $token
    & $python (Join-Path $PSScriptRoot "qr.py") $address
    Write-Host ""
    Write-Host "In KaryaAI on the phone: Settings > Connect without a cable, and scan this code."
    Write-Host "Or type them in, under For testers:"
    Write-Host "  Address:  $address"
    Write-Host "  Password: $token"
    if (-not $ready) { Write-Host "This laptop could not open the address itself yet. Try it on the phone in a minute." }
    Write-Host ""
    Write-Host "Keep this window open and the laptop awake. Ctrl+C ends it."
    $tunnel.WaitForExit()
    Write-Host "The tunnel closed. Its log: $log"
} finally {
    foreach ($started in $tunnel, $server) { if ($started -and -not $started.HasExited) { taskkill /PID $started.Id /T /F | Out-Null } }
}
