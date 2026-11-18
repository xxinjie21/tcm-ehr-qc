<template>
  <!-- 词典管理页：按术语类型（疾病 / 证候 / 症状 / 中药 / 方剂 / 舌象 / 脉象 / 病因）查看与维护。
       页签：词典查询（组内 / 系统默认两档，组员只读）/ 归档版本（组长可回滚）。
       2026-11-18 精简方案：提案域整体下线 —— 组员只读，组长与管理员在本页
       单条增删改（含 AI 补词建议），批量写入走页头「批量导入」；原「词典维护」
       中间页已融合进本页与导入页，每次写入都会留一份归档快照。 -->
  <div class="dict-page">
    <!-- 页头：一句话交代两个页签各自管什么，避免新用户对着名词猜。
         页签划分依据是「谁能改」：词典查询=浏览 + 单条维护；归档版本=历史与回滚。 -->
    <div class="dict-guide">
      <span class="dg-item"><b>词典查询</b>按归一取词层显示；切成单层后可增删改</span>
      <span class="dg-item"><b>归档版本</b>历史快照，可回滚</span>
      <!-- 归一词典层是全站唯一入口，就在这一行末尾：点开可对 8 类术语词典各选一层，
           保存进组织规则集（normalization.dictScopes），刷新后保持。
           按钮文字带当前层名，所以它同时是状态显示，页面上不再另摆一排 radio。 -->
      <!-- 术语类型筛选器（2026-11-17 用户指令「上下两行合并一下」）：
           原为引导条下方独占一行（约 40px），把「范围」与「类型」拆成两层读。
           类型是**全局过滤**（切类型后三个页签的数据都跟着换）、不是页面导航，
           因此仍用 radio-group 而不是页签，只把这一行并回引导条内、与右侧按钮组一起靠右。 -->
      <div class="dg-types">
        <span class="dh-label">术语类型</span>
        <el-radio-group v-model="typeKey" size="small" aria-label="术语类型">
          <el-radio-button v-for="t in TYPE_OPTIONS" :key="t.value" :value="t.value">
            {{ t.label }}
          </el-radio-button>
        </el-radio-group>
      </div>
      <!-- 批量导入：文件解析预检 + 合并/整层替换都在那一页（2026-11-18 融合：
           原「词典维护」中间页已撤 —— 查看/单条增删改/导出/归档回滚本页都有，
           它只剩批量导入一个独有入口，没必要多一层跳转）。组员没有写权限，不显示。 -->
      <el-button v-if="canWrite" class="dg-action" size="small" plain
        @click="$router.push({ path: '/dictionary/import', query: { type: typeKey } })">
        批量导入
      </el-button>
      <el-button class="dg-action" size="small" plain @click="openLayerDialog">
        归一词典层：{{ scopeLabel }}
      </el-button>
    </div>

    <!-- 术语查询：按当前类型 + 关键字模糊匹配（标准词与别名都参与匹配） -->
    <el-tabs v-model="tab" class="dict-tabs">

    <el-tab-pane label="词典查询" name="baseline">
    <PanelCard :title="`词典查询（${typeLabel(typeKey)}）`" class="q-card">
      <div class="search-row">
        <!-- 只给 placeholder 的搜索框没有无障碍名称，补 aria-label
             （Chrome 的「No label associated with a form field」检查不认 placeholder） -->
        <el-input
          v-model="keyword"
          aria-label="术语查询"
          placeholder="输入术语或别名关键字，模糊匹配"
          clearable
          style="width: 320px"
          @keyup.enter="loadTerms()"
        />
        <el-button type="primary" :loading="loadingTerms" @click="loadTerms()">查 询</el-button>
        <span class="tip">
          共 {{ total }} 条<template v-if="versionLabel"> · 版本 {{ versionLabel }}</template>
        </span>
        <!-- 导出只在"组内"档给：导系统默认层等于把全站的初始词典带走，没必要开放 -->
        <el-button v-if="canWrite && viewScope === 'org'" size="small" plain
          :loading="exporting" @click="doExport">导出本组</el-button>
      </div>
      <!-- 高度随分页大小联动（表头 40 + 每行 40 × 当前页大小 + 余量 8）：
           固定高度的目的是「选了多少条/页就能看到多少行」——当前页整页铺开，不再有隐藏行。
           原公式按 32px 估算，而本表未加 size="small"（表头与行高实测均为 40px），
           于是 20 条/页只放得下 16 行、表格内部仍滚 160px（M23 复测 2026-10-06 未过）。
           每页条数可调（20~200），行数多时由页面自身滚动 -->
        <!-- P0-3：去掉 v-loading 遮罩（它把表头与上一页术语一起盖住了）。
             加载中由下方 #empty 的 EmptyState 渲染骨架屏，表头保持可见 -->
      <!-- 等高链：术语表吃满卡内剩余高度（原 :max-height 随每页条数硬算，
           选少了卡底仍空一块）。height="100%"，当前页整铺开、行多时表体内滚 -->
      <div class="fill-table">
        <el-table :data="terms" border stripe height="100%">
          <!-- 空态解释「为什么空、怎么才有内容」：走下方 #empty 插槽；:empty-text 是死代码已删 -->
          <!-- 2026-11-17：术语列与别名列比例调整。原来术语列只有 min-width 240、别名列没设宽度，
               el-table 把多余宽度全给了术语列（实测术语 670 / 别名 230），一条标准词占半屏，
               而需要横向铺开的别名标签被挤成三行。现术语收窄到 220、别名给足 320。 -->
          <el-table-column prop="standardTerm" label="标准术语" min-width="220" />
        <el-table-column label="别名" min-width="320">
          <template #default="{ row }">
            <el-tag
              v-for="a in row.aliases"
              :key="a"
              size="small"
              effect="plain"
              style="margin-right: 6px"
            >{{ a }}</el-tag>
            <!-- 空值与「别名」列统一写 —（原「无」），空列语义只有一种 -->
            <span v-if="!row.aliases?.length" class="tip">—</span>
          </template>
        </el-table-column>
        <!-- 单条维护：只有组长/管理员看得到。改一个词不再重建整层索引，
             也不再把改动变成一条待审核提案（提案域已下线）。 -->
        <el-table-column v-if="canEditHere" label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button link type="danger" size="small" @click="removeTerm(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <!-- P5.8：空态必须解释「为什么空 / 怎么才有内容」；加载失败与真为空分开 -->
          <EmptyState
            :failed="termsFailed"
            :loading="loadingTerms"
            loading-text="正在查询术语…"
            :text="emptyText"
            @retry="loadTerms(true)"
          />
        </template>
      </el-table>
      </div>
      <!-- 分页：词典已从演示的十几条涨到上千条（如疾病 1357、证候 2080），
           一次全量渲染会卡且无法定位，故按页浏览 -->
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="size"
        :page-sizes="PAGE_SIZES_WIDE"
        :total="total"
        layout="total, sizes, prev, pager, next, jumper"
        style="margin-top: var(--sp-3); justify-content: flex-end"
        @current-change="loadTerms(false)"
        @size-change="handleSizeChange"
      />
      <!-- 行内新增：沿用原「我的词典」页的做法（标准词 + 别名 + 加入），
           差别只是"加入"当场写库（只写一条，不重建整层），不再攒在本地等保存。 -->
      <div v-if="canEditHere" class="rv-add">
        <el-input v-model="newTerm" placeholder="标准词" style="width: 150px" size="small"
          @keyup.enter="addTermInline" />
        <el-input v-model="newAliases" placeholder="别名，多个用「、」分隔（可选）"
          style="width: 230px" size="small" @keyup.enter="addTermInline" />
        <el-button size="small" :loading="adding" :disabled="!newTerm.trim()"
          @click="addTermInline">加入词典</el-button>
        <!-- AI 补词建议（原「词典维护」页功能，融合进本页）：拿不准一个词该
             「新建标准词」还是「挂到已有标准词当别名」时先让 AI 判一遍。
             采纳后只回填输入框，不直接入库 —— 仍由人工核对。 -->
        <el-button size="small" type="primary" plain :loading="suggestLoading"
          :disabled="!addSuggestWords.length" @click="askAddSuggest">AI 建议</el-button>
        <span class="tip">加入后立即生效（写入组内词典并同步索引）</span>
      </div>

      <!-- AI 建议结果：只出候选、不落库。字段与批量导入页的建议面板一致
           （原文 / 建议动作 / 标准词 / 依据），采用后回填输入框，人工核对再入库。 -->
      <div v-if="canEditHere && suggestions.length" class="ai-suggest">
        <div class="as-head">
          <span class="as-title">AI 补词建议（{{ suggestions.length }} 条）</span>
          <span class="tip">{{ suggestNote }}</span>
        </div>
        <el-table :data="suggestions" border size="small" max-height="320">
          <el-table-column prop="original" label="原文" min-width="120" />
          <el-table-column label="建议动作" width="120">
            <template #default="{ row }">
              <el-select v-model="row.action" size="small">
                <el-option label="挂别名" value="alias" />
                <el-option label="新建标准词" value="new" />
                <el-option label="忽略" value="ignore" />
                <el-option label="待判断" value="unknown" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="标准词" min-width="150">
            <template #default="{ row }">
              <el-input
                v-model="row.standardTerm"
                size="small"
                :disabled="row.action === 'ignore' || row.action === 'unknown'"
                placeholder="填标准词"
              />
            </template>
          </el-table-column>
          <el-table-column label="依据" min-width="220">
            <template #default="{ row }">
              <span class="as-reason">{{ row.reason || '—' }}</span>
              <el-tag v-if="row.source === 'model'" size="small" type="warning"
                effect="plain" class="as-tag">AI 生成</el-tag>
              <el-tag v-else-if="row.source === 'dict'" size="small" effect="plain" class="as-tag">
                词表命中
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <div class="as-foot">
          <el-button size="small" type="primary" :disabled="!confirmable.length" @click="applyAddSuggest">
            采用结果（{{ confirmable.length }} 条）
          </el-button>
          <el-button size="small" @click="suggestions = []">关闭</el-button>
          <span class="tip">采用后会填回上方输入框，核对无误再点「加入词典」</span>
        </div>
      </div>
    </PanelCard>

    <!-- 术语库导入：Excel / CSV / JSON 覆盖入库（导入前自动备份） -->

    <!-- ============================================================ 批次17：提案 + 归档 -->
    <!-- 原「版本回滚」面板已移除：dictionary_backups 表废弃，回滚改为
         「基于归档版本生成提案 → 组长审核」，历史列表改为「归档版本」。 -->
    </el-tab-pane>

    <el-tab-pane label="归档版本" name="archives">
    <PanelCard title="归档版本" class="arch-card">
      <div class="rv-row">
        <el-button size="small" :loading="archivesLoading" @click="loadArchives">刷新归档</el-button>
        <!-- 本地草稿迁移（原「词典维护」页功能，融合进本页）：旧版 dict.local.* 草稿
             只写归档快照留痕，不覆盖当前词典。没有草稿时不显示这颗按钮。 -->
        <el-button v-if="canWrite && draftCount" size="small" :loading="migrating"
          @click="migrateDrafts">迁移本地草稿（{{ draftCount }}）</el-button>
        <span class="tip">
          每次写入（导入 / 单条编辑 / 草稿迁移）都会留一份快照。正式快照保留最近 {{ MAX_SNAPSHOTS }} 份，
          单条编辑与草稿迁移各保留 10 份且分开计数（不会互相挤掉）；版本元信息永久保留。
          <template v-if="archives.length">
            当前可用快照 <b>{{ snapshotCount }}</b> 份（正式类对比 {{ MAX_SNAPSHOTS }} 份上限<template
              v-if="archiveFull">，已达上限</template>）。
          </template>
        </span>
      </div>
      <div class="fill-table">
        <el-table :data="archives" border size="small" height="100%"
          empty-text="暂无归档版本。基线第一次变更后会自动生成">
        <el-table-column prop="versionNo" label="版本" width="80" />
        <!-- 来源列（原「词典维护」页有、本页缺）：proposal_id 列在精简后承载来源标记 -->
        <el-table-column label="来源" width="110">
          <template #default="{ row }">{{ sourceLabel(row.proposalId) }}</template>
        </el-table-column>
        <el-table-column label="词条数" width="90">
          <template #default="{ row }">{{ row.termCount ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="合并时间" min-width="160">
          <template #default="{ row }">{{ fmtTime(row.mergeTime) }}</template>
        </el-table-column>
        <el-table-column prop="mergeUserId" label="合并人" width="120" />
        <el-table-column prop="comment" label="备注" min-width="140" show-overflow-tooltip />
        <el-table-column label="快照" width="100">
          <template #default="{ row }">
            <el-tooltip v-if="willBePurged(row)" content="正式快照已达 5 份上限，下一次正式写入会清理这一份（版本元信息保留）">
              <el-tag size="small" type="warning" effect="plain">将被清理</el-tag>
            </el-tooltip>
            <el-tag v-else-if="row.snapshotPresent" size="small" type="success" effect="plain">可用</el-tag>
            <el-tooltip v-else content="快照已被分组限额清理，仅保留版本元信息，无法用于回滚">
              <el-tag size="small" type="info" effect="plain">已清理</el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column v-if="canWrite" label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button link type="warning" size="small" :disabled="!row.snapshotPresent"
              @click="doRollback(row)">回滚</el-button>
          </template>
        </el-table-column>
      </el-table>
      </div>
    </PanelCard>
    </el-tab-pane>
    </el-tabs>

    <!-- 归一词典层 —— 全站唯一入口（页头引导条那一行的那颗按钮）。
         弹窗里对 8 类术语词典**逐个**选归一取词层，每类各记各的（scopeByType），互不影响；
         保存写进组织规则集 normalization.dictScopes，刷新后保持。 -->
    <el-dialog
      v-model="layerDialog"
      class="layer-dialog"
      title="归一取词层（按术语类型设置）"
      width="min(1000px, 94vw)"
      top="6vh"
    >
      <!-- 一、先说清这份配置到底管什么 -->
      <div class="ld-answer">
        这里选的是<b>归一实际使用哪份词典</b>（不只是查看）：保存后立即持久化，
        新抽取/重跑的归一按新口径取词；已抽取的病历要重跑归一才会更新。
      </div>
      <!-- 二、各类逐个调控。每一行的档位是独立的：把「症状」切成仅组内，不影响「中药」 -->
      <div class="ld-note">
        <b>三档口径</b>：并集（系统默认 ∪ 组内，默认）/ 仅系统默认 / 仅组内。
        查看跟随归一档位——选「并集」时本页只看不改；要增删改某类词条，把该类切成「仅组内」或「仅系统默认」。
      </div>
      <el-table :data="layerRows" border size="small" class="ld-table">
        <el-table-column label="术语词典" min-width="110">
          <template #default="{ row }">
            <span>{{ row.label }}</span>
            <el-tag v-if="row.value === typeKey" size="small" effect="plain" class="ld-cur">当前</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="取词层（归一使用）" min-width="300">
          <template #default="{ row }">
            <!-- 2026-11-18：这里就是「归一用哪份词典」的唯一入口，radio 直接改草稿，
                 点 footer「保存」才写进组织规则集（后端 normalization.dictScopes） -->
            <el-radio-group v-model="scopeDraft[row.value]" size="small" :aria-label="`${row.label}归一取词层`">
              <el-radio-button v-for="s in SCOPE_OPTIONS" :key="s.value" :value="s.value">
                {{ s.label }}
              </el-radio-button>
            </el-radio-group>
          </template>
        </el-table-column>
        <el-table-column label="该口径实际条数" min-width="140">
          <template #default="{ row }">
            <span v-if="row.effective === null" class="tip">—</span>
            <span v-else>{{ row.effective }} 条</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="goType(row.value)">查看</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="tip ld-foot">
        条数读不到时显示「—」（可能未登录或服务不可用），上面的说明不受影响。
      </div>
      <template #footer>
        <span class="tip ld-foot">保存会写进组织规则集，刷新后保持；归一取词层改了要重跑归一才对已有病历生效</span>
        <el-button @click="layerDialog = false">取消</el-button>
        <el-button type="primary" :loading="savingScope" @click="saveLayerScope">保存</el-button>
      </template>
    </el-dialog>

    <!-- 单条词条编辑：新增与修改共用一个弹窗（editing.oldTerm 为空 = 新增）。
         改一个别名只影响一条文档，后端不会重建整层索引。 -->
    <el-dialog
      v-model="termDialog"
      :title="editing.oldTerm ? '编辑词条' : '新增词条'"
      width="min(560px, 94vw)"
    >
      <el-form label-width="76px" @submit.prevent>
        <el-form-item label="标准词" required>
          <el-input v-model="editing.standardTerm" maxlength="40" show-word-limit
            placeholder="如：消渴" />
        </el-form-item>
        <el-form-item label="别名">
          <el-input v-model="editing.aliasText" type="textarea" :rows="2" autosize
            placeholder="多个别名用逗号或换行分隔，如：消渴病，三消" />
        </el-form-item>
        <div class="tip">
          写入层：{{ viewScope === 'org' ? '组内词典' : '系统默认词典' }}
          <template v-if="editing.oldTerm && editing.oldTerm !== editing.standardTerm.trim()">
            · 改名会先删掉索引里的旧词条再写新词条
          </template>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="termDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitTerm">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
