# 一键入口：所有校验脚本共用这一个面板，跑完汇总成 体检报告.html
#
#   双击 tools\一键体检.bat            # 出菜单，选 1 / 2 / 3
#   pwsh -File tools\run-all.ps1 -Pick 1     # 日常体检（静态项，十几秒）
#   pwsh -File tools\run-all.ps1 -Pick 2     # 材料数字复现（生成 复现结果.html）
#   pwsh -File tools\run-all.ps1 -Pick 3     # 全量：加后端测试与前端构建
#   加 -NoOpen 不自动开浏览器

param(
    [ValidateSet('0', '1', '2', '3')][string]$Pick = '',
    [switch]$Full,
    [switch]$NoOpen
)

$ErrorActionPreference = 'Continue'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch {}

$root = Split-Path -Parent $PSScriptRoot
$reportPath = Join-Path $root '体检报告.html'
$reproducePath = Join-Path $root 'tools\reproduce.py'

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

# 8080 上跑的到底是不是本项目：端口通只说明「有服务」，别的项目也可能占着这个端口。
# 沿监听进程往上找 3 层父进程的完整命令行，命中本项目根目录才算自己的。
function Get-BackendOwner {
    try {
        $listener = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction Stop |
            Select-Object -First 1 -ExpandProperty OwningProcess
    } catch { return $null }
    if (-not $listener) { return $null }

    $cur = $listener
    $lines = @()
    for ($i = 0; $i -lt 4 -and $cur; $i++) {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$cur" -ErrorAction SilentlyContinue
        if (-not $proc) { break }
        if ($proc.CommandLine) { $lines += $proc.CommandLine }
        $cur = $proc.ParentProcessId
    }
    $joined = ($lines -join ' ')
    $own = $joined -match [regex]::Escape($root)
    $other = $null
    if (-not $own -and $joined -match '([A-Za-z]:\\[^"]*?)\\java-backend') {
        $other = $Matches[1]
    }
    return [pscustomobject]@{ Pid = $listener; Own = [bool]$own; Other = $other }
}

if (-not $Pick -and -not $Full) {
    Write-Host ''
    Write-Host '  tcm-ehr-qc 一键面板' -ForegroundColor Cyan
    Write-Host '  ----------------------------------------'
    Write-Host '   1  日常体检        静态核对 + 已起服务的校验，十几秒'
    Write-Host '   2  材料数字复现    重算提交材料里的数字，出复现结果'
    Write-Host '   3  全量            再加后端测试与前端构建，几分钟'
    Write-Host '   0  退出'
    Write-Host ''
    $Pick = Read-Host '  选择'
}
if ($Pick -eq '0') { exit 0 }
if (-not $Pick) { $Pick = '3' }

$py = Resolve-Python
if (-not $py) { Write-Host '  未找到 Python，无法运行校验脚本' -ForegroundColor Red; exit 2 }

$has3306 = Test-Port 3306
$has8080 = Test-Port 8080
$has9200 = Test-Port 9200
$hasMvn = [bool](Get-Command mvn -ErrorAction SilentlyContinue)
$hasNpm = [bool](Get-Command npm -ErrorAction SilentlyContinue)

$backend = if ($has8080) { Get-BackendOwner } else { $null }
$own8080 = [bool]($backend -and $backend.Own)
if (-not $has8080) { $backendText = '未启动' }
elseif ($own8080) { $backendText = '在线（本项目）' }
elseif ($backend -and $backend.Other) { $backendText = '被占用（非本项目：' + $backend.Other + '）' }
elseif ($has8080) { $backendText = '在线（来源未识别）' }

