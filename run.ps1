param([switch]$RefreshData, [switch]$Demo, [switch]$AI, [switch]$Build, [switch]$Stop)
$ErrorActionPreference = 'Stop'
$startedOllama = $null
$wroteMarker = $false
Push-Location -LiteralPath $PSScriptRoot
try {
    $jar = 'target/nanjing-transit-1.4.4.jar'
    $webPort = if ($env:PORT) { [int]$env:PORT } elseif ($Demo) { 8766 } else { 8765 }
    if ($webPort -lt 1 -or $webPort -gt 65535) { throw 'Invalid PORT.' }
    $url = "http://127.0.0.1:$webPort/"
    $windows = $env:OS -eq 'Windows_NT'
    $managedFile = Join-Path $PSScriptRoot ".runtime/launcher-$webPort.json"
    if ($Stop) {
        if (!$windows) { throw 'Use Ctrl+C in the original terminal.' }
        if ($Build -or $RefreshData -or $AI) { throw 'Use -Stop alone or with -Demo.' }
        if (!(Test-Path -LiteralPath $managedFile)) {
            Write-Host "No managed launcher for $url. Services started manually can be stopped with Ctrl+C."
            return
        }
        $owner = Get-Content -LiteralPath $managedFile -Raw | ConvertFrom-Json
        $wrapper = Get-Process -Id ([int]$owner.processId) -ErrorAction SilentlyContinue
        if (!$wrapper -or $wrapper.StartTime.ToUniversalTime().Ticks.ToString() -ne $owner.startedUtcTicks) {
            Write-Host 'The recorded launcher is no longer running.'
            return
        }
        $listener = @(Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort $webPort -State Listen -ErrorAction SilentlyContinue)
        if ($listener.Count -ne 1) { throw 'Expected one managed loopback listener. No service stopped.' }
        $child = Get-CimInstance Win32_Process -Filter "ProcessId=$($listener[0].OwningProcess)"
        if (!$child -or $child.ParentProcessId -ne $wrapper.Id -or $child.Name -ne 'java.exe' -or
            $child.CommandLine -notmatch '-jar\s+"?target[/\\]nanjing-transit-[0-9.]+\.jar"?\s*$' -or
            [bool]$Demo -ne $child.CommandLine.Contains('-Dspring.profiles.active=demo')) {
            throw 'The listener does not belong to this launcher. No service stopped.'
        }
        Stop-Process -Id $child.ProcessId -ErrorAction Stop
        Write-Host "Stopped NanjingTransit at $url"
        return
    }
    if ($windows) {
        $listener = Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort $webPort -State Listen -ErrorAction SilentlyContinue
        if ($listener) {
            $service = $null
            try { $service = Invoke-RestMethod -Uri ($url+'api/status') -TimeoutSec 3 } catch { }
            if ($service.status -eq 'UP' -and $service.rail -and $service.demo -eq [bool]$Demo) {
                Write-Host "NanjingTransit is already running at $url"
                if ($Build -or $RefreshData -or $AI) { Write-Host 'Restart the existing process first to change startup options.' }
                return
            }
            throw "Port $webPort is occupied. No existing service was changed."
        }
    }
    if ($Demo) {
        Write-Host "Historical replay only: http://127.0.0.1:$webPort/  (start without -Demo for live routes)"
    } else {
        Write-Host "Live planner: http://127.0.0.1:$webPort/  (default mode: live)"
    }
    if ($Demo -and $RefreshData) { throw "Demo uses the bundled timetable. Omit -RefreshData." }
    if ($Build -or -not (Test-Path -LiteralPath $jar)) {
        & mvn --batch-mode --no-transfer-progress package
        if ($LASTEXITCODE -ne 0) { throw 'Maven build failed.' }
    }
    $javaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
    if ($RefreshData) {
        & python -B tools/refresh_coach_calendar.py --local
        if ($LASTEXITCODE -ne 0) { Write-Warning 'Refresh failed. Using the saved timetable.' }
    }
    $calendarArgs = @()
    if ($Demo) {
        $calendarArgs = @('-Dspring.profiles.active=demo')
    } elseif (Test-Path -LiteralPath 'data/coach-calendar.tsv') {
        $calendarArgs = @('-Dtransit.coachCalendar=data/coach-calendar.tsv')
    }

    # Normal startup and form queries do not require Ollama. Never download a model.
    if ($AI) {
        $model = 'qwen3:4b-instruct-2507-q4_K_M'
        $port = if ($env:TRANSIT_AI_PORT) { [int]$env:TRANSIT_AI_PORT } else { 11434 }
        if ($port -lt 1 -or $port -gt 65535) { throw 'Invalid TRANSIT_AI_PORT.' }
        $tags = "http://127.0.0.1:$port/api/tags"
        $available = $null
        try { $available = Invoke-RestMethod -Uri $tags -TimeoutSec 2 } catch { }
        if ($null -eq $available -and (Get-Command ollama -ErrorAction SilentlyContinue)) {
            $oldHost = $env:OLLAMA_HOST
            $oldCloud = $env:OLLAMA_NO_CLOUD
            try {
                $env:OLLAMA_HOST = "127.0.0.1:$port"
                $env:OLLAMA_NO_CLOUD = '1'
                $options = @{ FilePath = (Get-Command ollama -CommandType Application).Source; ArgumentList = 'serve'; PassThru = $true }
                if ($env:OS -eq 'Windows_NT') { $options.WindowStyle = 'Hidden' }
                $startedOllama = Start-Process @options
            } catch { Write-Warning 'Cannot start local Ollama. Continuing with the planner.' }
            finally {
                $env:OLLAMA_HOST = $oldHost
                $env:OLLAMA_NO_CLOUD = $oldCloud
            }
            for ($i=0; $i -lt 16 -and $null -ne $startedOllama -and -not $startedOllama.HasExited; $i++) {
                try { $available = Invoke-RestMethod -Uri $tags -TimeoutSec 2; break }
                catch { Start-Sleep -Milliseconds 400 }
            }
        }
        if ($null -ne $available -and $available.models.name -contains $model) {
            $calendarArgs += '-Dtransit.ai-enabled=true'
            Write-Host "Local Qwen available on port $port. Ticket matching and ordinary routes stay in Java."
        } else {
            $calendarArgs += '-Dtransit.ai-enabled=false'
            Write-Warning "Local $model is unavailable. Standard queries and rule-based dialogue remain enabled."
        }
    }
    if ($windows) {
        [void][IO.Directory]::CreateDirectory((Split-Path -Parent $managedFile))
        $stamp=(Get-Process -Id $PID).StartTime.ToUniversalTime().Ticks.ToString()
        @{processId=$PID;startedUtcTicks=$stamp} | ConvertTo-Json | Set-Content -LiteralPath $managedFile -Encoding utf8
        $wroteMarker = $true
    }
    & $javaBin -Xmx1536m @calendarArgs -jar $jar
    exit $LASTEXITCODE
} finally {
    if ($null -ne $startedOllama -and -not $startedOllama.HasExited) {
        Stop-Process -InputObject $startedOllama -ErrorAction SilentlyContinue
    }
    if ($wroteMarker -and (Test-Path -LiteralPath $managedFile)) {
        $saved = Get-Content -LiteralPath $managedFile -Raw | ConvertFrom-Json
        if ($saved.processId -eq $PID -and $saved.startedUtcTicks -eq $stamp) {
            Remove-Item -LiteralPath $managedFile
        }
    }
    Pop-Location
}
