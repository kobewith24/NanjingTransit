param([switch]$RefreshData, [switch]$Demo)
$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    $jar = 'target/nanjing-transit-1.3.1.jar'
    if (-not (Test-Path -LiteralPath $jar)) {
        & mvn --batch-mode --no-transfer-progress package
        if ($LASTEXITCODE -ne 0) { throw 'Maven build failed.' }
    }
    $javaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
    if ($Demo -and $RefreshData) { throw "Demo uses the bundled timetable. Omit -RefreshData." }
    if ($RefreshData -and (Get-Command python -ErrorAction SilentlyContinue)) {
        & python -B tools/refresh_coach_calendar.py --local
        if ($LASTEXITCODE -ne 0) { Write-Warning 'Refresh failed. Using the saved timetable.' }
    } elseif ($RefreshData) {
        Write-Warning 'Python is unavailable. Using the saved timetable.'
    }
    $calendarArgs = @()
    if ($Demo) {
        $calendarArgs = @('-Dspring.profiles.active=demo')
    } elseif (Test-Path -LiteralPath 'data/coach-calendar.tsv') {
        $calendarArgs = @('-Dtransit.coachCalendar=data/coach-calendar.tsv')
    }
    & $javaBin -Xmx1536m @calendarArgs -jar $jar
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