// 词典管理页：类型切换会同时刷新「词典查询」与「归档版本」两块数据。
import { ref, reactive, computed, watch, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import EmptyState from '@/components/EmptyState.vue'
import PanelCard from '@/components/PanelCard.vue'
import {
  getTerms, listArchives, rollbackArchive, createTerm, updateTerm, deleteTerm, exportTerms,
  archiveDraft
} from '@/api/dictionary'
import { runTermSuggest } from '@/api/ai'
import { getQcRules, updateQcRules } from '@/api/qc'
import { confirmBox } from '@/utils/confirm'
import { useUserStore } from '@/stores/user'
import { PAGE_SIZES_WIDE } from '@/utils/constants'

const userStore = useUserStore()


/**
 * 术语类型的中文标签（与后端 EntityTypes.dictKeys() 同源）。
 *
 * <p><b>必须声明在 TYPE_OPTIONS 之前</b>：<code>const</code> 是块级作用域且有 TDZ，
 * 上层在初始化时读到下层的 const 会抛
 * {@code ReferenceError: Cannot access 'X' before initialization}，
 * 表现为整个组件 setup 失败、页面白屏 —— 而 {@code vite build} 不会报错。
 * 这就是批次 12 工作项 8「TDZ 调序」要防的那类问题。</p>
 */
// 术语类型的显示名；键名必须与后端 type 参数一致（EntityTypes 的 key）。
// 批次 20 起新增舌象/脉象，本批次新增病因 —— 后端均已建词典，此处同步暴露入口。
// 治法已移除（批次 28）：NLP 无该标签，永远抽不到，词典入口一并下线。
const TYPE_LABELS = {
  disease: '疾病',
  pattern: '证候',
  symptom: '症状',
  herb: '中药',
  formula: '方剂',
  tongue: '舌象',
  pulse: '脉象',
  cause: '病因',
}

/** 术语类型选项（页头 radio-group 的数据源） */

// 术语词典写入：管理员 / 组织所有者两档；组员只读。
// 后端按同一口径校验（管理员任意组织、owner 限本组织），前端只负责不展示无效入口。
const TYPE_OPTIONS = Object.keys(TYPE_LABELS).map((v) => ({ value: v, label: TYPE_LABELS[v] }))
const canWrite = computed(() => userStore.canManageDictionary)

/**
 * 当前视图能不能直接改词条。
 *
 * <p>归一取词层把「并集」也开放给页面后，并集视图里的一行可能来自系统默认层、
 * 也可能来自组内层 —— 在这种视图上删改，删的是哪一份说不清，所以并集一律只读。
 * 要改先到「归一词典层」里把该类切成「仅组内」（组长/管理员）或「仅系统默认」（仅管理员）。</p>
 */
const canEditHere = computed(() => {
  if (!canWrite.value) return false
  if (viewScope.value === 'org') return true
  return viewScope.value === 'base' && userStore.role === '管理员'
})

// ===== 归一词典层（三档，持久化在组织规则集 normalization.dictScopes）=====
// 三档对应三种召回口径（不是同一份数据的三种视图）：
//   effective（默认）= 系统默认 ∪ 组内，同标准词以组内为准 —— 出厂口径
//   base            = 只用系统默认词典
//   org             = 只用本组词典
// 页面查询与后端归一**读同一份配置**：改完保存即持久（刷新不回退），
// 归一取词层立刻按新值执行，但已抽取的 structured_data 要重跑归一才更新。
const SCOPE_OPTIONS = [
  { value: 'effective', label: '并集（系统默认 ∪ 组内）' },
  { value: 'base', label: '仅系统默认' },
  { value: 'org', label: '仅组内' }
]

/**
 * 每一类术语词典**各记各的**查看层，互不影响。
 *
 * <p>做成 per-type 而不是全局一个值：八类词典的数据量差着数量级（证候两千多条、
 * 舌象几十条），用户很可能想「症状看组内、中药看系统默认」—— 一个全局档位做不到这件事，
 * 每切一次类型就得重选一次。</p>
 */
const scopeByType = reactive(
  Object.fromEntries(Object.keys(TYPE_LABELS).map((k) => [k, 'effective']))
)
/**
 * 归一取词层弹窗里的**临时选择**：改 radio 只动这份草稿，点「保存」才写回
 * 规则集并持久化。原来 radio 直接绑本地状态，弹窗一关页面口径已经变了，
 * 而且刷新就还原 —— 因为它压根没存到后端。
 */
const scopeDraft = reactive(
  Object.fromEntries(Object.keys(TYPE_LABELS).map((k) => [k, 'effective']))
)
/** 当前类型的查看层（按钮文字、查询请求、写入口径都用它） */
const viewScope = computed(() => scopeByType[typeKey.value] || 'org')

/** 当前查看层的名字（页头那颗按钮的文字用） */
const scopeLabel = computed(
  () => (SCOPE_OPTIONS.find((s) => s.value === viewScope.value) || {}).label || ''
)

// 词典类型 → 界面文案；键名与后端 type 参数一致（disease / pattern / symptom / herb / formula）

// ===== 布局：与其它页一致，不做整页缩放（表格内部滚动）=====
/** 当前术语类型（页头 radio-group 的值，全局过滤）
 *  默认跟随来源 query.type（批量导入页返回时带上），缺失或非法回落列表首项。 */
const route = useRoute()
const qType = String(route.query.type || '')
const typeKey = ref(TYPE_OPTIONS.some((t) => t.value === qType) ? qType : TYPE_OPTIONS[0].value)
/** 当前任务页签：baseline 小组基线（只读查询）/ proposals 提案审核 / archives 归档版本
 *  （「我的词典」已摘出为独立页，入口在页头引导条行末） */
const tab = ref('baseline')
// 当前词典类型的中文名，用于面板标题、确认文案与导入提示
const typeLabel = (v) => (TYPE_LABELS[v] || v)

// 术语查询状态：keyword 为用户输入，terms 为当前页结果
const keyword = ref('')
const terms = ref([])
const loadingTerms = ref(false)
// 词条查询失败：与「确实没有匹配」区分开
const termsFailed = ref(false)
// 分页：page 从 1 起，size 为每页条数，total 为命中总数（驱动 el-pagination 算总页数）
const page = ref(1)
const size = ref(20)
// 术语表高度改由 .fill-table + height="100%" 在卡内吃满（等高链），
// 不再按每页条数硬算 max-height（M23 那套随分页涨高的写法已被取代）。
const total = ref(0)
/**
 * 已经"因组内为空而自动落到系统默认"的类型，每个只回落一次。
 *
 * 否则组长手动切回组内准备新增时，一个空结果又会被弹回系统默认 ——
 * 想加词的人永远看不到组内那一层。
 */
const autoFellBack = reactive({})

// ===== 单条维护 + 版本对账（2026-11-18 精简方案新增）=====
/** 当前层的内容版本；写接口必须带它，过期后端回 4091 */
const termVersion = ref('')
/** 页头显示的版本（只留末 8 位，整串哈希放提示里没意义还占宽） */
const versionLabel = computed(() => (termVersion.value ? String(termVersion.value).slice(-8) : ''))
const exporting = ref(false)
const termDialog = ref(false)
const saving = ref(false)
/** 编辑态：oldTerm 为空 = 新增；改名时 standardTerm 与 oldTerm 不同即触发 rename */
const editing = reactive({ oldTerm: '', standardTerm: '', aliasText: '' })

/** 别名输入允许中英文逗号、分号、顿号与换行混用 —— 用户粘 Excel 单元格时格式很杂 */
const splitAliases = (text) => String(text || '')
  .split(/[,，;；、\n\r\t]+/)
  .map((s) => s.trim())
  .filter(Boolean)

const openEdit = (row) => {
  editing.oldTerm = row.standardTerm
  editing.standardTerm = row.standardTerm
  editing.aliasText = (row.aliases || []).join('，')
  termDialog.value = true
}

// ---- 行内新增（沿用原「我的词典」页的做法：标准词 + 别名 + 加入，当场写库）----
const newTerm = ref('')
const newAliases = ref('')
const adding = ref(false)

const addTermInline = async () => {
  const std = newTerm.value.trim()
  if (!std) return
  // 1. 归属预检（原「词典维护」页逻辑，融合进本页）：本页是分页视图，只查当前页
  //    会漏掉别页的同名词，所以按关键词向后端要一次命中（标准词与别名都参与匹配）。
  //    ① 同标准词已存在 → 拒绝；② 该词已是另一条的别名 → 问一句，同意后
  //    先把它从原别名里摘出来（updateTerm 单条写），再提为独立标准词。
  let owner = null
  try {
    const chk = await getTerms({
      type: typeKey.value, keyword: std, page: 1, size: 50,
      scope: viewScope.value
    })
    const hits = chk.data?.terms || []
    if (hits.some((t) => t.standardTerm === std)) {
      ElMessage.warning(`「${std}」已在本层词典里，改别名请点该行的「编辑」`)
      return
    }
    owner = hits.find((t) => (t.aliases || []).includes(std)) || null
  } catch {
    // 预检失败不拦路：后端写入时仍会做同口径校验（4092/4093）
  }
  if (owner && !(await confirmBox(
    `「${std}」当前是「${owner.standardTerm}」的别名。提为独立标准词吗？`
    + '（会同时把它从原别名里移除，避免同一个词两边都要）',
    '归属冲突', { type: 'warning', confirmButtonText: '提为标准词', cancelButtonText: '取消' }
  ))) {
    return
  }
  adding.value = true
  try {
    const layer = viewScope.value === 'base' ? 'base' : 'org'
    // 2. 先把别名从原主词上摘掉，并接住返回的新版本 —— 否则下一步 create 会撞 4091
    if (owner) {
      const upd = await updateTerm(owner.standardTerm, {
        type: typeKey.value,
        layer,
        standardTerm: owner.standardTerm,
        aliases: (owner.aliases || []).filter((a) => a !== std),
        expectedVersion: termVersion.value
      })
      termVersion.value = upd.data?.version || termVersion.value
    }
    const res = await createTerm({
      type: typeKey.value,
      layer,
      standardTerm: std,
      aliases: splitAliases(newAliases.value).filter((a) => a !== std),
      expectedVersion: termVersion.value
    })
    termVersion.value = res.data?.version || termVersion.value
    ElMessage.success(`已新增「${std}」`)
    newTerm.value = ''
    newAliases.value = ''
    suggestions.value = []
    loadTerms(false)
  } catch {
    // 拦截器已提示（含 4092/4093 冲突、4091 版本过期）
  } finally {
    adding.value = false
  }
}

// ---- AI 补词建议（原「词典维护」页功能，融合进本页；与批量导入页同一套口径）----
// 复用后端 termsuggest：按字面相似度从现有词表召回候选，再让 LLM 判断
// 「挂别名 / 新建标准词 / 忽略」。判定不进归一链路，只作人工录入前的参考。
const suggestions = ref([])
const suggestLoading = ref(false)
const suggestNote = ref('')

/** 送给 AI 的原文 = 标准词 + 别名，按输入顺序、去重去空 */
const addSuggestWords = computed(() => {
  const out = []
  const push = (s) => {
    const v = String(s || '').trim()
    if (v && !out.includes(v)) out.push(v)
  }
  push(newTerm.value)
  for (const a of splitAliases(newAliases.value)) push(a)
  return out
})

/** 可采用的条目：动作是挂别名或新建，且标准词非空 */
const confirmable = computed(() =>
  suggestions.value.filter(
    (s) => (s.action === 'alias' || s.action === 'new') && String(s.standardTerm || '').trim()
  )
)

/** 向 AI 要建议；失败或不可用都不影响手动录入那条路 */
const askAddSuggest = async () => {
  const words = addSuggestWords.value
  if (!words.length) return
  suggestLoading.value = true
  suggestions.value = []
  try {
    const reply = await runTermSuggest({ terms: words, termType: typeKey.value })
    const list = reply?.termSuggestions || []
    if (!list.length) {
      ElMessage.warning('AI 没有返回建议，请稍后重试')
      return
    }
    suggestions.value = list.map((s) => ({ ...s, aliases: s.aliases || [] }))
    suggestNote.value = reply.llmAvailable
      ? 'AI 建议仅供参考，标「AI 生成」的条目未经权威词表校验。'
      : 'AI 不可用，以下是词表中字面相近的候选，需人工判断。'
  } catch (e) {
    ElMessage.warning(e?.message || 'AI 建议生成失败')
  } finally {
    suggestLoading.value = false
  }
}

/**
 * 采纳建议 → 回填「标准词 / 别名」输入框（**不直接入库**）。
 * 主标准词优先取判为「新建」的那条；若全判成「挂别名」，取第一条命中的标准词。
 */
const applyAddSuggest = () => {
  const rows = confirmable.value
  if (!rows.length) return
  const main = rows.find((r) => r.action === 'new') || rows[0]
  const std = String(main.standardTerm || '').trim()
  if (!std) return
  const aliasSet = []
  for (const r of rows) {
    if (r !== main || r.action === 'alias') aliasSet.push(r.original)
    for (const a of r.aliases || []) aliasSet.push(a)
  }
  const aliases = [...new Set(aliasSet.map((s) => String(s).trim()).filter((s) => s && s !== std))]
  newTerm.value = std
  newAliases.value = aliases.join('、')
  suggestions.value = []
  ElMessage.success('已把建议填回输入框，核对无误后点「加入词典」')
}

// ---- 本地草稿迁移（原「词典维护」页功能，融合进本页归档页签）----
// 旧版个人词典存在 localStorage（dict.local.{org}.{type}），精简后不再参与归一；
// 迁移只写归档快照留痕（DRAFT-MIGRATE 来源，独立限额 10 份），不覆盖当前词典。
const DRAFT_PREFIX = 'dict.local.'
const drafts = ref([])
const draftCount = ref(0)
const migrating = ref(false)

const scanDrafts = () => {
  const out = []
  for (let i = 0; i < localStorage.length; i += 1) {
    const key = localStorage.key(i)
    if (!key || !key.startsWith(DRAFT_PREFIX)) continue
    const rest = key.slice(DRAFT_PREFIX.length)
    const dot = rest.lastIndexOf('.')
    if (dot < 0) continue
    try {
      const obj = JSON.parse(localStorage.getItem(key) || '{}')
      const terms = Array.isArray(obj.terms) ? obj.terms : []
      if (!terms.length) continue
      out.push({ key, org: rest.slice(0, dot) || 'base', type: rest.slice(dot + 1), terms })
    } catch {
      // 坏 JSON 跳过：迁不动，也不该因为它阻塞整页
    }
  }
  drafts.value = out
  draftCount.value = out.reduce((s, d) => s + d.terms.length, 0)
}

const migrateDrafts = async () => {
  if (!(await confirmBox(
    `把 ${drafts.value.length} 份本地草稿（共 ${draftCount.value} 条）迁移进归档？`
    + '只写归档快照留痕，不会覆盖当前词典。',
    '迁移本地草稿', { type: 'info' }))) {
    return
  }
  migrating.value = true
  try {
    let ok = 0
    for (const d of [...drafts.value]) {
      try {
        await archiveDraft({
          type: d.type,
          layer: d.org === 'base' ? 'base' : 'org',
          orgId: d.org === 'base' ? '' : d.org,
          note: '本地草稿迁移（术语词典页）',
          entries: d.terms.map((t) => ({
            standardTerm: t.standardTerm,
            aliases: t.aliases || []
          }))
        })
        localStorage.removeItem(d.key)
        ok += d.terms.length
      } catch {
        // 单份失败不影响其余
      }
    }
    ElMessage.success(`已迁移 ${ok} 条`)
    scanDrafts()
    loadArchives()
  } finally {
    migrating.value = false
  }
}

/** proposal_id 列在精简后承载来源标记（NULL = 正式写入） */
const sourceLabel = (pid) => {
  if (!pid) return '正式写入'
  if (pid === 'EDIT') return '单条编辑'
  if (pid === 'DRAFT-MIGRATE') return '草稿迁移'
  if (pid === 'PRE-ROLLBACK') return '回滚前'
  return '历史提案'
}

const submitTerm = async () => {
  const std = editing.standardTerm.trim()
  if (!std) {
    ElMessage.warning('标准词不能为空')
    return
  }
  saving.value = true
  try {
    const payload = {
      type: typeKey.value,
      layer: viewScope.value === 'base' ? 'base' : 'org',
      standardTerm: std,
      aliases: splitAliases(editing.aliasText),
      expectedVersion: termVersion.value
    }
    const res = editing.oldTerm
      ? await updateTerm(editing.oldTerm, payload)
      : await createTerm(payload)
    // 1. 写成功就用返回的新版本覆盖本地，省掉一次列表请求才能拿到版本
    termVersion.value = res.data?.version || termVersion.value
    termDialog.value = false
    ElMessage.success(`${editing.oldTerm ? '已保存' : '已新增'}「${std}」`)
    loadTerms(false)
  } catch {
    // 拦截器已提示（含 4091 冲突文案、4092/4093 冲突原因）
  } finally {
    saving.value = false
  }
}

const removeTerm = async (row) => {
  if (!(await confirmBox(
    `删除「${row.standardTerm}」及其 ${(row.aliases || []).length} 个别名？删除后归一不再命中该词，可通过归档版本回滚。`,
    '删除词条', { type: 'warning' }
  ))) {
    return
  }
  try {
    const res = await deleteTerm(row.standardTerm, {
      type: typeKey.value,
      layer: viewScope.value === 'base' ? 'base' : 'org',
      expectedVersion: termVersion.value
    })
    termVersion.value = res.data?.version || termVersion.value
    ElMessage.success('已删除')
    loadTerms(false)
  } catch {
    // 同上
  }
}

/** 导出本组整份词表为 JSON（组长/管理员才有这个按钮） */
const doExport = async () => {
  exporting.value = true
  try {
    const res = await exportTerms({ type: typeKey.value, layer: 'org' })
    const blob = new Blob([JSON.stringify(res.data || [], null, 2)], {
      type: 'application/json;charset=utf-8'
    })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${typeLabel(typeKey.value)}词典-${new Date().toISOString().slice(0, 10)}.json`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success(`已导出 ${(res.data || []).length} 条`)
  } catch {
    // 拦截器已提示
  } finally {
    exporting.value = false
  }
}

// 查询当前类型下的术语（关键字命中标准词或别名）
// resetPage：切类型 / 搜索 / 导入后 / 回滚后都应回到第 1 页（数据集合已变），
// 只有「翻页」「改每页条数」这两个纯翻页动作才传 false。
const loadTerms = async (resetPage = true) => {
  // 1. 置加载态，并清掉上一次的失败标记；需要重置时先回到第 1 页
  if (resetPage) page.value = 1
  loadingTerms.value = true
  termsFailed.value = false
  try {
    // 2b. 按当前词典类型 + 关键字 + 词典范围查询（标准词与别名都参与匹配）
    //    page 与 size 永远成对传：后端 page>0 时按 size 切片，漏传 size 会让
    //    后端用默认值 100，与前端 el-pagination 显示的每页条数对不上。
    //    scope 交给后端分三路读：base 只读基础层、org 只读组织层、effective 读并集。
    const res = await getTerms({
      type: typeKey.value,
      keyword: keyword.value,
      page: page.value,
      size: size.value,
      scope: viewScope.value
    })
    // 3. 回填当前页结果与命中总数
    terms.value = res.data.terms || []
    total.value = res.data.total ?? terms.value.length
    // 4. 版本对账：后端每次读都会带回该层当前版本；写入成功后本地立刻更新它，
    //    于是"改完马上再点一次编辑"不会撞 4091。
    termVersion.value = res.data.version || termVersion.value
    // 5. 组内这一层空着就自动落到系统默认：一进来看到空表格，用户会以为"词典没数据"，
    //    而系统默认层其实有几千条。每个类型只回落一次，组长切回组内新增时不再被弹走。
    if (viewScope.value === 'org' && total.value === 0 && !keyword.value
        && !autoFellBack[typeKey.value]) {
      autoFellBack[typeKey.value] = true
      scopeByType[typeKey.value] = 'base'
      ElMessage.info('本组还没有该类词条，已先显示系统默认（要补词请用页头「批量导入」）')
    }
  } catch {
    // 原来只有 try/finally：接口挂了列表还停在上一次的结果，用户会把旧数据当最新
    // 失败置失败态并清空列表，避免旧结果被当成最新
    termsFailed.value = true
    terms.value = []
    total.value = 0
  } finally {
    loadingTerms.value = false
  }
}

// 每页条数变化：回到第 1 页再查，否则会停在一个已越界的旧页码上
const handleSizeChange = () => {
  page.value = 1
  loadTerms(false)
}

// 空态文案按当前范围分档：三层「为什么空、怎么才有内容」的答案不一样，
// 只写一句通用的会让用户以为是自己查询方式错了。
const emptyText = computed(() => {
  if (keyword.value) {
    return `没有匹配「${keyword.value}」的术语：换个更短的关键词，或确认该层词典已导入过词条`
  }
  if (viewScope.value === 'org') {
    return canWrite.value
      ? '组内词典为空：用表格下方行内新增逐条添加，或点页头「批量导入」导文件'
      : '组内词典为空：本组还没有自己的词条。需要补词请反馈给组长或管理员'
  }
  if (viewScope.value === 'base') {
    return '系统默认词典暂无该类型术语：确认系统已导入过词条'
  }
  return '并集里没有该类型术语：系统默认与组内两层都为空，可在「归一词典层」切到某一层后导入'
})

// 切换词典类型：先清掉上一次的查询状态，再拉新类型的数据
watch(typeKey, () => {
  // 切术语类型：归档列表跟着换（本组词典按类型分开存，两档查询各自走接口）
  loadArchives()
  keyword.value = ''
  loadTerms()
})

// 切换词典范围：清掉关键词再查 —— 关键词往往是针对上一层挑的，留着会让人误以为新范围是空的
watch(viewScope, () => {
  keyword.value = ''
  loadTerms()
})


// ================================================================ 归档版本

// ---- 词典范围弹窗：对 8 类术语词典逐个选层 ----
const layerDialog = ref(false)
const savingScope = ref(false)
/** 各类词典「归一实际用」的条数（系统默认 ∪ 组内）；取不到时该行显 — */
const effectiveCounts = reactive(
  Object.fromEntries(Object.keys(TYPE_LABELS).map((k) => [k, null]))
)

const layerRows = computed(() => TYPE_OPTIONS.map((t) => ({
  value: t.value,
  label: t.label,
  effective: effectiveCounts[t.value]
})))

/**
 * 打开弹窗，并取八类词典「归一实际用」的条数。
 *
 * <p>每类只取 1 条（{@code size: 1}）—— 只需要 {@code total}，不必把几千条词条拉下来。
 * 八条请求并行；任一条失败就整批退化成「—」，不因为一次读不到就卡住弹窗。</p>
 */
const openLayerDialog = async () => {
  // 1. 先把当前生效的档位拷进草稿：弹窗里的改动在点「保存」前不影响页面
  for (const k of Object.keys(scopeDraft)) scopeDraft[k] = scopeByType[k]
  layerDialog.value = true
  // 2. 从组织规则集读**持久化**的归一取词层（这是刷新后不还原的关键）
  try {
    const r = await getQcRules()
    const saved = (r.data?.rules || r.data || {}).normalization?.dictScopes || {}
    for (const k of Object.keys(scopeDraft)) {
      const v = saved[k]
      if (v === 'base' || v === 'org') scopeDraft[k] = v
      else scopeDraft[k] = 'effective'
    }
  } catch {
    // 读不到规则就沿用页面当前值（弹窗仍可看条数，只是不能确认后端口径）
  }
  // 3. 八类「当前实际用」的条数：每类只取 1 条，只要 total；任一条失败退化成「—」
  try {
    const res = await Promise.all(TYPE_OPTIONS.map((t) =>
      getTerms({ type: t.value, page: 1, size: 1, scope: scopeDraft[t.value] })))
    TYPE_OPTIONS.forEach((t, i) => {
      effectiveCounts[t.value] = res[i].data?.total ?? 0
    })
  } catch {
    for (const k of Object.keys(effectiveCounts)) effectiveCounts[k] = null
  }
}

/**
 * 保存归一取词层：写回页面状态 **并持久化到组织规则集**（normalization.dictScopes）。
 *
 * 关键点：这是"归一实际用哪份词典"，不是页面视图开关 —— 所以必须存后端，
 * 且保存后要提示「需重跑归一才对新数据生效」。
 */
const saveLayerScope = async () => {
  savingScope.value = true
  try {
    // 1. 取当前规则集整份（PUT 是全量覆盖，不能只发 dictScopes 把别的规则抹掉）
    const r = await getQcRules()
    const rules = r.data?.rules || r.data || {}
    const next = {
      ...rules,
      normalization: {
        ...(rules.normalization || {}),
        dictScopes: { ...scopeDraft }
      }
    }
    await updateQcRules(next)
    // 2. 落库成功才改页面状态：否则会出现"页面已变、后端没存"的假象
    for (const k of Object.keys(scopeDraft)) scopeByType[k] = scopeDraft[k]
    layerDialog.value = false
    ElMessage.success('已保存：归一按新口径取词（已抽取的病历需重跑归一才更新）')
    // 3. 当前类型口径变了，重查一次列表
    keyword.value = ''
    loadTerms()
  } catch {
    // 拦截器已提示；页面状态保持不变
  } finally {
    savingScope.value = false
  }
}

/** 从弹窗里跳去看某一类：切类型 + 关弹窗（该类型的查看层已在表里选好） */
const goType = (t) => {
  typeKey.value = t
  layerDialog.value = false
}

// ---- 归档版本 ----
const archives = ref([])
const archivesLoading = ref(false)
// 与后端 DictArchiveServiceImpl.MAX_SNAPSHOT_VERSIONS 对齐：超过即清理「最早且有快照」的那一份
const MAX_SNAPSHOTS = 5
const snapshotCount = computed(() => archives.value.filter((a) => a.snapshotPresent).length)
const archiveFull = computed(() => snapshotCount.value >= MAX_SNAPSHOTS)
// 下一次合并会清理的最老快照（only meaningful when archiveFull）
const oldestSnapshotVersionNo = computed(() => archives.value
  .filter((a) => a.snapshotPresent)
  .reduce((min, a) => (min === null || Number(a.versionNo) < Number(min) ? a.versionNo : min), null))
const willBePurged = (row) =>
  archiveFull.value && row.snapshotPresent && row.versionNo === oldestSnapshotVersionNo.value
const loadArchives = async () => {
  archivesLoading.value = true
  try {
    const res = await listArchives({ type: typeKey.value })
    archives.value = res.data || []
  } catch {
    archives.value = []
  } finally {
    archivesLoading.value = false
  }
}

/** 回滚：直接把该快照覆盖回当前层（回滚前的状态会先自动归档一份） */
const doRollback = async (row) => {
  if (!(await confirmBox(
    `把「${typeLabel(typeKey.value)}」词典直接回滚到归档 v${row.versionNo}？`
    + '当前内容会先自动归档一份，之后仍可回滚回来。',
    '版本回滚', { type: 'warning' }))) {
    return
  }
  try {
    const res = await rollbackArchive(row.versionNo, {
      type: typeKey.value,
      layer: viewScope.value === 'base' ? 'base' : 'org'
    })
    termVersion.value = res.data?.version || termVersion.value
    ElMessage.success(res.msg || `已回滚到 v${row.versionNo}`)
    keyword.value = ''
    loadTerms()
    loadArchives()
  } catch {
    // 拦截器已提示（含「快照已被清理，无法回滚」）
  }
}

const fmtTime = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

onMounted(async () => {
  scanDrafts()
  // 归一取词层是持久化在组织规则集里的：启动先把配置读回来，页面与归一保持同一口径
  try {
    const r = await getQcRules()
    const saved = (r.data?.rules || r.data || {}).normalization?.dictScopes || {}
    for (const k of Object.keys(scopeByType)) {
      const v = saved[k]
      scopeByType[k] = (v === 'base' || v === 'org') ? v : 'effective'
    }
  } catch {
    // 读不到就按出厂并集显示；不影响页面其余功能
  }
  loadArchives()
  loadTerms()
})
</script>

<style scoped>
/* ===== 等高链（照 Qc.vue .grid-2 写法）=====
   页头引导条/类型行/tab 头固定高度，剩下的垂直高度交给当前激活页签的卡片：
   dict-page → dict-tabs → el-tabs__content → 激活 tab-pane → PanelCard(纵列弹性)
   → panel-bd(纵列弹性) → .fill-table(flex:1) → el-table height="100%"。
   链上任一环高度不定，百分比就退化为 auto、表格缩回内容高、卡底又空一块。 */
.dict-page {
  height: calc(100vh - 186px);
  display: flex;
  flex-direction: column;
}
.dict-tabs {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.dict-tabs :deep(.el-tabs__content) {
  /* EP 默认是 overflow:hidden 的 block：子 tab-pane 按内容 1027 高时会被剪裁成看不见的下半截
     （裁内容，禁止）。改成 flex 列容器，让已有 flex:1;min-height:0 的激活 tab-pane 吃到确定高度 */
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}
/* 未激活页签被 v-show 置 display:none（覆盖此处），激活页签才有这套 flex 生效 */
.dict-tabs :deep(.el-tab-pane) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.q-card,
.arch-card {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.q-card :deep(.panel-bd),
.arch-card :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: auto;
}
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
  margin-top: var(--sp-3);
}
/* 行内新增：沿用原「我的词典」页那一行的排布（输入 + 按钮 + 一行提示） */
.rv-add {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
  flex-wrap: wrap;
}
/* 词典范围弹窗：正文超高时弹窗内滚动（8 行通常不触发，留兜底），关闭叉号在右上角始终可见 */
.layer-dialog :deep(.el-dialog__body) {
  max-height: 72vh;
  overflow: auto;
}

/* 类型 tab：激活态与下划线改用主题墨色，替换 Element Plus 默认蓝 */
.dict-tabs {
  margin-bottom: var(--sp-1);
}
.dict-tabs :deep(.el-tabs__item.is-active) {
  color: var(--ink);
}
.dict-tabs :deep(.el-tabs__active-bar) {
  background-color: var(--ink-mid);
}
/* 查询行 / 回滚行：单行水平排布 */
.search-row,
/* 「较当前」的增减配色：多=ochre、少=danger、无变化=次级色 */
.dl-up { color: var(--ochre-text); }
.dl-down { color: var(--danger); }
.dl-flat { color: var(--text-sub-strong); }
/* 列头 ⓘ：可聚焦，键盘用户也能读出说明 */
.hdr-info {
  color: var(--text-sub-strong);
  cursor: help;
  font-size: var(--fs-xs);
}

/* 导入区：左上传拖拽框、右操作列 */
.import-row {
  display: flex;
  gap: 20px;
  align-items: flex-start;
}
/* 拖拽区内的主提示与副说明 */
.upload-tip {
  font-size: var(--fs-base);
  color: var(--text);
}
.upload-tip .sub {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-top: var(--sp-1);
}
/* 详细格式收进折叠说明，避免一上来把数据结构摊给用户；
   位置在 import-actions 内，不再落在上传热区*/
.fmt-detail {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.fmt-detail summary {
  display: inline-block;
  cursor: pointer;
  color: var(--ink-mid);
  list-style: none;
}
.fmt-detail summary::-webkit-details-marker {
  display: none;
}
.fmt-detail summary::before {
  content: '▸ ';
}
.fmt-detail[open] summary::before {
  content: '▾ ';
}
.fmt-body {
  margin-top: 6px;
  padding: var(--sp-2) var(--sp-3);
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  text-align: left;
  line-height: 1.8;
}
/* 右侧操作列：占满剩余宽度 */
.import-actions {
  flex: 1;
}
/* 导入结果行：三张数字卡 + 失败明细并排 */
.import-result {
  display: flex;
  gap: var(--sp-3);
  margin-top: var(--sp-3);
  align-items: flex-start;
}
/* 失败明细占满剩余宽度 */
.failures {
  flex: 1;
}
/* 失败明细小标题 */
.ded-hd {
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
  margin-bottom: 6px;
}
/* 单条失败项：浅 ochre 底条，与正文区分 */
.ded-item {
  background: var(--ochre-light);
  border-radius: var(--radius-xs);
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: 6px;
  font-size: var(--fs-xs);
}

/* ===== 批次17：个人词典 / 提案 / 归档 ===== */
.rv-row {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
}
.rv-meta {
  margin-top: var(--sp-2);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.rv-dirty {
  color: var(--ochre-text);
  margin-left: var(--sp-2);
}
.rv-pager {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  /* 2026-11-17：与 .el-pagination 同口径，表格到分页统一留 --sp-3 */
  margin-top: var(--sp-3);
}
.rv-add {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
  flex-wrap: wrap;
}

/* AI 补词建议：候选表 + 逐条确认。与批量导入页的建议面板同款（字段与配色一致），
   便于在「导入」与「手动录入」两个入口之间保持一致的操作预期。 */
.ai-suggest {
  margin-top: var(--sp-3);
  padding: var(--sp-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--ochre-surface);
}
.as-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: var(--sp-2);
  margin-bottom: var(--sp-2);
}
.as-title {
  font-size: var(--fs-base);
  color: var(--ink);
}
.as-reason {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.as-tag { margin-left: var(--sp-1); }
.as-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
}

/* ===== 页头：术语类型筛选器 ===== */
/* 一句话交代四个页签管什么：对���名词页签，新用户只能靠猜 */
.dict-guide {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2) var(--sp-4);
  margin-bottom: var(--sp-3);
  padding: var(--sp-2) var(--sp-3);
  background: var(--surface-sub);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.dg-item b {
  color: var(--ink);
  margin-right: 2px;
}
/* 词典范围按钮：推到引导条行末，与引导项同一行；窄屏换行时也自成一个块 */
.dg-action {
  margin-left: auto;
  align-self: center;
}
/* ===== 词典范围：页面上只有一颗按钮（就在页头引导条那一行） ===== */
/* 术语类型：已并入引导条同一行（2026-11-17），margin-left:auto 与右侧两颗按钮一起靠右；
   前者吃掉全部剩余空间，后面 .dg-action 的 auto 便不再产生空隙。
   窄屏 wrap 时它自成一个块，仍按行内顺序排。 */
.dg-types {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-left: auto;
}
.dh-label {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}

/* ===== 「归一用的是哪份词典」说明弹窗 ===== */
.ld-answer {
  font-size: var(--fs-base);
  line-height: 1.8;
  color: var(--text);
}
.ld-answer b { color: var(--ink); }
.ld-note {
  margin-top: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  background: var(--surface-sub);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.ld-note b { color: var(--ink); }
/* 三档切换行：标签 + 切换按钮 + 当前层 tag 一行排开 */
.ld-cur { margin-left: var(--sp-1); }
.ld-table { margin-top: var(--sp-3); }
.ld-foot { margin-top: var(--sp-2); }

</style>