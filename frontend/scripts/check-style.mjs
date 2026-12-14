/**
 * 代码与注释纪律自查（零依赖，`node scripts/check-style.mjs`）。
 *
 * 守两件事：
 *   1. 注释只描述代码现在做什么：不出现「原实现 / 原写法 / 此前 / 原先 / 原本 / 实测 / 根因」这类与过去的对比叙述，
 *      也不出现「批次 12 / P1-3 / 方案 A / （用户：…）/ 第三轮」这类工单号与用户批注。
 *   2. Java 里不内联全限定类名：先 import，再用短名。
 *
 * 规则写死的理由：这些都是评审反复打回的点，交给机器守比人眼扫 500 处注释可靠。
 * 需要放行某一行时，在该行注释末尾写 style-allow，脚本会跳过它。
 */

import { readdirSync, readFileSync, statSync } from 'node:fs'
import { extname, join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'

const FRONTEND_ROOT = fileURLToPath(new URL('..', import.meta.url))
const PROJECT_ROOT = fileURLToPath(new URL('../..', import.meta.url))

/** 扫哪些目录：前端源码、后端 Java 源码、后端资源（建表脚本与迁移）、NLP 与工具脚本 */
const SCAN_TARGETS = [
  { dir: join(FRONTEND_ROOT, 'src'), exts: ['.vue', '.js', '.css'] },
  { dir: join(PROJECT_ROOT, 'java-backend', 'src'), exts: ['.java', '.sql'] },
  { dir: join(PROJECT_ROOT, 'python-nlp', 'app'), exts: ['.py'] },
  { dir: join(PROJECT_ROOT, 'python-nlp', 'tests'), exts: ['.py'] },
  { dir: join(PROJECT_ROOT, 'python-nlp', 'scripts'), exts: ['.py'] },
  { dir: join(PROJECT_ROOT, 'tools'), exts: ['.py'] }
]

/** 仓库根目录与模块根目录下的单文件（建库脚本、pom 不在任何源码目录里） */
const SCAN_FILES = [
  join(PROJECT_ROOT, 'database-init.sql'),
  join(PROJECT_ROOT, 'java-backend', 'pom.xml')
]

/** 注释里不许出现的「对比过去」与「工单编号」 */
const FORBIDDEN_COMMENT = [
  { re: /原实现|原写法|原来|原先|原本|此前|早先|先前|改前|旧稿|老版|旧实现/, why: '注释不要写与过去实现的对比' },
  { re: /改造前|改造后|审查报告|实测|根因|踩坑|之前是|已改为|改成了|现在改为|会变成/, why: '注释不要写变更史与实测口吻' },
  { re: /批次\s*\d|批\s*\d+(?:-\d+)?\s*(?:[：:·]|起)|P[0-9]-[0-9]|方案\s*[A-Da-d]|第[一二三四五六七八九十0-9]+轮|\bV\d+：/, why: '注释不要写工单号 / 批次号 / 版本标签 / 方案代号 / 轮次' },
  { re: /工单|需求单/, why: '注释不要写工单口吻' },
  { re: /[（(]\s*用户[：批反截要指「）]|[（(]\s*用户\s*[）)]|[（(]\s*用户已|[（(]\s*用户要求|[（(]\s*用户指出/, why: '注释不要保留用户批注' },
  { re: /已整段删除|整段删掉/, why: '注释不要写「删掉」这类变更史' },
  { re: /20\d\d-\d{2}-\d{2}/, why: '注释不要写日期，只描述代码现在做什么' }
]

/** Java 里出现这些全限定名前缀视为内联（import 行除外） */
const INLINE_FQCN = /(?<![\w.])(java\.(?:util|time|io|math|nio)\.[A-Z]|org\.springframework\.[\w.]+\.[A-Z]|com\.baomidou\.[\w.]+\.[A-Z]|com\.tcm\.ehr\.[\w.]+\.[A-Z])/

/** 判断一行是不是注释行（Java / Vue / CSS / JS / Python 的写法） */
function isCommentLine(line, isPy) {
  const t = line.trim()
  if (isPy) return t.startsWith('#')
  return (
    t.startsWith('//') ||
    t.startsWith('/*') ||
    t.startsWith('*') ||
    t.startsWith('<!--') ||
    t.includes('<!--')
  )
}

/**
 * 逐行标注「这一行在不在块注释里」。
 * 块注释的续行不一定以 * 开头（CSS 里常见顶格写文字），只看行首会漏检，
 * 所以要按 `/* … *\/` 与 `<!-- … -->` 的开合状态判断。
 */
function markCommentLines(lines, isPy, isSql) {
  let inBlock = false
  let inHtml = false
  return lines.map((line) => {
    const t = line.trim()
    const wasInComment = inBlock || inHtml
    const isLineComment = t.startsWith('//')
    // 处理块注释的开合：先看本行是否关闭，再决定后续状态
    if (inBlock) {
      if (line.includes('*/')) inBlock = false
      return true
    }
    if (inHtml) {
      if (line.includes('-->')) inHtml = false
      return true
    }
    if (isPy) return t.startsWith('#')
    // SQL 的整行注释只有 `--` 与 `#`：行内的 `/*` 不算开块（种子 INSERT 里的路径、注释字面量常见）
    if (isSql && (t.startsWith('--') || t.startsWith('#'))) return true
    if (isLineComment) return true
    const openC = line.indexOf('/*')
    const openH = line.indexOf('<!--')
    if (openC >= 0 && line.indexOf('*/', openC + 2) < 0) inBlock = true
    if (openH >= 0 && line.indexOf('-->', openH + 4) < 0) inHtml = true
    return isCommentLine(line) || openC >= 0 || openH >= 0 || wasInComment
  })
}

function walk(dir, exts, out = []) {
  for (const name of readdirSync(dir)) {
    if (name === 'node_modules' || name === 'dist' || name === '.git') continue
    const full = join(dir, name)
    const st = statSync(full)
    if (st.isDirectory()) {
      walk(full, exts, out)
    } else if (exts.includes(extname(name))) {
      out.push(full)
    }
  }
  return out
}

const problems = []

/** 待检查文件清单：目录扫描结果 + 根目录单文件 */
const FILES = []
for (const target of SCAN_TARGETS) {
  FILES.push(...walk(target.dir, target.exts))
}
FILES.push(...SCAN_FILES)

for (const file of FILES) {
  const rel = relative(PROJECT_ROOT, file).replace(/\\/g, '/')
  const isJava = file.endsWith('.java')
  const isPy = file.endsWith('.py')
  const lines = readFileSync(file, 'utf8').split(/\r?\n/)
  const commentFlags = markCommentLines(lines, isPy, file.endsWith('.sql'))
  lines.forEach((line, i) => {
    if (line.includes('style-allow')) return
    // 1. 注释纪律（只查注释行，代码里的同名字符串不算）
    if (commentFlags[i]) {
      for (const rule of FORBIDDEN_COMMENT) {
        if (rule.re.test(line)) {
          problems.push({ file: rel, line: i + 1, text: line.trim(), why: rule.why })
          break
        }
      }
    }
    // 2. Java 内联全限定名（import 行本来就该是全限定名）
    if (isJava && !line.trim().startsWith('import ') && INLINE_FQCN.test(line)) {
      problems.push({ file: rel, line: i + 1, text: line.trim(), why: 'Java 先 import 再用短名，不内联全限定类名' })
    }
  })
}

if (problems.length === 0) {
  console.log('[check-style] 通过：注释与 Java import 纪律无违规')
} else {
  console.error(`[check-style] 发现 ${problems.length} 处违规：`)
  for (const p of problems) {
    console.error(`  ${p.file}:${p.line}  ${p.why}\n    ${p.text}`)
  }
  process.exitCode = 1
}
