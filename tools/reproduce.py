# -*- coding: utf-8 -*-
"""双击 一键体检.bat 就会跑这个脚本。

它把提交材料里出现的数字，逐项用仓库里的真实文件与真实库重新数一遍：
  · 离线项：数测试方法、数建库表、数接口、数评测语料行数（几秒钟）
  · 数据库项：连本地 MySQL 数 records 表、统计归一护栏的旁证口径（需要库已启动）
  · 抽取项：调 python-nlp/tools/eval_labeled.py 在 999 条真实病历上算脉象召回、
    整条全覆盖、含脉零抽取（本地规则，约 2 秒）

唯一不自动算的是「可疑映射 19 条」：那是人工逐条复核的残留，旧判据已经被替换，
重算要检出旧实现重放；脚本只把它标成人工复核项，并指向 tools/suspect_mapping.sql
这份候选清单（长度判据能筛出样本，但筛不出谁对谁错）。

结果打印在窗口里，同时写一份 复现结果.html 并自动打开。
"""
import argparse
import datetime
import html
import json
import os
import re
import shutil
import subprocess
import sys
import webbrowser

if hasattr(sys.stdout, 'reconfigure'):
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')


def find_root(start):
    d = os.path.abspath(start)
    while d and d != os.path.dirname(d):
        if os.path.exists(os.path.join(d, 'database-init.sql')):
            return d
        d = os.path.dirname(d)
    return None


def count_tests(root):
    """按 Maven 默认跑批口径计数：`*IT.java` 需真实库，surefire 已 exclude，不计入。"""
    base = os.path.join(root, 'java-backend', 'src', 'test')
    files, methods = 0, 0
    for dirpath, _, names in os.walk(base):
        for n in names:
            if n.endswith('Test.java'):
                files += 1
                if n.endswith('IT.java'):
                    continue
                with open(os.path.join(dirpath, n), encoding='utf-8', errors='ignore') as f:
                    methods += len(re.findall(r'@Test\b', f.read()))
    return files, methods


def count_tables(root):
    path = os.path.join(root, 'database-init.sql')
    with open(path, encoding='utf-8', errors='ignore') as f:
        text = f.read()
    names = re.findall(r'CREATE TABLE IF NOT EXISTS\s+`?([a-z][a-z0-9_]*)`?', text, re.I)
    return len(set(names))


def count_api(root):
    path = None
    for n in os.listdir(os.path.join(root, 'docs')):
        if 'openapi' in n.lower() and n.lower().endswith(('.yaml', '.yml')):
            path = os.path.join(root, 'docs', n)
            break
    if not path:
        return 0, 0
    with open(path, encoding='utf-8', errors='ignore') as f:
        lines = f.readlines()
    paths = sum(1 for l in lines if re.match(r'^  /', l))
    ops = sum(1 for l in lines if re.match(r'^    (get|post|put|delete|patch):', l))
    return paths, ops


def count_lines(path):
    if not os.path.exists(path):
        return 0
    with open(path, encoding='utf-8', errors='ignore') as f:
        return sum(1 for _ in f)


def find_mysql():
    cands = [r'D:\mysql\bin\mysql.exe', r'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe']
    for c in cands:
        if os.path.exists(c):
            return c
    which = shutil.which('mysql')
    return which


def find_python(root):
    """优先用 python-nlp 的虚拟环境，解释器缺失时退回当前进程的解释器。"""
    venv = os.path.join(root, 'python-nlp', '.venv', 'Scripts', 'python.exe')
    if os.path.exists(venv):
        return venv
    if os.path.exists(venv.replace('Scripts', 'bin')):
        return venv.replace('Scripts', 'bin')
    return sys.executable


def run_labeled(root):
    """调 eval_labeled.py 在 999 条真实病历上跑抽取，返回三项指标。

    返回 (data, err)：data 为脚本末行 JSON 解析后的 dict，失败时 data 为 None。
    """
    tool = os.path.join(root, 'python-nlp', 'tools', 'eval_labeled.py')
    data_file = os.path.join(root, 'python-nlp', 'tests', 'fixtures', 'eval_db1000.jsonl')
    if not (os.path.exists(tool) and os.path.exists(data_file)):
        return None, '缺少 eval_labeled.py 或评测语料'
    try:
        out = subprocess.run(
            [find_python(root), tool, '--root', os.path.join(root, 'python-nlp'),
             '--data', data_file],
            capture_output=True, text=True, timeout=900, encoding='utf-8', errors='replace')
    except Exception as e:
        return None, f'运行失败：{e.__class__.__name__}'
    if out.returncode != 0:
        err = (out.stderr or '').strip().splitlines()
        return None, '运行失败：' + (err[-1][:60] if err else '未知原因')
    for line in reversed((out.stdout or '').strip().splitlines()):
        line = line.strip()
        if line.startswith('{') and line.endswith('}'):
            try:
                return json.loads(line), ''
            except json.JSONDecodeError:
                continue
    return None, '输出里没有找到指标 JSON'


