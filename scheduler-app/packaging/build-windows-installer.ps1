param(
    [ValidateSet("auto", "msi", "exe", "app-image")]
    [string]$Type = "auto",
    [string]$AppVersion = "1.0.0"
)

$ErrorActionPreference = "Stop"

# Localise la racine du dépôt Git
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$AppDir = Split-Path -Parent $ScriptDir
$RepoRoot = Split-Path -Parent $AppDir

# 1. Recherche de jpackage.exe (PATH -> JAVA_HOME -> Program Files\Java)
$JPackage = $null
$cmd = Get-Command jpackage -ErrorAction SilentlyContinue
if ($cmd) {
    $JPackage = $cmd.Source
} elseif ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\jpackage.exe"))) {
    $JPackage = Join-Path $env:JAVA_HOME "bin\jpackage.exe"
} else {
    $found = Get-ChildItem "C:\Program Files\Java" -Recurse -Filter "jpackage.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) {
        $JPackage = $found.FullName
    }
}

if (-not $JPackage) {
    throw "jpackage.exe introuvable. Installez JDK 17+ ou définissez JAVA_HOME."
}
Write-Host "[jpackage] Utilisation de : $JPackage"

# 2. Compilation & staging des dépendances runtime dans scheduler-app/target/jpackage-input
Push-Location $RepoRoot
try {
    & .\mvnw.cmd --batch-mode package -DskipTests -Pjpackage-input
    if ($LASTEXITCODE -ne 0) {
        throw "Échec de la compilation Maven (code $LASTEXITCODE)."
    }
} finally {
    Pop-Location
}

$InputDir = Join-Path $AppDir "target\jpackage-input"
$MainJar = "scheduler-app-1.0-SNAPSHOT.jar"
$BuiltJar = Join-Path $AppDir "target\$MainJar"
if (-not (Test-Path $BuiltJar)) {
    throw "JAR principal introuvable : $BuiltJar"
}
Copy-Item $BuiltJar (Join-Path $InputDir $MainJar) -Force

# 3. Détermine le type de livrable (msi si WiX est présent, sinon app-image portable)
$HasWix = (Get-Command candle.exe -ErrorAction SilentlyContinue) -or (Get-Command wix.exe -ErrorAction SilentlyContinue)
$ResolvedType = $Type
if ($ResolvedType -eq "auto") {
    if ($HasWix) {
        $ResolvedType = "msi"
    } else {
        Write-Warning "WiX Toolset absent sur cette machine : génération d'une application autonome (app-image). Sur CI Windows avec WiX, utilisez -Type msi."
        $ResolvedType = "app-image"
    }
}

$DestDir = Join-Path $AppDir "target\dist\windows"
if (Test-Path $DestDir) {
    Remove-Item $DestDir -Recurse -Force
}
New-Item -ItemType Directory -Path $DestDir -Force | Out-Null

# 4. Exécution de jpackage
$ArgsList = @(
    "--type", $ResolvedType,
    "--name", "HospitalScheduler",
    "--app-version", $AppVersion,
    "--vendor", "Hospital Scheduler Team",
    "--description", "Hospital Appointment Scheduling and Optimization Suite",
    "--input", $InputDir,
    "--main-jar", $MainJar,
    "--main-class", "com.hospitalscheduler.Main",
    "--dest", $DestDir,
    "--java-options", "-Xmx1024m"
)

if ($ResolvedType -eq "msi" -or $ResolvedType -eq "exe") {
    $ArgsList += @("--win-dir-chooser", "--win-menu", "--win-shortcut")
}

Write-Host "[jpackage] Génération du livrable Windows ($ResolvedType)..."
& $JPackage @ArgsList
if ($LASTEXITCODE -ne 0) {
    throw "Échec de jpackage (code $LASTEXITCODE)."
}

# 5. Copie du jeu de données d'exemple datasets/demo-6.json à côté du livrable
$DemoDataset = Join-Path $RepoRoot "datasets\demo-6.json"
if (Test-Path $DemoDataset) {
    Copy-Item $DemoDataset (Join-Path $DestDir "demo-6.json") -Force
}

Write-Host "[jpackage] Terminé avec succès ! Livrable disponible dans : $DestDir"