$envLine = ('MySQL {0} · 后端 {1} · ES {2} · Maven {3} · npm {4}' -f `
    $(if ($has3306) { '在线' } else { '未启动' }), `
    $backendText, `
    $(if ($has9200) { '在线' } else { '未启动' }), `
    $(if ($hasMvn) { '可用' } else { '缺' }), `
    $(if ($hasNpm) { '可用' } else { '缺' }))

# ---------- 材料数字复现 ----------
if ($Pick -eq '2') {
    Write-Host ''
    Write-Host '  材料数字复现' -ForegroundColor Cyan
    Write-Host ('  环境：' + $envLine)
    Write-Host ''
    & $py $reproducePath --no-open
    $code = $LASTEXITCODE
    $html = Join-Path $root '复现结果.html'
    if (-not $NoOpen -and (Test-Path $html)) { Start-Process $html }
    exit $code
}

# ---------- 体检 ----------
$steps = @()

$steps += @{ Name = '材料数字核对'; Skip = $null; Run = {
        param($p) & $p $reproducePath --no-open 2>&1 | Out-String
    } }

$steps += @{ Name = '权限三方一致性'; Skip = $null; Run = {
        param($p) & $p (Join-Path $root 'tools\verify-permission-consistency.py') 2>&1 | Out-String
    } }

$steps += @{ Name = '未归一分类自洽'; Skip = $(if (-not $has3306) { 'MySQL 未启动（3306 不通）' }); Run = {
        param($p) & $p (Join-Path $root 'tools\verify-unmatched-sql.py') 2>&1 | Out-String
    } }

$steps += @{ Name = '归一链路验收'; Skip = $(if (-not $has3306) { 'MySQL 未启动' } elseif (-not $has8080) { '后端未启动（8080 不通）' } elseif (-not $own8080) { '8080 上的服务不是本项目：' + $backendText }); Run = {
        param($p) & $p (Join-Path $root 'tools\verify-normalize-pipeline.py') 2>&1 | Out-String
    } }

$steps += @{ Name = '词典体检与覆盖度'; Skip = $(if (-not $has3306) { 'MySQL 未启动' }); Run = {
        param($p) & $p (Join-Path $root 'tools\eval-dictionary-impact.py') 2>&1 | Out-String
    } }

if ($Pick -eq '3' -or $Full) {
    $steps += @{ Name = '后端单元测试'; Skip = $(if (-not $hasMvn) { '未找到 mvn' }); Run = {
            param($p)
            Push-Location (Join-Path $root 'java-backend')
            try { & mvn -q test 2>&1 | Out-String } finally { Pop-Location }
        } }
    $steps += @{ Name = '前端构建'; Skip = $(if (-not $hasNpm) { '未找到 npm' }); Run = {
            param($p)
            Push-Location (Join-Path $root 'frontend')
            try { & npm run build 2>&1 | Out-String } finally { Pop-Location }
        } }
}

Write-Host ''
Write-Host ('  环境：' + $envLine)
Write-Host ''

$results = @()
foreach ($s in $steps) {
    if ($s.Skip) {
        Write-Host ('  [跳过] ' + $s.Name + '  ' + $s.Skip) -ForegroundColor DarkYellow
        $results += [pscustomobject]@{ 名称 = $s.Name; 状态 = '跳过'; 耗时 = 0; 说明 = $s.Skip; 输出 = '' }
        continue
    }
    Write-Host ('  [运行] ' + $s.Name) -ForegroundColor Cyan
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $text = [string](& $s.Run $py)
        $code = $LASTEXITCODE
    } catch {
        $text = $_.Exception.Message
        $code = 9
    }
    $sw.Stop()
    switch ($code) {
        0 { $status = '通过'; $color = 'Green' }
        1 { $status = '有差异'; $color = 'Red' }
        2 { $status = '环境不可用'; $color = 'DarkYellow' }
        default { $status = '失败'; $color = 'Red' }
    }
    $last = ($text -split "`r?`n" | Where-Object { $_.Trim() } | Select-Object -Last 1)
    Write-Host ('  [{0}] {1}  {2}s' -f $status, $s.Name, [math]::Round($sw.Elapsed.TotalSeconds, 1)) -ForegroundColor $color
    $results += [pscustomobject]@{ 名称 = $s.Name; 状态 = $status; 耗时 = [math]::Round($sw.Elapsed.TotalSeconds, 1); 说明 = $last; 输出 = $text }
}

Write-Host ''
Write-Host '  汇总' -ForegroundColor White
Write-Host ('  ' + ('-' * 72))
foreach ($r in $results) {
    Write-Host ('  {0,-14} {1,-8} {2,5}s  {3}' -f $r.名称, $r.状态, $r.耗时, $r.说明)
}
Write-Host ('  ' + ('-' * 72))
$pass = ($results | Where-Object { $_.状态 -eq '通过' }).Count
$skip = ($results | Where-Object { $_.状态 -eq '跳过' }).Count
$fail = $results.Count - $pass - $skip
Write-Host ("  通过 {0}，跳过 {1}，未通过 {2}" -f $pass, $skip, $fail)

function Html-Encode([string]$t) { [System.Net.WebUtility]::HtmlEncode($t) }
$cards = ''
foreach ($r in $results) {
    $cls = switch ($r.状态) { '通过' { 'ok' } '跳过' { 'skip' } default { 'bad' } }
    $detail = ''
    if ($r.输出.Trim()) {
        $tail = (($r.输出 -split "`r?`n") | Select-Object -Last 30) -join "`n"
        $detail = '<pre>' + (Html-Encode $tail) + '</pre>'
    }
    $cards += "<section class=`"$cls`"><h3>$(Html-Encode $r.名称)<span>$($r.状态) · $($r.耗时)s</span></h3><p>$(Html-Encode $r.说明)</p>$detail</section>"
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
<div class="meta">运行时间：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')　项目：$root<br>环境：$envLine<br>通过 $pass 项 · 跳过 $skip 项 · 未通过 $fail 项　每项输出最多保留最后 30 行</div>
$cards
"@
Set-Content -LiteralPath $reportPath -Value $html -Encoding UTF8
Write-Host ('  报告：' + $reportPath)
if (-not $NoOpen) { Start-Process $reportPath }

exit $(if ($fail -gt 0) { 1 } else { 0 })
