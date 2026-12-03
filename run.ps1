$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    $jar = 'target/nanjing-transit-2.2.12.jar'
    if (-not (Test-Path -LiteralPath $jar)) {
        & mvn --batch-mode --no-transfer-progress package
        if ($LASTEXITCODE -ne 0) { throw 'Maven build failed.' }
    }
    $javaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
    & $javaBin -Xmx1536m -jar $jar
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
