param(
    [string]$DeviceSerial,
    [string]$AdbPath,
    [switch]$Offline,
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$initScriptPath = Join-Path $env:TEMP 'herebuy-isolated-build.init.gradle'
$apkPath = Join-Path $projectRoot 'build-isolated\docs\app\outputs\apk\debug\app-debug.apk'

try {
    Push-Location $projectRoot

    # A pasted shell continuation marker is not an Android device serial.
    if ($DeviceSerial) {
        $DeviceSerial = $DeviceSerial.Trim()
        if ($DeviceSerial -match '^[\\/]+$') {
            Write-Host 'Ignoring the stray slash argument; selecting a connected device automatically.'
            $DeviceSerial = $null
        }
    }

    if ($AdbPath) {
        if (-not (Test-Path -LiteralPath $AdbPath -PathType Leaf)) {
            throw "Android Debug Bridge was not found at '$AdbPath'. Pass -AdbPath with the full path to adb.exe."
        }
        $AdbPath = (Resolve-Path -LiteralPath $AdbPath).Path
    } else {
        $adbCandidates = @(
            if ($env:ANDROID_SDK_ROOT) { Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe' }
            if ($env:ANDROID_HOME) { Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe' }
            if ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' }
            $adbCommand = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue
            if ($adbCommand) { $adbCommand.Source }
        )
        $AdbPath = $adbCandidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
        if (-not $AdbPath) {
            throw 'ADB was not found. Install Android SDK platform-tools, set ANDROID_HOME, or pass -AdbPath "C:\path\to\platform-tools\adb.exe".'
        }
    }
    Write-Host "Using ADB: $AdbPath"

    if (-not $SkipBuild) {
    # Keep Gradle output isolated from IDE file locks in the regular app/build directory.
    @'
gradle.beforeProject { project ->
    if (project.path == ':app') {
        project.layout.buildDirectory.set(project.rootProject.file('build-isolated/docs/app'))
    }
}
'@ | Set-Content -LiteralPath $initScriptPath -Encoding Ascii

    Write-Host 'Building HereBuy debug APK...'
    $gradleArguments = @('-g', (Join-Path $env:USERPROFILE '.gradle'), '-I', $initScriptPath, '--no-daemon', '--max-workers=1')
    if ($Offline) { $gradleArguments += '--offline' }
    $gradleArguments += ':app:assembleDebug'
    & (Join-Path $projectRoot 'gradlew.bat') @gradleArguments
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build failed with exit code $LASTEXITCODE."
    }
    }

    if (-not (Test-Path -LiteralPath $apkPath)) {
        throw "The APK was not found at $apkPath. Run without -SkipBuild to build it first."
    }

    $deviceOutput = & $AdbPath devices
    if ($LASTEXITCODE -ne 0) { throw "Could not list Android devices (exit code $LASTEXITCODE)." }
    $connectedDevices = @($deviceOutput | Select-Object -Skip 1 | Where-Object { $_ -match '^\S+\s+device$' })
    if ($DeviceSerial) {
        if (-not ($connectedDevices | Where-Object { $_ -match "^$([regex]::Escape($DeviceSerial))\s+device$" })) {
            throw "Device '$DeviceSerial' is not connected and authorized."
        }
    } elseif ($connectedDevices.Count -eq 1) {
        $DeviceSerial = ($connectedDevices[0] -split '\s+')[0]
    } elseif ($connectedDevices.Count -eq 0) {
        throw 'No authorized Android device was found. Connect and unlock a phone with USB debugging enabled.'
    } else {
        throw "More than one device is connected. Run this script with -DeviceSerial <serial>. Devices:`n$($connectedDevices -join "`n")"
    }

    Write-Host "Installing on device $DeviceSerial..."
    & $adbPath -s $DeviceSerial install -r $apkPath
    if ($LASTEXITCODE -ne 0) {
        throw "APK installation failed with exit code $LASTEXITCODE."
    }

    & $adbPath -s $DeviceSerial shell am force-stop com.nearnest
    $launchOutput = & $AdbPath -s $DeviceSerial shell am start -W -n com.nearnest/.MainActivity
    $launchExitCode = $LASTEXITCODE
    $launchOutput | ForEach-Object { Write-Host $_ }
    if ($launchExitCode -ne 0 -or -not ($launchOutput -match '^Status:\s*ok\s*$')) {
        throw "Could not confirm HereBuy launched (exit code $launchExitCode)."
    }

    Write-Host 'HereBuy was installed and launched successfully.' -ForegroundColor Green
    Pop-Location
    exit 0
} catch {
    Write-Host $_.Exception.Message -ForegroundColor Red
    if ((Get-Location).Path -eq $projectRoot) { Pop-Location }
    exit 1
}
