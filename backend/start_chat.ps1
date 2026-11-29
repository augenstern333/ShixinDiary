#Requires -Version 7.0
param(
    [string]$PythonPath = "python",
    [switch]$Rotate
)

$ErrorActionPreference = "Stop"
$entry = Join-Path $PSScriptRoot "chat_api.py"
$file = Join-Path $env:LOCALAPPDATA "ShixinDiary/chat-local-session.json"

Write-Host "拾心 M2 小猫伙伴联调" -ForegroundColor Cyan
Write-Host "请在本窗口粘贴 DeepSeek API Key 后按回车。输入会隐藏。"
try {
    $env:DEEPSEEK_API_KEY = (Read-Host "DeepSeek API Key" -MaskInput).Trim()
    if (-not $env:DEEPSEEK_API_KEY) { throw "还未填写 DeepSeek API Key，聊天服务未启动。" }

    $record = $null
    if (Test-Path -LiteralPath $file -PathType Leaf) {
        try { $record = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json }
        catch { $record = $null }
    }
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    if ($Rotate -or $null -eq $record -or $record.sha256 -notmatch '^[a-f0-9]{64}$' -or
        $record.expires_at -isnot [long] -or $record.expires_at -le $now) {
        $env:SHIXIN_CHAT_SESSION_TOKEN = & $PythonPath -c "import secrets; print(secrets.token_urlsafe(32))"
        if ($LASTEXITCODE -ne 0) { throw "无法生成聊天连接凭据。" }
        & $PythonPath -B $entry --issue-local-session
        if ($LASTEXITCODE -ne 0) { throw "无法保存 30 天聊天连接凭据。" }
        Set-Clipboard -Value $env:SHIXIN_CHAT_SESSION_TOKEN
        Remove-Item Env:SHIXIN_CHAT_SESSION_TOKEN
        Write-Host "新的 30 天聊天凭据已复制。请在 App 的「AI 与隐私 → 填写聊天凭据」粘贴。"
    } else {
        Write-Host "继续使用 App 中已保存的聊天凭据。需要换发时可以用 -Rotate 启动。"
    }
    & $PythonPath -B $entry --port 8002
    if ($LASTEXITCODE -ne 0) { throw "本机聊天服务启动失败，请查看上方提示。" }
} finally {
    Remove-Item Env:DEEPSEEK_API_KEY, Env:SHIXIN_CHAT_SESSION_TOKEN -ErrorAction SilentlyContinue
}
