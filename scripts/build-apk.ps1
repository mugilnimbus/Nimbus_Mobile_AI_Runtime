[CmdletBinding()]
param(
    [switch]$NoVersionBump,
    [switch]$SkipChecks,
    [string]$ReleaseDirectory
)

$ErrorActionPreference = "Stop"
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
. (Join-Path $PSScriptRoot "use-java.ps1")
Use-NimbusJava -ProjectRoot $projectRoot

# Fail before changing version files when the Android SDK has not been configured.
if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME) -and
    [string]::IsNullOrWhiteSpace($env:ANDROID_SDK_ROOT) -and
    -not (Test-Path -LiteralPath (Join-Path $projectRoot "local.properties"))) {
    throw "Configure ANDROID_HOME or local.properties with your Android SDK before building."
}

$runtimeBuild = Join-Path $projectRoot "ai-runtime\build.gradle.kts"
$rootBuild = Join-Path $projectRoot "build.gradle.kts"
$runtimeText = [IO.File]::ReadAllText($runtimeBuild)
$versionMatch = [regex]::Match($runtimeText, 'versionName\s*=\s*"(\d+)\.(\d+)\.(\d+)"')
$codeMatch = [regex]::Match($runtimeText, 'versionCode\s*=\s*(\d+)')
if (-not $versionMatch.Success -or -not $codeMatch.Success) {
    throw "Runtime versionName/versionCode could not be read."
}

if (-not $NoVersionBump) {
    $version = "{0}.{1}.{2}" -f $versionMatch.Groups[1].Value, $versionMatch.Groups[2].Value, ([int]$versionMatch.Groups[3].Value + 1)
    $code = [int]$codeMatch.Groups[1].Value + 1
    $runtimeText = [regex]::Replace($runtimeText, 'versionName\s*=\s*"\d+\.\d+\.\d+"', "versionName = `"$version`"", 1)
    $runtimeText = [regex]::Replace($runtimeText, 'versionCode\s*=\s*\d+', "versionCode = $code", 1)
    [IO.File]::WriteAllText($runtimeBuild, $runtimeText, (New-Object Text.UTF8Encoding($false)))
    $rootText = [IO.File]::ReadAllText($rootBuild)
    $rootText = [regex]::Replace($rootText, '(?m)^version\s*=\s*"\d+\.\d+\.\d+"', "version = `"$version`"", 1)
    [IO.File]::WriteAllText($rootBuild, $rootText, (New-Object Text.UTF8Encoding($false)))
} else {
    $version = $versionMatch.Groups[1].Value + "." + $versionMatch.Groups[2].Value + "." + $versionMatch.Groups[3].Value
    $code = [int]$codeMatch.Groups[1].Value
}

Push-Location $projectRoot
try {
    $tasks = @(
        ":ai-contract:assembleRelease",
        ":ai-contract:publishReleasePublicationToNimbusContractRepository",
        ":ai-runtime:assembleDebug"
    )
    if (-not $SkipChecks) {
        $tasks = @(
            ":ai-runtime:testDebugUnitTest",
            ":ai-runtime:lintDebug"
        ) + $tasks
    }
    & .\gradlew.bat @tasks --dependency-verification=strict
    if ($LASTEXITCODE -ne 0) { throw "Nimbus AI Runtime Gradle build failed." }
} finally {
    Pop-Location
}

if ([string]::IsNullOrWhiteSpace($ReleaseDirectory)) {
    $ReleaseDirectory = Join-Path $projectRoot "var\dist"
}
New-Item -ItemType Directory -Path $ReleaseDirectory -Force | Out-Null
$sourceApk = Join-Path $projectRoot "ai-runtime\build\outputs\apk\debug\ai-runtime-debug.apk"
$releaseApk = Join-Path $ReleaseDirectory "Nimbus-AI-Runtime-v$version.apk"
Copy-Item -LiteralPath $sourceApk -Destination $releaseApk -Force

$checksumPath = Join-Path $ReleaseDirectory "SHA256SUMS.txt"
Get-ChildItem -LiteralPath $ReleaseDirectory -Filter "Nimbus-*.apk" -File |
    Sort-Object Name |
    ForEach-Object { "{0}  {1}" -f (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash, $_.Name } |
    Set-Content -LiteralPath $checksumPath -Encoding utf8

Write-Host "Nimbus AI Runtime $version (versionCode $code) built and contract 1.0.0 published."
Write-Host $releaseApk
