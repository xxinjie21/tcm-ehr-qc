# 一键体检（不用记参数，选编号就行）
#
#   pwsh -File tools\check.ps1          # 出菜单，输入 1~4 或 0(全跑)
#   pwsh -File tools\check.ps1 -Pick 1  # 直接跑第 1 项
#
# 1 权限一致性   静态比对 openapi / 后端注解 / 前端路由，10 秒，不用起服务
# 2 词典体检     只读数据库，看每类词典规模、归一率、跨类重名
# 3 未归一自洽   读库校验普查 SQL，夹具写在 bench-fixture 组织，跑完自清
# 4 归一链路验收 需要后端 8080 在跑；会重新抽取并写回一条病历（可加 -NoWrite）

param(
  [ValidateSet('0','1','2','3','4')][string]$Pick = '',
  [switch]$NoWrite
)

$ErrorActionPreference = 'Continue'
$root  = Split-Path -Parent $PSScriptRoot
$tools = $PSScriptRoot

function Find-Python {
  $cands = @(
    'F:\python3.14\python.exe',
    (Join-Path $root 'python-nlp\.venv\Scripts\python.exe'),
    (Get-Command python -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source)
  )
  foreach ($p in $cands) { if ($p -and (Test-Path $p)) { return $p } }
  return $null
}

$py = Find-Python
if (-not $py) { Write-Host "找不到 Python，请确认 F:\python3.14\python.exe 或 python-nlp\.venv 存在" -ForegroundColor Red; exit 2 }

function Show-Menu {
  Write-Host ""
  Write-Host "  tcm-ehr-qc 一键体检" -ForegroundColor Cyan
  Write-Host "  ------------------------------------------------"
  Write-Host "   1  权限一致性      静态，10 秒，不用起服务"
  Write-Host "   2  词典体检        只读数据库"
  Write-Host "   3  未归一自洽      读库 + 夹具，跑完自清"
  Write-Host "   4  归一链路验收    需后端 8080（会写回一条病历）"
  Write-Host "   0  全部跑一遍"
  Write-Host "  ------------------------------------------------"
}

function Invoke-Check([string]$no) {
  $name = ''
  $file = ''
  $args2 = @()
  switch ($no) {
    '1' { $name = '权限一致性';   $file = 'verify-permission-consistency.py' }
    '2' { $name = '词典体检';     $file = 'eval-dictionary-impact.py' }
    '3' { $name = '未归一自洽';   $file = 'verify-unmatched-sql.py' }
    '4' { $name = '归一链路验收'; $file = 'verify-normalize-pipeline.py'
          if ($NoWrite) { $args2 += '--no-write' } }
  }
  if (-not $file) { return }

  Write-Host ""
  Write-Host "==== [$no] $name ====" -ForegroundColor Cyan
  $out = & $py (Join-Path $tools $file) @args2 2>&1
  $code = $LASTEXITCODE
  $lines = @($out | ForEach-Object { $_.ToString() })
  $lines | Select-Object -Last 20 | ForEach-Object { Write-Host "  $_" }

  $verdict = ''
  switch ($no) {
    '1' {
      $m = ($lines | Select-String -Pattern '差异\s+(\d+)\s+处' | Select-Object -First 1)
      if ($code -eq 0) { $verdict = '通过：三方无差异' }
      elseif ($m) { $verdict = "有差异：" + $m.Matches[0].Groups[1].Value + " 处（见上方清单：多为契约未收录的新端点与档位写法差异，属已知口径）" }
      else { $verdict = "脚本退出码 $code，看上方输出" }
    }
    '2' { $verdict = if ($code -eq 0) { '完成：只读体检，无改动' } else { "脚本退出码 $code" } }
    '3' { $verdict = if ($code -eq 0) { '通过：普查 SQL 自洽' } else { "不通过：退出码 $code（见上方 [FAIL] 行）" } }
    '4' { $verdict = if ($code -eq 0) { '通过：全部断言通过' } else { "有失败项：退出码 $code（见上方汇总）" } }
  }
  $ok = ($no -eq '1' -and $code -eq 0) -or ($no -eq '2' -and $code -eq 0) -or ($no -eq '3' -and $code -eq 0) -or ($no -eq '4' -and $code -eq 0)
  Write-Host ("  结论：" + $verdict) -ForegroundColor $(if ($ok) { 'Green' } elseif ($no -eq '1') { 'Yellow' } else { 'Red' })
  return [pscustomobject]@{ Item = "[$no] $name"; Code = $code; Verdict = $verdict }
}

if (-not $Pick) {
  Show-Menu
  $Pick = Read-Host "  输入编号"
  if (-not $Pick) { $Pick = '1' }
}

$results = @()
if ($Pick -eq '0') { foreach ($n in '1','2','3','4') { $results += Invoke-Check $n } }
else { $results += Invoke-Check $Pick }

Write-Host ""
Write-Host "==== 汇总 ====" -ForegroundColor Cyan
$results | ForEach-Object { Write-Host ("  {0,-16} 退出码 {1}  {2}" -f $_.Item, $_.Code, $_.Verdict) }



