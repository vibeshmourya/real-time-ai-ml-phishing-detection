<#
.SYNOPSIS
    Prahar 2.0 Local Development Orchestrator
    Starts FastAPI ML Service, Spring Boot Backend (Groq + Tavily), and React Frontend securely.

.DESCRIPTION
    Launches Prahar 2.0 services locally for development and validation.
    Securely loads root .env variables into process scope without printing or logging API keys.
#>

param(
    [switch]$SkipFrontend,
    [switch]$SkipBackend,
    [switch]$SkipML
)

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host "  PRAHAR 2.0: Real-Time AI/ML Phishing Detection Platform " -ForegroundColor Cyan
Write-Host "  Local Multi-Service Development Orchestrator            " -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host ""

$Root = $PSScriptRoot
$DotEnvPath = Join-Path $Root ".env"

# Load local .env safely into current PowerShell process (never read .env.example as live credentials)
$LoadedVars = @{}
if (Test-Path $DotEnvPath) {
    foreach ($rawLine in Get-Content $DotEnvPath -Encoding UTF8) {
        if (-not $rawLine) { continue }
        $line = $rawLine.Trim()
        if ($line.Length -eq 0 -or $line.StartsWith("#")) { continue }
        if ($line.StartsWith("export ")) { $line = $line.Substring(7).Trim() }
        $parts = $line -split "=", 2
        if ($parts.Length -eq 2) {
            $key = $parts[0].Trim()
            $val = $parts[1].Trim()
            if ($val.Length -ge 2 -and (($val.StartsWith('"') -and $val.EndsWith('"')) -or ($val.StartsWith("'") -and $val.EndsWith("'")))) {
                $val = $val.Substring(1, $val.Length - 2)
            }
            if ($key) {
                $LoadedVars[$key] = $val
                [Environment]::SetEnvironmentVariable($key, $val, "Process")
            }
        }
    }
}

# Resolve effective Groq + Tavily values from process environment (never echoed)
$EffectiveProvider = if ($env:AI_PROVIDER) { $env:AI_PROVIDER } else { "groq" }
$EffectiveGroqModel = if ($env:GROQ_MODEL) { $env:GROQ_MODEL } else { "openai/gpt-oss-20b" }
$HasGroqKey = -not [string]::IsNullOrWhiteSpace($env:GROQ_API_KEY)
$HasTavilyKey = -not [string]::IsNullOrWhiteSpace($env:TAVILY_API_KEY)

[Environment]::SetEnvironmentVariable("AI_PROVIDER", $EffectiveProvider, "Process")
[Environment]::SetEnvironmentVariable("GROQ_MODEL", $EffectiveGroqModel, "Process")
if (-not $env:GROQ_ENABLED) { [Environment]::SetEnvironmentVariable("GROQ_ENABLED", "true", "Process") }
if (-not $env:TAVILY_ENABLED) { [Environment]::SetEnvironmentVariable("TAVILY_ENABLED", "true", "Process") }
if (-not $env:AI_FALLBACK_ENABLED) { [Environment]::SetEnvironmentVariable("AI_FALLBACK_ENABLED", "true", "Process") }

Write-Host "[Config Check]" -ForegroundColor Yellow
if (Test-Path $DotEnvPath) {
    Write-Host "  Environment file: Loaded (.env)" -ForegroundColor Green
} else {
    Write-Host "  Environment file: Root .env not found (using existing shell environment / rule fallback)" -ForegroundColor Yellow
}
Write-Host ("  Groq configuration: " + $(if ($HasGroqKey) { "Loaded" } else { "Missing key (Prahar NLP fallback active)" })) -ForegroundColor $(if ($HasGroqKey) { "Green" } else { "Yellow" })
Write-Host ("  Tavily configuration: " + $(if ($HasTavilyKey) { "Loaded" } else { "Missing key (web search disabled)" })) -ForegroundColor $(if ($HasTavilyKey) { "Green" } else { "Yellow" })
Write-Host "  Groq model: $EffectiveGroqModel" -ForegroundColor Cyan
Write-Host ""

# --- 1. Python FastAPI ML Service ---
if (-not $SkipML) {
    Write-Host "[1/3] Checking Python ML Microservice..." -ForegroundColor Yellow
    $MLDir = Join-Path $Root "ml-service"
    
    if (Test-Path $MLDir) {
        Write-Host "  Starting FastAPI ML service on http://127.0.0.1:8000..." -ForegroundColor Green
        Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd '$MLDir'; Write-Host 'Prahar FastAPI ML Microservice' -ForegroundColor Cyan; python -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --reload"
        Start-Sleep -Seconds 2
    } else {
        Write-Host "  [WARN] ml-service directory not found at $MLDir" -ForegroundColor Red
    }
}

# --- 2. Spring Boot Backend ---
if (-not $SkipBackend) {
    Write-Host "[2/3] Configuring Spring Boot Backend..." -ForegroundColor Yellow
    $BackendDir = Join-Path $Root "backend"
    $Profile = if ($env:SPRING_PROFILES_ACTIVE -and $env:SPRING_PROFILES_ACTIVE -ne "mysql") { $env:SPRING_PROFILES_ACTIVE } else { "dev" }

    if (-not $env:ML_SERVICE_URL) { [Environment]::SetEnvironmentVariable("ML_SERVICE_URL", "http://localhost:8000", "Process") }
    if (-not $env:ML_SERVICE_TIMEOUT_MS) { [Environment]::SetEnvironmentVariable("ML_SERVICE_TIMEOUT_MS", "3000", "Process") }

    Write-Host "  Starting Spring Boot backend (profile=$Profile) on http://127.0.0.1:8080..." -ForegroundColor Green
    Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd '$BackendDir'; Write-Host 'Prahar Spring Boot Backend (Groq + Tavily)' -ForegroundColor Cyan; mvn spring-boot:run '-Dspring-boot.run.profiles=$Profile'"
    Start-Sleep -Seconds 3
}

# --- 3. React Frontend ---
if (-not $SkipFrontend) {
    Write-Host "[3/3] Starting React Frontend..." -ForegroundColor Yellow
    $FrontendDir = Join-Path $Root "frontend"

    if (Test-Path $FrontendDir) {
        Write-Host "  Starting Vite dev server on http://localhost:5173..." -ForegroundColor Green
        Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd '$FrontendDir'; Write-Host 'Prahar Frontend Dev Server' -ForegroundColor Cyan; npm run dev"
    } else {
        Write-Host "  [WARN] frontend directory not found at $FrontendDir" -ForegroundColor Red
    }
}

Write-Host ""
Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host "  All services launched in separate terminal windows!     " -ForegroundColor Green
Write-Host "  - ML Service:   http://127.0.0.1:8000/health             " -ForegroundColor White
Write-Host "  - Backend API:  http://127.0.0.1:8080/api/chat/status    " -ForegroundColor White
Write-Host "  - Frontend UI:  http://localhost:5173                    " -ForegroundColor White
Write-Host "==========================================================" -ForegroundColor Cyan
