$ErrorActionPreference = "Stop"
Push-Location (Join-Path $PSScriptRoot "..")
$tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("ridermesh-gradle-" + [guid]::NewGuid())
try {
    if ((Test-Path "gradle/wrapper/gradle-wrapper.jar") -and (Test-Path "gradlew.bat")) {
        Write-Host "Gradle wrapper already present."; return
    }
    New-Item -ItemType Directory -Path $tmp | Out-Null
    $url = "https://services.gradle.org/distributions/gradle-8.9-bin.zip"
    $archive = Join-Path $tmp "gradle.zip"
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $archive
    $expected = (Invoke-WebRequest -UseBasicParsing -Uri "$url.sha256").Content.Trim()
    $actual = (Get-FileHash -Algorithm SHA256 $archive).Hash
    if ($actual -ne $expected) { throw "Gradle SHA-256 mismatch." }
    Expand-Archive -Path $archive -DestinationPath $tmp
    $wrapper = Join-Path $tmp "wrapper"
    New-Item -ItemType Directory -Path $wrapper | Out-Null
    Set-Content (Join-Path $wrapper "settings.gradle") "rootProject.name = 'wrapper-bootstrap'" -Encoding ascii
    & (Join-Path $tmp "gradle-8.9/bin/gradle.bat") -p $wrapper wrapper --gradle-version 8.9 --distribution-type bin --gradle-distribution-sha256-sum $expected
    if ($LASTEXITCODE -ne 0) { throw "Gradle wrapper generation failed." }
    Copy-Item (Join-Path $wrapper "gradlew") .
    Copy-Item (Join-Path $wrapper "gradlew.bat") .
    New-Item -ItemType Directory -Force -Path "gradle" | Out-Null
    Copy-Item -Recurse (Join-Path $wrapper "gradle/wrapper") "gradle"
    Write-Host "Gradle wrapper ready. Open the android directory in Android Studio."
}
finally {
    Pop-Location
    if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
}
