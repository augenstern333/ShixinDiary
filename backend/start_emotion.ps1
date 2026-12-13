param(
    [Parameter(Mandatory)] [string]$ModelDirectory,
    [string]$PythonPath = 'python',
    [ValidateRange(1, 65535)] [int]$ModelPort = 18110,
    [ValidateRange(1, 65535)] [int]$ApiPort = 18101,
    [string]$DeviceSerial,
    [string]$AdbPath = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe')
)

$ErrorActionPreference = 'Stop'
$version = 'emotion_diary_abstain_v1'
$project = Split-Path $PSScriptRoot
$model = (Resolve-Path -LiteralPath $ModelDirectory).Path
$python = (Get-Command $PythonPath -CommandType Application).Source
$logs = Join-Path $env:LOCALAPPDATA 'ShixinDiary'
New-Item -ItemType Directory -Path $logs -Force | Out-Null
$config = Get-Content -Raw -LiteralPath (Join-Path $model 'inference.json') | ConvertFrom-Json
if ($config.model_version -ne $version -or !$config.learned_abstention) {
    throw "Expected the 16-class $version model."
}

function Test-ShixinHealth([string]$Url, [string]$Field) {
    try {
        $response = Invoke-RestMethod -Uri $Url -TimeoutSec 3 -Proxy $null
        return ($response.$Field -eq $version)
    } catch {
        return $false
    }
}

function Ensure-ShixinService([int]$Port, [string]$Health, [string]$Field, [string]$Arguments, [string]$Name) {
    if (Test-ShixinHealth $Health $Field) { return }
    if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) {
        throw "Port $Port already has a listener. Stop that service before switching versions."
    }
    $errorLog = Join-Path $logs "$Name-$Port-error.log"
    $process = Start-Process -FilePath $python -ArgumentList $Arguments -WorkingDirectory $project -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $logs "$Name-$Port-out.log") -RedirectStandardError $errorLog
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        if (Test-ShixinHealth $Health $Field) { return }
        if ($process.HasExited) { break }
        Start-Sleep -Seconds 1
    }
    if (!$process.HasExited) { Stop-Process -Id $process.Id }
    throw "Could not start $Name. See $errorLog"
}

$modelUrl = "http://127.0.0.1:$ModelPort"
$worker = Join-Path $PSScriptRoot 'macbert\main.py'
$modelArgs = '-B "{0}" --model "{1}" --device cpu --port {2}' -f $worker, $model, $ModelPort
$apiArgs = '-B backend/emotion_api.py --port {0} --model-url {1} --model-version {2} --local-session' -f $ApiPort, $modelUrl, $version
Ensure-ShixinService $ModelPort "$modelUrl/api/v1/health" 'model_version' $modelArgs 'abstain-model'
Ensure-ShixinService $ApiPort "http://127.0.0.1:$ApiPort/api/v1/health" 'emotion_model' $apiArgs 'abstain-api'

if ($DeviceSerial) {
    & $AdbPath -s $DeviceSerial reverse 'tcp:18001' "tcp:$ApiPort"
    if ($LASTEXITCODE -ne 0) { throw 'ADB forwarding failed. Check USB debugging and device authorization.' }
}
Write-Host "App emotion API is ready on port $ApiPort ($version)."
