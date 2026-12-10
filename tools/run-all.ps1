# 一键体检：把所有校验脚本串起来跑一遍，结果汇总成一张表 + 体检报告.html
#
#   pwsh -File tools\run-all.ps1             # 默认：只跑不需要起服务的项，十几秒
#   pwsh -File tools\run-all.ps1 -Full       # additionally 后端测试、前端构建（较慢）
#   pwsh -File tools\run-all.ps1 -NoOpen     # 不自动打开浏览器
#
# 依赖服务或缺工具的项不会硬跑，直接标「跳过」并写明原因。

param(
    [switch]$Full,
    [switch]$NoOpen
)

$ErrorActionPreference = 'Continue'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch {}

$root = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $root 'logs\体检'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Resolve-Python {
    $venv = Join-Path $root 'python-nlp\.venv\Scripts\python.exe'
    if (Test-Path $venv) { return $venv }
    $cmd = Get-Command python -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

function Test-Port([int]$Port) {
    $c = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $c.ConnectAsync('127.0.0.1', $Port)
        if ($task.Wait(700) -and $c.Connected) { return $true }
        return $false
    } catch { return $false } finally { $c.Dispose() }
}

$py = Resolve-Python
$has3306 = Test-Port 3306
$has8080 = Test-Port 8080
$has9200 = Test-Port 9200
$hasMvn = [bool](Get-Command mvn -ErrorAction SilentlyContinue)
$hasNpm = [bool](Get-Command npm -ErrorAction SilentlyContinue)

