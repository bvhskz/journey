param(
  [ValidateSet("cloudflared", "openhole")]
  [string]$Tunnel = "cloudflared",
  [int]$BackendPort = 8080,
  [string]$Repo = "bvhskz/journey",
  [string]$PagesUrl = "https://bvhskz.github.io/journey/",
  [string]$Subdomain = "",
  [switch]$NoPagesUpdate
)

$ErrorActionPreference = "Stop"

function Test-Backend {
  try {
    $resp = Invoke-RestMethod -Uri "http://localhost:$BackendPort/api/health" -TimeoutSec 3
    return ($resp.status -eq 0 -and $resp.data.status -eq "UP")
  } catch {
    return $false
  }
}

$cmd = Get-Command $Tunnel -ErrorAction SilentlyContinue
if (-not $cmd) {
  Write-Host "$Tunnel not found in PATH. Install it first." -ForegroundColor Red
  if ($Tunnel -eq "openhole") {
    Write-Host "  irm https://openhole.dev/install.ps1 | iex"
    Write-Host "  (use OpenHole >= 0.1.2; latest is recommended)"
  } else {
    Write-Host "  https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/"
  }
  exit 1
}

if (-not (Test-Backend)) {
  Write-Host "Backend is not UP on http://localhost:$BackendPort" -ForegroundColor Red
  Write-Host "Start it first with CORS_ALLOWED_ORIGINS including https://bvhskz.github.io:"
  Write-Host '  $env:CORS_ALLOWED_ORIGINS = "https://bvhskz.github.io,http://localhost:5173"'
  Write-Host '  $env:INVITE_CODE = "<demo-invite-code>"'
  Write-Host "  mvn -s .mvn/settings.xml -f backend/pom.xml spring-boot:run"
  exit 1
}

$stamp = Get-Date -Format "yyyyMMddHHmmss"
$outLog = Join-Path $env:TEMP "journey-$Tunnel-$stamp.out.log"
$errLog = Join-Path $env:TEMP "journey-$Tunnel-$stamp.err.log"

if ($Tunnel -eq "cloudflared") {
  $tunnelArgs = @("tunnel", "--url", "http://localhost:$BackendPort")
  $urlPattern = 'https://[a-z0-9-]+\.trycloudflare\.com'
} else {
  $tunnelArgs = @("$BackendPort", "--host", "127.0.0.1")
  if ($Subdomain) {
    $tunnelArgs += @("--subdomain", $Subdomain)
  }
  $urlPattern = 'https://[a-z0-9-]+\.ophl\.link'
  if ($Subdomain) {
    $urlPattern = 'https://' + [regex]::Escape($Subdomain) + '\.[a-z0-9.-]+'
  }
}

Write-Host "Starting $Tunnel tunnel -> http://localhost:$BackendPort ..."
$proc = Start-Process -FilePath $cmd.Source `
  -ArgumentList $tunnelArgs `
  -PassThru -WindowStyle Hidden `
  -RedirectStandardOutput $outLog -RedirectStandardError $errLog

$tunnelUrl = $null
try {
  for ($i = 0; $i -lt 40; $i++) {
    Start-Sleep -Milliseconds 500
    foreach ($log in @($errLog, $outLog)) {
      if (Test-Path $log) {
        $match = Select-String -Path $log -Pattern $urlPattern -AllMatches |
          Select-Object -First 1
        if ($match) {
          $tunnelUrl = $match.Matches[0].Value
          break
        }
      }
    }
    if ($tunnelUrl) { break }
    if ($proc.HasExited) {
      Write-Host "$Tunnel exited unexpectedly. Logs:" -ForegroundColor Red
      if (Test-Path $errLog) { Get-Content $errLog -Tail 30 }
      if (Test-Path $outLog) { Get-Content $outLog -Tail 30 }
      exit 1
    }
  }
  if (-not $tunnelUrl) {
    throw "Failed to obtain tunnel URL within 20 seconds. Check $errLog and $outLog"
  }

  Write-Host "Tunnel URL: $tunnelUrl" -ForegroundColor Green
  try {
    $health = Invoke-RestMethod -Uri "$tunnelUrl/api/health" -TimeoutSec 12
    if ($health.status -eq 0 -and $health.data.status -eq "UP") {
      Write-Host "Tunnel health check OK."
    } else {
      Write-Warning "Tunnel health check returned status=$($health.status)"
    }
  } catch {
    Write-Warning "Tunnel health check failed: $_"
  }

  if (-not $NoPagesUpdate) {
    if (-not (Get-Command gh -ErrorAction SilentlyContinue)) {
      Write-Warning "gh CLI not found; set repository variable JOURNEY_API_BASE_URL and rerun deploy-pages.yml manually."
    } else {
      Write-Host "Updating repository variable JOURNEY_API_BASE_URL ..."
      gh variable set JOURNEY_API_BASE_URL -b $tunnelUrl -R $Repo | Out-Null
      $beforeId = gh run list --repo $Repo --workflow deploy-pages.yml --limit 1 --json databaseId --jq ".[0].databaseId"
      Write-Host "Triggering GitHub Pages deployment ..."
      gh workflow run deploy-pages.yml -R $Repo -f "api_base_url=$tunnelUrl" | Out-Null
      $runId = $null
      for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Seconds 1
        $latest = gh run list --repo $Repo --workflow deploy-pages.yml --limit 1 --json databaseId --jq ".[0].databaseId"
        if ($latest -and $latest -ne $beforeId) {
          $runId = $latest
          break
        }
      }
      if ($runId) {
        gh run watch $runId --repo $Repo --exit-status
      } else {
        Write-Warning "New deploy-pages run not detected; check GitHub Actions manually."
      }
    }
  }

  Write-Host ""
  Write-Host "Pages: $PagesUrl" -ForegroundColor Cyan
  Write-Host "Keep this window open while demoing; press Enter to stop tunnel."
  [void](Read-Host)
} finally {
  if ($proc -and -not $proc.HasExited) {
    Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
    Write-Host "Tunnel stopped."
  }
}