def ratio(num, den):
    """子句召回 / 整条覆盖率：百分数保留 1 位，与材料同一写法。"""
    return '0.0%' if not den else f'{num * 100.0 / den:.1f}%'


def query_records():
    exe = find_mysql()
    if not exe:
        return None, '没找到 mysql 客户端'
    try:
        out = subprocess.run(
            [exe, '-uroot', '-p123456', '-N', '-B', '-e', 'SELECT COUNT(*) FROM tcm_ehr.records'],
            capture_output=True, text=True, timeout=8, encoding='utf-8', errors='ignore')
    except Exception as e:
        return None, f'连接失败：{e.__class__.__name__}'
    if out.returncode != 0:
        err = (out.stderr or '').strip().splitlines()
        return None, '连接失败：' + (err[-1] if err else '未知原因')
    val = (out.stdout or '').strip().splitlines()
    return (int(val[-1]) if val and val[-1].isdigit() else None), ''


def width(s):
    return sum(2 if ord(ch) > 127 else 1 for ch in s)


def pad(s, n):
    return s + ' ' * max(0, n - width(s))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--root', default=None)
    ap.add_argument('--no-open', action='store_true')
    args = ap.parse_args()

    root = args.root or find_root(os.path.dirname(os.path.abspath(__file__)))
    if not root:
        print('找不到项目根目录（需要 database-init.sql）。请把本程序放回提交材料目录再运行。')
        return 2

    files, methods = count_tests(root)
    tables = count_tables(root)
    paths, ops = count_api(root)
    n999 = count_lines(os.path.join(root, 'python-nlp', 'tests', 'fixtures', 'eval_db1000.jsonl'))
    n500 = count_lines(os.path.join(root, 'python-nlp', 'tests', 'fixtures', 'eval_real500.jsonl'))

    rows = [
        ('后端测试类', '108', str(files), 'java-backend/src/test'),
        ('后端测试方法', '665', str(methods), '按 @Test 计数，不含 *IT 类'),
        ('建库表', '18', str(tables), 'database-init.sql'),
        ('接口路径', '91', str(paths), 'docs/*openapi*.yaml'),
        ('接口操作', '102', str(ops), 'get/post/put/delete/patch'),
        ('抽取评测语料', '999', str(n999), 'eval_db1000.jsonl 行数'),
        ('模板对照语料', '500', str(n500), 'eval_real500.jsonl 行数'),
    ]

    cnt, why = query_records()
    if cnt is None:
        rows.append(('在库病历', '34182', '跳过', (why or 'MySQL 未启动') + '；用管理员启动 MySQL94 后重跑'))
    else:
        rows.append(('在库病历', '34182', str(cnt), 'SELECT COUNT(*) FROM records'))

    # 抽取指标：在 999 条真实病历上现跑，子句召回与整条覆盖率按分子/分母算
    labeled, label_err = run_labeled(root)
    if labeled is None:
        for name, expect in (('脉象标注召回', '81.5%'), ('脉象整条全覆盖', '66.2%'), ('含脉病历零抽取', '1 条')):
            rows.append((name, expect, '跳过', label_err))
    else:
        p_hit, p_exp = (int(x) for x in labeled['脉象标注召回'].split('/'))
        f_hit, f_total = (int(x) for x in labeled['脉象整条全覆盖'].split('/'))
        rows.append(('脉象标注召回', '81.5%', ratio(p_hit, p_exp),
                     f'eval_labeled.py：{p_hit}/{p_exp} 子句'))
        rows.append(('脉象整条全覆盖', '66.2%', ratio(f_hit, f_total),
                     f'eval_labeled.py：{f_hit}/{f_total} 份病历'))
        rows.append(('含脉病历零抽取', '1 条', f'{labeled["含脉零抽取"]} 条',
                     f'eval_labeled.py：原文含「脉」但未抽出脉象，共 {labeled["病历数"]} 份'))

    # 归一护栏：19 条是人工逐条复核的残留，长度判据只能筛出候选、不能替代核对，故不给自动数
    guard = ('可疑映射条数', '19 条', '人工复核项',
             '护栏改造后逐条核对得出，旧判据已替换、重算需检出旧实现重放；'
             'tools/suspect_mapping.sql 可列出需人工扫一眼的候选样本，其行数不是错映射数')

    slow = [
        ('脉象标注召回', '81.5%', 'python-nlp/tools/eval_labeled.py（新旧两版各跑一次，约 10 分钟）'),
        ('脉象整条全覆盖', '66.2%', '同上，按病历计数'),
        ('含脉病历零抽取', '1 条', '同上，统计零抽取病历数'),
        ('可疑映射条数', '19 条', '历史实验值（未加护栏时 1601 条）：材料正文记录，脚本不复算；改词典后按同样口径重跑实验'),
    ]

    ok_count = sum(1 for r in rows if r[2] == r[1])
    bad_count = sum(1 for r in rows if r[2] not in (r[1], '跳过'))

    print('')
    print('  tcm-ehr-qc 数据复现核对    ' + datetime.datetime.now().strftime('%Y-%m-%d %H:%M:%S'))
    print('  项目根目录：' + root)
    print('  ' + '-' * 74)
    print('  ' + pad('指标', 18) + pad('材料值', 10) + pad('实测值', 10) + '状态 / 说明')
    for name, expect, got, src in rows:
        mark = 'OK' if got == expect else ('跳过' if got == '跳过' else '不一致')
        print('  ' + pad(name, 18) + pad(expect, 10) + pad(got, 10) + mark + '  ' + src)
    print('  ' + '-' * 74)
    print(f'  一致 {ok_count} / {len(rows)} 项' + (f'，不一致 {bad_count} 项' if bad_count else ''))
    print('')
    print('  归一护栏：可疑映射（人工复核项）')
    print('  · ' + pad(guard[0], 16) + pad('材料 ' + guard[1], 12) + guard[2])
    print('    ' + guard[3])

    report = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '复现结果.html')
    report = os.path.abspath(report)
    tr = ''.join(
        '<tr class="%s"><td>%s</td><td>%s</td><td>%s</td><td>%s</td></tr>' % (
            'ok' if g == e else ('skip' if g == '跳过' else 'bad'),
            html.escape(n), html.escape(e), html.escape(g), html.escape(s))
        for n, e, g, s in rows)
    tr_guard = '<tr class="todo"><td>%s</td><td>%s</td><td>%s</td><td>%s</td></tr>' % (
        html.escape(guard[0]), html.escape(guard[1]), html.escape(guard[2]), html.escape(guard[3]))
    doc = f"""<!doctype html><meta charset="utf-8"><title>数据复现结果</title>
<style>
body{{font-family:"Microsoft YaHei",sans-serif;margin:40px;color:#222}}
h1{{font-size:20px}} h2{{font-size:15px;margin-top:28px}} p{{color:#555;font-size:13px}}
table{{border-collapse:collapse;margin-top:12px;font-size:13px}}
th,td{{border:1px solid #ccc;padding:6px 12px;text-align:left}}
th{{background:#f5f5f5}} tr.ok td:nth-child(3){{color:#1a7f37;font-weight:600}}
tr.bad td:nth-child(3){{color:#c62828;font-weight:600}}
tr.skip td:nth-child(3){{color:#8a6d3b}} tr.todo td:nth-child(3){{color:#555}}
code{{font-family:Consolas,monospace;font-size:12px}}
</style>
<h1>数据复现结果</h1>
<p>运行时间：{datetime.datetime.now().strftime('%Y-%m-%d %H:%M:%S')}　项目根目录：{html.escape(root)}</p>
<p>一致 {ok_count} / {len(rows)} 项。抽取指标由 python-nlp/tools/eval_labeled.py 在本机现跑；口径与边界见 tools/reproduce.py 顶部说明与项目文档。</p>
<table><tr><th>指标</th><th>材料值</th><th>实测值</th><th>出处 / 说明</th></tr>{tr}</table>
<h2>归一护栏：可疑映射（人工复核项）</h2>
<p>材料里「可疑映射 19 条」是护栏改造后人工逐条复核的残留，脚本不复算：旧判据已被替换，重算要检出旧实现重放。同表给出 <code>tools/suspect_mapping.sql</code> 的候选清单入口，行数是候选样本数，不是错映射数。</p>
<table><tr><th>指标</th><th>材料值</th><th>复现方式</th><th>说明</th></tr>{tr_guard}</table>
"""
    with open(report, 'w', encoding='utf-8', newline='\n') as f:
        f.write(doc)
    print('  报告已写入：' + report)
    if not args.no_open:
        webbrowser.open('file:///' + report.replace('\\', '/'))
    return 0 if bad_count == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
