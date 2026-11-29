#Requires -Version 7.0
param(
    [string]$PythonPath = "python",
    [string]$AdbPath = "adb",
    [string]$Device = "emulator-5554",
    [string]$OpenSslPath = "openssl"
)

$ErrorActionPreference = "Stop"
if ($Device -notmatch '^emulator-[0-9]+$') { throw "此入口仅用于本机 Android 模拟器。" }
if ((& $AdbPath -s $Device shell getprop sys.boot_completed) -ne '1') { throw "请先启动模拟器。" }
$folder = Join-Path $env:TEMP ("shixin-chat-pairing-" + [Guid]::NewGuid().ToString("N"))
[IO.Directory]::CreateDirectory($folder) | Out-Null
$ready = Join-Path $folder 'ready.json'
$entry = Join-Path $PSScriptRoot 'chat_setup.py'
$arguments = @('-B', ('"{0}"' -f $entry), '--openssl', ('"{0}"' -f $OpenSslPath), '--ready-file', ('"{0}"' -f $ready))
$helper = Start-Process -FilePath $PythonPath -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $folder 'out.log') -RedirectStandardError (Join-Path $folder 'error.log')
try {
    for ($i = 0; $i -lt 35; $i++) {
        if (Test-Path -LiteralPath $ready) { break }
        if ($helper.HasExited) { throw "配对服务未启动。请先关闭正在运行的旧配对服务。" }
        Start-Sleep -Milliseconds 300
    }
    if (!(Test-Path -LiteralPath $ready)) { throw "配对服务启动超时。" }
    $bootstrap = Get-Content -LiteralPath $ready -Raw | ConvertFrom-Json
    & $AdbPath -s $Device reverse tcp:8003 tcp:8003
    if ($LASTEXITCODE -ne 0) { throw "无法建立本机配对连接。" }
    $result = & $AdbPath -s $Device shell am start -n 'cn.shixin.diary.m1a/cn.shixin.diary.ChatSetupActivity' --es setup_secret $bootstrap.secret --es setup_pin $bootstrap.pin
    if ($LASTEXITCODE -ne 0 -or ($result -match 'Error|Exception')) { throw "请先安装含配对页面的拾心 Debug 版。" }
    Write-Host "已打开拾心里的 DeepSeek 设置。请在模拟器中填写一次 API Key。"
} catch {
    if (-not $helper.HasExited) { Stop-Process -Id $helper.Id }
    throw
} finally {
    if (Test-Path -LiteralPath $ready -PathType Leaf) { Remove-Item -LiteralPath $ready }
}