$envLine = ('MySQL {0} · 后端 {1} · ES {2} · Maven {3} · npm {4}' -f `
        $(if ($has3306) { '在线' } else { '未启动' }), `
        $(if ($has8080) { '在线' } else { '未启动' }), `
        $(if ($has9200) { '在线' } else { '未启动' }), `
        $(if ($hasMvn) { '可用' } else { '缺' }), `
        $(if ($hasNpm) { '可用' } else { '缺' }))
Write-Host ''
Write-Host ('  环境：' + $envLine)
Write-Host ''

$steps = @()

$steps += @{ Name = '材料数字核对'; Skip = $null; Run = {
        param($p)
        $script = Join-Path $root '提交材料\06-软件作品\tools\reproduce.py'
        & $p $script --no-open 2>&1 | Out-String
    }
}

$steps += @{ Name = '权限三方一致性'; Skip = $null; Run = {
        param($p) & $p (Join-Path $root 'tools\verify-permission-consistency.py') 2>&1 | Out-String
    }
}

$steps += @{ Name = '未归一分类自洽'; Skip = $(if (-not $has3306) { 'MySQL 未启动（3306 不通）' }); Run = {
        param($p) & $p (Join-Path $root 'tools\verify-unmatched-sql.py') 2>&1 | Out-String
    }
}

$steps += @{ Name = '归一链路验收'; Skip = $(if (-not $has3306) { 'MySQL 未启动' } elseif (-not $has8080) { '后端未启动（8080 不通）' }); Run = {
        param($p) & $p (Join-Path $root 'tools\verify-normalize-pipeline.py') 2>&1 | Out-String
    }
}

$steps += @{ Name = '词典体检与覆盖度'; Skip = $(if (-not $has3306) { 'MySQL 未启动' }); Run = {
        param($p) & $p (Join-Path $root 'tools\eval-dictionary-impact.py') 2>&1 | Out-String
    }
}

if ($Full) {
    $steps += @{ Name = '后端单元测试'; Skip = $(if (-not $hasMvn) { '未找到 mvn（Maven 未装或未配 PATH）' }); Run = {
            param($p)
            Push-Location (Join-Path $root 'java-backend')
            try { & mvn -q test 2>&1 | Out-String } finally { Pop-Location }
        }
    }
    $steps += @{ Name = '前端构建'; Skip = $(if (-not $hasNpm) { '未找到 npm' }); Run = {
            param($p)
            Push-Location (Join-Path $root 'frontend')
            try { & npm run build 2>&1 | Out-String } finally { Pop-Location }
        }
    }
}

$results = @()
$i = 0
foreach ($s in $steps) {
    $i++
    $name = $s.Name
    $safe = ($name -replace '[\\/:*?"<>|]', '_')
    $logFile = Join-Path $logDir ('{0:00}-{1}.log' -f $i, $safe)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()

    if ($s.Skip) {
        $results += [pscustomobject]@{ 名称 = $name; 状态 = '跳过'; 耗时 = 0; 说明 = $s.Skip; 日志 = '' }
        Write-Host ('  [跳过] ' + $name + '  ' + $s.Skip) -ForegroundColor DarkYellow
        continue
    }
    if (-not $py) {
        $results += [pscustomobject]@{ 名称 = $name; 状态 = '跳过'; 耗时 = 0; 说明 = '未找到 Python'; 日志 = '' }
        continue
    }

    Write-Host ('  [运行] ' + $name) -ForegroundColor Cyan
    $out = ''
    try {
        $out = & $s.Run $py
        $code = $LASTEXITCODE
    } catch {
        $out = $_.Exception.Message
        $code = 9
    }
    $sw.Stop()
    $text = ($out | Out-String)
    Set-Content -LiteralPath $logFile -Value $text -Encoding UTF8

    switch ($code) {
        0 { $status = '通过'; $color = 'Green' }
        1 { $status = '有差异'; $color = 'Red' }
        2 { $status = '环境不可用'; $color = 'DarkYellow' }
        default { $status = '失败'; $color = 'Red' }
    }
    $firstLine = ($text -split "`r?`n" | Where-Object { $_.Trim() } | Select-Object -Last 1)
    $results += [pscustomobject]@{ 名称 = $name; 状态 = $status; 耗时 = [math]::Round($sw.Elapsed.TotalSeconds, 1); 说明 = $firstLine; 日志 = $logFile }
    Write-Host ('  [{0}] {1}  {2}s' -f $status, $name, $sw.Elapsed.TotalSeconds) -ForegroundColor $color
}

# ---- 控制台汇总 ----
Write-Host ''
Write-Host '  体检汇总' -ForegroundColor White
Write-Host ('  ' + ('-' * 70))
foreach ($r in $results) {
    Write-Host ('  {0,-14} {1,-8} {2,5}s  {3}' -f $r.名称, $r.状态, $r.耗时, $r.说明)
}
Write-Host ('  ' + ('-' * 70))
$pass = ($results | Where-Object { $_.状态 -eq '通过' }).Count
$skip = ($results | Where-Object { $_.状态 -eq '跳过' }).Count
$fail = $results.Count - $pass - $skip
Write-Host ("  通过 {0}，跳过 {1}，未通过 {2}" -f $pass, $skip, $fail)

# ---- HTML 报告 ----
function Html-Encode([string]$t) { [System.Net.WebUtility]::HtmlEncode($t) }
$cards = ''
foreach ($r in $results) {
    $cls = switch ($r.状态) { '通过' { 'ok' } '跳过' { 'skip' } default { 'bad' } }
    $detail = ''
    if ($r.日志 -and (Test-Path $r.日志)) {
        $tail = (Get-Content -LiteralPath $r.日志 -Encoding UTF8 -Tail 18) -join "`n"
        $detail = '<pre>' + (Html-Encode $tail) + '</pre>'
    }
    $cards += "<section class=`"$cls`"><h3>$([System.Net.WebUtility]::HtmlEncode($r.名称))<span>$($r.状态) · $($r.耗时)s</span></h3><p>$([System.Net.WebUtility]::HtmlEncode($r.说明))</p>$detail</section>"
}
$html = @"
<!doctype html><meta charset="utf-8"><title>项目体检报告</title>
<style>
body{font-family:"Microsoft YaHei",sans-serif;margin:40px;color:#222;max-width:1000px}
h1{font-size:21px} .meta{color:#666;font-size:13px;margin-bottom:18px}
section{border:1px solid #ddd;border-left:4px solid #999;padding:12px 16px;margin:12px 0;border-radius:2px}
section.ok{border-left-color:#1a7f37} section.bad{border-left-color:#c62828} section.skip{border-left-color:#b8935a}
h3{font-size:15px;margin:0 0 6px} h3 span{float:right;font-weight:400;color:#666;font-size:12px}
p{margin:0;color:#444;font-size:13px;white-space:pre-wrap}
pre{background:#f7f7f7;padding:10px;font-size:12px;overflow-x:auto;margin:8px 0 0}
</style>
<h1>项目体检报告</h1>
<div class="meta">运行时间：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')　项目：$root<br>环境：$envLine<br>通过 $pass 项 · 跳过 $skip 项 · 未通过 $fail 项　完整输出在 logs\体检\</div>
$cards
"@
$report = Join-Path $root '体检报告.html'
Set-Content -LiteralPath $report -Value $html -Encoding UTF8
Write-Host ('  报告：' + $report)
if (-not $NoOpen) { Start-Process $report }

exit $(if ($fail -gt 0) { 1 } else { 0 })
