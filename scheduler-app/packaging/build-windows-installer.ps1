param(
    [ValidateSet("auto", "msi", "exe", "app-image")]
    [string]$Type = "auto",
    [string]$AppVersion = "1.0.0",
    [switch]$UseVerifiedBuild,
    [string]$OutputDirectory = ""
)
$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$AppDir = Join-Path $RepoRoot "scheduler-app"
if ($AppVersion -notmatch '^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') { throw "Use a numeric MAJOR.MINOR.PATCH version" }
$parts = $AppVersion.Split('.')
if ([long]$parts[0] -gt 255 -or [long]$parts[1] -gt 255 -or [long]$parts[2] -gt 65535) { throw "Version exceeds Windows MSI limits" }
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin/jpackage.exe"))) { throw "JAVA_HOME must point to JDK 17 with jpackage" }
$JPackage = Join-Path $env:JAVA_HOME "bin/jpackage.exe"
$javaVersion = (& $JPackage --version | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $javaVersion -notmatch '^17[.]') { throw "Packaging requires JDK 17" }
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$hasWix3 = (Get-Command candle.exe -ErrorAction SilentlyContinue) -and (Get-Command light.exe -ErrorAction SilentlyContinue)
$ResolvedType = if ($Type -eq "auto") { if ($hasWix3) { "msi" } else { "app-image" } } else { $Type }
if ($ResolvedType -ne "app-image" -and -not $hasWix3) { throw "JDK 17 MSI/EXE packaging requires WiX 3 candle.exe and light.exe on PATH" }
$DestDir = if ($OutputDirectory) { [IO.Path]::GetFullPath($OutputDirectory) } else { Join-Path $AppDir "target/dist/windows" }
if ((Test-Path -LiteralPath $DestDir) -and (Get-ChildItem -LiteralPath $DestDir -Force | Select-Object -First 1)) {
    throw "Output is not empty; preserve existing artifacts and choose another -OutputDirectory"
}
if (-not $UseVerifiedBuild) {
    Push-Location $RepoRoot
    try {
        & .\mvnw.cmd --batch-mode --no-transfer-progress "-Pquality,jpackage-input" "-DargLine=-Xms512m -Xmx2g -XX:CompileThresholdScaling=0.1" clean verify
        if ($LASTEXITCODE -ne 0) { throw "Maven tests/quality failed ($LASTEXITCODE)" }
    } finally { Pop-Location }
}
$InputDir = Join-Path $AppDir "target/jpackage-input"
$MainJar = "scheduler-app-1.0-SNAPSHOT.jar"
$BuiltJar = Join-Path $AppDir "target/$MainJar"
if (-not (Test-Path $BuiltJar) -or -not (Test-Path $InputDir)) { throw "Verified runtime build is missing" }
if (Get-ChildItem -LiteralPath $InputDir -Recurse -File | Where-Object Extension -ne ".jar") { throw "Runtime input must contain only JARs; database profiles and credentials must remain external" }
if (-not (Get-ChildItem -LiteralPath $InputDir -Filter "javafx-graphics-*-win.jar")) { throw "Windows JavaFX native dependency is missing" }
Copy-Item -LiteralPath $BuiltJar -Destination (Join-Path $InputDir $MainJar) -Force
New-Item -ItemType Directory -Path $DestDir -Force | Out-Null
# Build the runtime once; the MSI/EXE wraps the same independently executable image.
$imageArgs = @("--type", "app-image", "--name", "HospitalScheduler", "--app-version", $AppVersion,
    "--vendor", "Hospital Scheduler Team", "--input", $InputDir, "--main-jar", $MainJar,
    "--main-class", "com.hospitalscheduler.Main", "--dest", $DestDir, "--java-options", "-Xmx1024m")
& $JPackage @imageArgs
if ($LASTEXITCODE -ne 0) { throw "Application image build failed ($LASTEXITCODE)" }
$Image = Join-Path $DestDir "HospitalScheduler"
if (-not (Test-Path (Join-Path $Image "HospitalScheduler.exe")) -or -not (Test-Path (Join-Path $Image "runtime/bin/server/jvm.dll"))) { throw "Application launcher or bundled Java runtime is missing" }
if ($ResolvedType -ne "app-image") {
    $installerArgs = @("--type", $ResolvedType, "--name", "HospitalScheduler", "--app-version", $AppVersion,
        "--vendor", "Hospital Scheduler Team", "--app-image", $Image, "--dest", $DestDir,
        "--win-dir-chooser", "--win-menu", "--win-shortcut", "--win-upgrade-uuid", "5ed75f41-e7d7-4a66-bc26-c1af1c571f60")
    & $JPackage @installerArgs
    if ($LASTEXITCODE -ne 0) { throw "Installer build failed ($LASTEXITCODE)" }
    $installers = @(Get-ChildItem -LiteralPath $DestDir -Filter "*.$ResolvedType" -File)
    if ($installers.Count -ne 1 -or $installers[0].Length -eq 0) { throw "Exactly one nonempty installer is required" }
    $digest = (Get-FileHash -LiteralPath $installers[0].FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText($installers[0].FullName + ".sha256", "$digest  $($installers[0].Name)" + [Environment]::NewLine)
}
Copy-Item -LiteralPath (Join-Path $RepoRoot "datasets/demo-6.json") -Destination $DestDir
Copy-Item -LiteralPath (Join-Path $RepoRoot "docs/ci-cd.md") -Destination (Join-Path $DestDir "INSTALLATION.md")
Write-Host "Packaged $ResolvedType version $AppVersion in $DestDir. PostgreSQL remains external."
