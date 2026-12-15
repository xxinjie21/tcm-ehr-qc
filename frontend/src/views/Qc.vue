<template>
  <!-- 质控页：范围查询（整页口径）+ 评分标准 + 规则配置（三档授权）+ 扣分构成 + AI 预检列表 + 扣分明细弹窗 -->
  <div>
    <!-- 规则配置（管理员 / 所有者 / 被授权成员）：句子清单 + 就地编辑，保存即生效 -->
    <QcRulesDialog
      v-model="rulesVisible"
      :rules="rules"
      :catalog-elements="catalogElements"
      :catalog-formats="catalogFormats"
      @saved="applyRules"
    />

         <!-- 用户指令：「这个按钮应该和下方的 div 融合」——
         原 .page-actions 独占页首一行（右侧只有一句说明 + 一个按钮），与下方范围查询条
         各占一块、中间还空一格，读作两个互不相关的区块。现把「质控评分计算 / 取消重算」
         整体并入 .scope-bar 条内右端（见下方 .bar-actions）；进度条与失败清单仍紧随动作
         之后显示（它们是这个动作的反馈，不属于筛选条）。 -->
    <!-- 动作反馈块（进度条 / 失败清单）已下移到范围条之后 —— 它们属于条内的重算动作，
         留在条上方会读成「上一次查询的残留」。见 </ScopeBar> 之后那段。 -->

    <!-- 范围查询（整页口径 · 共享）：一次「查询」同时刷新下方「本范围扣分构成」与
         「AI 预检列表 / 扣分明细」两块数据。
         它不并进「本范围扣分构成」卡内当工具条（L2：那样会多一张 137px 高的空卡）。
         两张卡吃的都是这一个范围 —— 挂在其中一张卡里，会被读成
         「只作用于那张卡」。所以放在两张卡的共同上方：
         去卡壳的细工具栏，形态与语义对齐「清洗与导出」页的 .scope-bar；
         壳子是共享的 ScopeBar 组件，外形与位置全站一份定义。 -->
    <ScopeBar class="qc-scope">
      <RangeFilter v-model="filters" />
      <!-- F7：与同排 RangeFilter 的输入框同一中线，按钮 default 档；
           中线对齐后不会再出现 24px 与 32px 混排 -->
      <el-button class="qc-search-btn" type="primary" circle size="default" :loading="queryLoading"
        title="查 询（范围对下方「扣分构成」与「AI 预检列表」同时生效）" aria-label="查 询" @click="applyFilters">
        <AppIcon name="search" />
      </el-button>
      <el-button circle size="default" :disabled="queryLoading" title="重置筛选条件" aria-label="重置筛选条件" @click="resetFilters">
        <AppIcon name="refresh" />
      </el-button>
           <!-- 业务动作并入本条：margin-left:auto 推到右端；
           与筛选控件同一中线（.scope-bar 的 align-items:center）。
           重算是异步任务（§七 L5）：提交后按钮立刻解锁，进度单独显示，别让它一直转圈 -->
      <div class="bar-actions">
             <!-- 「质控评分计算」的口径说明从可见文案改成按钮 title ——
             那句话 + 按钮共 ~390px，宽屏下也放不进同一个筛选行，整条被折成两行
             。信息不丢：悬停按钮即见，页首 tip 已说明范围口径。 -->
        <el-button
          type="warning"
          size="default"
          :loading="recomputing"
          :disabled="isActiveTask(recomputeProgress)"
          title="按本条范围重算评分与分级（异步任务，进度单独显示）"
          @click="handleRecompute"
        >
          {{ recomputeButtonText }}
        </el-button>
        <!-- 28.3：cancelQcBatch 后端早已就绪，前端却一直没入口 ——
             一旦提交就只剩等，想停只能刷新页面（任务仍在后台跑）。
             只在运行中出现，避免常态多一个永远点不到的按钮 -->
        <el-button
          v-if="isActiveTask(recomputeProgress)"
          size="default"
          :loading="cancelling"
          @click="handleCancelRecompute"
        >
          取消重算
        </el-button>
      </div>
    </ScopeBar>

         <!-- 动作反馈：进度条 / 失败清单紧跟在条内「质控评分计算」之后。
         I7：只有按钮文案（「重算中 1234/40000…」）时看不出推进快慢；
         数据早已在 recomputeProgress 里，补一条进度条：只在任务运行时渲染，
         终态由 v-if 自动移除，不留占位 -->
    <el-progress
      v-if="isActiveTask(recomputeProgress)"
      class="recompute-progress"
      v-bind="recomputeBar"
      :stroke-width="10"
    />
    <!-- T2：运行中也显示失败计数 —— 后端每 25 条落库一次进度，轮询即可见；
         此时不回明细（长任务每 2 秒重渲染整张长表不值当），只给一行计数，
         与 NLP 批量面板的运行中口径一致。终态仍走下面的失败清单。 -->
    <div
      v-if="isActiveTask(recomputeProgress) && recomputeProgress.failed > 0"
      class="recompute-failures"
    >
      <div class="rf-hd">
        已失败 {{ recomputeProgress.failed }} 条 · 任务结束后显示清单并支持重试
      </div>
    </div>
    <!-- 失败清单 + 仅重试失败：终态且确有失败时显示（能看到失败的是哪条、为什么，并可只重试失败） -->
    <div
      v-if="!isActiveTask(recomputeProgress) && recomputeProgress && recomputeProgress.failures && recomputeProgress.failures.length"
      class="recompute-failures"
    >
      <div class="rf-hd">
        失败清单（{{ recomputeProgress.failures.length }} 条{{ recomputeProgress.failureTruncated ? '，仅显示前 500 条' : '' }}）
      </div>
      <el-table :data="recomputeProgress.failures" border size="small" max-height="240">
        <el-table-column prop="recordId" label="病历ID" width="290" show-overflow-tooltip />
        <el-table-column prop="reason" label="失败原因" show-overflow-tooltip />
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row.recordId)">查看详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="rf-actions">
        <el-button
          type="warning"
          size="small"
          :loading="retrying"
          @click="retryFailed(recomputeProgress.id)"
        >
          仅重试失败（{{ recomputeProgress.failed }} 条）
        </el-button>
      </div>
    </div>

    <!-- 本范围扣分构成：范围内各病历扣分明细聚合（只放聚合结果，范围查询已提到页首共享），
         与右侧「AI 预检列表」并排；两卡底边由 grid 行拉平（等高），
         卡内要「吃满剩余高度」的表格由 CSS 弹性 + 百分比高度决定，不再用 JS 量像素 -->
    <div class="grid-2">
      <PanelCard
        title="本范围扣分构成"
        class="ded-card"
        :data-run-beam="isActiveTask(recomputeProgress) ? 'true' : 'false'"
      >
        <div ref="dedBodyRef">
 <!-- 原 v-loading 整块遮罩会把卡内已有文字（数字、表头）一起盖住 ——
               改为「还没有聚合结果时用骨架占位、已有结果时保持可见」，不再挂遮罩。
               刷新时的动效由页首「查 询」按钮的 loading 圈承担（它才是触发者）。 -->
          <LoadingSkeleton v-if="dedLoading && !dedStats" variant="chart" :rows="5" label="正在统计扣分分布…" />
          <template v-else-if="dedStats">
            <!-- 按扣分类型聚合：横条长度按最大扣分点数归一（见 barWidth） -->
            <div v-if="dedStats.byType.length" class="dist">
              <div v-for="t in dedStats.byType" :key="t.type" class="dist-row">
                <span class="dr-l">{{ t.type }}</span>
                <div class="dr-bar"><i :style="{ width: barWidth(t.points) }"></i></div>
                <span class="dr-v">{{ num(t.count) }} 份 · -{{ num(t.points) }}</span>
              </div>
            </div>
            <div v-else class="ok">本范围内没有扣分项（全部病历未触发任何扣分规则）</div>

            <!-- 扣分项明细：受影响病历数 + 合计扣分，用于定位主要扣分来源 -->
            <template v-if="dedStats.byItem.length">
              <div class="sub-hd">Top 扣分项</div>
 <!-- 撑满卡内剩余高度改由 CSS 决定（.fill-table 吃满弹性空间、
                    表格自身 height:100%），不再用 JS 量卡片像素反算 —— 见本文件样式段 -->
              <div class="fill-table fill-table--left">
 <!-- 默认会把最后一行字遮挡，参考「最近重算任务」的做法：
                     height="100%" 是定高 —— 表体可视高不是行高整数倍时，最后一行只剩半截。
                     改成 max-height：内容不满则整表显示，超出则表体内滚，最后一行可滚到。 -->
                <el-table :data="dedStats.byItem" border size="small" max-height="300">
                       <!-- 用户指令：「Top 项 4 列要直接自适应所在 div 宽度」——
                       4 列若写死 130/110/110/100（合计 450），卡片变宽时右侧留白。
                       写 min-width 也会被 EP 当固定列宽（总 350 vs 容器 983，右侧留白 633）。
                       故 4 列一律不设 width/min-width，交给 el-table 的 fit（默认 true）
                       按容器宽度平均撑满 —— 卡片多宽、4 列就各占四分之一。 -->
                  <el-table-column prop="type" label="类型" />
                  <el-table-column prop="item" label="项" />
                  <el-table-column prop="count" label="受影响病历数" :formatter="(r, c, v) => num(v)" />
                  <el-table-column prop="points" label="合计扣分" :formatter="(r, c, v) => num(v)" />
                </el-table>
              </div>
              <!-- P5.2：明细被截断时告知，避免「为什么只看到 20 条」的隔屏疑问 -->
              <div v-if="dedStats.itemsTruncated" class="trunc-hint">扣分项较多，仅展示扣分最高的 20 项</div>
            </template>

            <!-- 分级分布；扫描份数可能被上限截断，截断时下方另有提示。
                 旁边补「占本范围 N%」，因为页内还写着「共 34182 条」，
                 只写「扫描 1000 份」会被读成总数不一致。 -->
            <div class="sub-hd">分级分布（扫描 {{ num(dedStats.scanned) }} 份{{ sampleNote }}）</div>
            <div class="grade-chips">
              <span v-for="(v, k) in dedStats.gradeDist" :key="k" class="gc">{{ k }} {{ num(v) }}</span>
            </div>
            <div v-if="dedStats.truncated" class="trunc-hint">超出扫描上限，仅统计前 {{ num(dedStats.scanned) }} 份</div>

            <!-- 复核闭环：整改后是否真的变好。没有复核样本时整行不出现，
                 而不是显示「0 份 · 0%」——0% 会被读成「复核后全不合格」。 -->
            <div v-if="dedStats.closure && dedStats.closure.reviewed" class="closure">
              复核闭环 {{ num(dedStats.closure.reviewed) }} 份 · 达标
              <b>{{ num(dedStats.closure.qualified) }}（{{ dedStats.closure.rate }}%）</b>
              · 已复核均分 {{ num(dedStats.closure.avgReviewed) }} 分，本范围 {{ num(dedStats.closure.avgRange) }} 分
            </div>

            <!-- 典型错漏案例：服务端每类取扣分最高的一条，点击复用「按 ID 取评分」弹窗，
                 看到的是这份病历完整的扣分明细，与列表里点行一致，不另开一套详情 -->
            <template v-if="dedStats.samples && dedStats.samples.length">
              <div class="case-hd">
                典型错漏案例<span class="case-tip">每类取扣分最高的一条，点击查看完整扣分明细</span>
              </div>
              <div class="case-list">
                <button
                  v-for="c in dedStats.samples"
                  :key="c.type"
                  type="button"
                  class="case"
                  @click="openDetail(c.recordId)"
                >
                  <span class="case-type">{{ c.type }}</span>
                  <span class="case-item">{{ c.item }}</span>
                  <span class="case-pts">-{{ c.points }}</span>
                  <span class="case-reason" :title="c.reason">{{ c.reason || '—' }}</span>
                  <span class="case-no">{{ c.registrationNo || '—' }} · {{ c.grade }}</span>
                </button>
              </div>
            </template>
          </template>
          <EmptyState v-else text="当前范围暂无可统计的评分结果" :image-size="70" />
        </div>

        <RunBeam />
      </PanelCard>

      <!-- AI 预检列表：与「病历数据」共用同一套 searchRecords 查询，扣分范围沿用页首筛选。
            与左侧「本范围扣分构成」并排（grid-2）：4 张卡纵向堆到 1235px，
            第 4 块整块在屏外，并排把上半页收成一行 -->
      <PanelCard title="AI 预检列表 / 扣分明细">
        <!-- M20：原「点击行查看…」提示条独占一行（约 40px）。并进卡头后，
             首条扣分明细在 1366×768 下从 y=776 提前到屏内（标题行本来就有 48px 高） -->
        <template #header>
          <span>AI 预检列表 / 扣分明细</span>
          <span class="tip" style="font-weight: normal">点击行查看规则扣分明细；扣分范围沿用页首「范围查询」</span>
        </template>

        <!-- 并排后本表只有半幅宽（约 660px），固定列合计 716px 必然横向滚动 ——
             theme.css 已放开 EP 横向滚动条，滚动是可达的；操作列仍 fixed 在右侧。
             高度由 CSS 决定（外层 .fill-table 吃满卡内剩余高度、表格 height:100%），
             左栏扣分构成高时右栏跟着长、左栏矮时右栏也不缩在卡顶，两栏底边始终齐平；
             min-height 420 与固定档位一致，不会更矮 -->
        <div class="fill-table fill-table--right">
          <RecordTable
              ref="precheckTableRef"
              :rows="precheckRows"
              :loading="precheckLoading"
              loading-text="正在预检待复核项…"
              height="100%"
              :action-width="100"
              :row-class-name="precheckRowClass"
              flush
              @sort-change="onPrecheckSortChange"
            >
              <template #action="{ row }">
                <el-button link type="primary" @click="openDetail(row.id)">扣分明细</el-button>
              </template>
              <!-- 文案与「病历数据」「结构化解析」两页统一：这张表就是同一份 searchRecords 查询 -->
              <template #empty>
                <EmptyState :failed="precheckFailed" :loading="precheckLoading"
                  text="筛选范围内没有病历" @retry="() => loadPrecheck(1)" />
              </template>
            </RecordTable>
        </div>
        <!-- 分页：切换每页条数时回到第 1 页（见 handleSizeChange） -->
        <el-pagination
          v-model:current-page="precheckPage"
          v-model:page-size="precheckSize"
          :page-sizes="PAGE_SIZES_STANDARD"
:total="precheckTotal"
            layout="total, sizes, prev, pager, next, jumper"
            :disabled="precheckLoading"
            style="margin-top: var(--sp-3); justify-content: flex-end"
            @current-change="loadPrecheck"
          @size-change="handleSizeChange"
        />
      </PanelCard>
    </div>

    <!-- T1：最近重算任务清单。只接「正在跑」的那条时，
    已结束的任务详情无处可看；这里补上与 NLP 批量面板同口径的清单，
    点「查看」拉详情（含失败明细）。截断标记由后端下发，不足上限时不出现。
    它是**任务监控**、不是哪张结果卡的内容 —— 所以拿出来单独成卡（挂在
    「本范围扣分构成」卡尾会把该卡撑到比右栏高出一截），且放在结果区之后。 -->
    <!-- 用户指令：最近重算任务 与 质控评分标准 由上下排列改为左右同一行 -->
    <div class="task-std-row" :class="{ 'task-std-row--taskless': !taskList.length }">
    <PanelCard
      v-if="taskList.length"
      title="最近重算任务"
      class="task-std-row__task"
      :data-run-beam="anyTaskActive ? 'true' : 'false'"
    >
 <!-- 合并成一行：条数口径与「只看有失败的」若单独占正文首行，
           和卡头各占一行、一共吃掉 73px。移到卡头右侧——同一行说完，正文只剩表格。 -->
      <template #header>
        <span>最近重算任务</span>
        <span class="rt-hd">
          最多 {{ taskListLimit }} 条<span v-if="taskListTruncated" class="rt-trunc">已省略更早的任务</span>
          <el-checkbox v-model="onlyFailedTasks" size="small">只看有失败的</el-checkbox>
        </span>
      </template>
           <!-- 用户指令：最多50条也要内滚，固定高度、超出表体内滚、不随条数无限撑长。
           模板里给表格封顶写的是
           `max-height: clamp(120px, calc(100vh - 834px), 224px)`，
           而卡高是 clamp(240, 100vh - 752, 320) —— 卡 320 时正文约 280、表格却只到 224，
           底部空出 56px。所以改用与其他页同一套等高链：.fill-table 吃满正文剩余高度、
           表格 height="100%"（数据不满时空白落在表体内，行多时表体内滚）。 -->
      <div class="fill-table fill-table--task">
        <el-table
          :data="onlyFailedTasks ? taskList.filter((t) => t.failed > 0) : taskList"
          border
          size="small"
          height="100%"
        >
               <!-- 与 Top 表同改法 —— 移除 6 列固定 width（原 170/150/90/90/90/90），
               列宽交给样式段里按容器比例的 colgroup 规则，否则 EP 会把固定宽写进 th、CSS 白改 -->
 <!-- 优化排版，表格没撑满：上面那组固定 width 只够内容、
               不参与分配，表体右侧永远剩一截空，且 15px 字号下日期 147.8px + 12 内边距
               = 160 刚好卡在 160 的列上 → 逼出省略号（首行渲染成截断时间）。
               改 min-width：内容够用，多出来的宽度由 el-table 按比例摊给各列，表体左右都贴边。
               左卡在 1440 档只有 488（表体 458），
               所以 min 合计压到 451 —— 日期 161（147.8 + 12 内边距）、状态 62、
               三列数字 58（「34182」44 + 12）、操作 54；458 下仍留 7px 余量，不产生横滚。 -->
          <el-table-column label="提交时间" min-width="161">
            <template #default="{ row }">{{ fmtDateTime(row.createTime) }}</template>
          </el-table-column>
          <el-table-column label="状态" min-width="62">
            <template #default="{ row }">{{ taskStatusText(row) }}</template>
          </el-table-column>
          <el-table-column prop="total" label="条数" min-width="58" />
          <el-table-column prop="success" label="成功" min-width="58" />
          <el-table-column prop="failed" label="失败" min-width="58" />
          <el-table-column label="操作" min-width="54">
            <template #default="{ row }">
              <el-button link type="primary" @click="viewTask(row.id)">查看</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <RunBeam />
    </PanelCard>

         <!-- 质控评分标准（M20 复测 低频阅读内容 → 移到结果区之后并默认收起）。
         它若占首屏 332px（y282~614），会把承载结论的「AI 预检列表 / 扣分明细」推到 y≈989、
         首条扣分 y≈1095（1366×768 视口只有 716px）。收起时摘要行保留关键口径，
         规则配置入口仍在卡头，不因收起而找不到。 -->
    <PanelCard title="质控评分标准" class="task-std-row__std">
      <template #header>
        <span>质控评分标准</span>
 <!-- 内容显示不完全：卡底「查看完整规则说明」常驻折叠条高 49，
             245 的卡里正文只有 195，塞不下。改到卡头一个链接，点开是只读弹窗，原文一条不少 -->
        <el-button link type="primary" class="hd-action" @click="stdInfoVisible = true">口径说明</el-button>
        <!-- 无写权限时不隐藏按钮，而是禁用并常驻写明原因：
             藏起来用户只会以为「这页没有这个功能」，永远不知道是权限问题 -->
        <el-button link type="primary" class="hd-action" :disabled="!canWriteRules" @click="openRules">规则配置</el-button>
        <span v-if="!canWriteRules" class="tip">需本组组长才能改规则</span>
      </template>
           <!-- 用户指令「不需要收起功能」：评分标准常开。
           正文完整要 292px（摘要行 29 + 字段 190 + 折叠条 49），
           卡里只有 195。三刀下去压到 154：
             ① 删摘要行 —— 「合格≥80／无效<60」「病历应包含6项」与下面 分级 / 病历应包含 两行重复；
             ② 两列（.std-col）用 display:contents 拆开，8 项直接流进 2 列网格：
                三行短值成对、两行长文本通栏，行高从 190 降到 154；
             ③ 折叠条移出（见卡头「口径说明」）。 -->
      <div class="std-panel">
        <!-- 内容区：吃满卡内剩余高度，标准项在其中均匀分布（常开，不再可收起） -->
        <div class="std-body">
      <div v-if="rules" class="std-grid">
        <!-- 左列：字段级口径（短值，逐行） -->
        <div class="std-col">
          <div class="st">
            <span class="st-k">病历应包含</span>
            <span class="st-v">
              <span v-for="e in rules.completeness.elements" :key="e.name" class="chip">{{ e.name }}</span>
            </span>
          </div>
          <div class="st">
            <span class="st-k">缺失扣分</span>
            <span class="st-v">完全缺失 -{{ rules.completeness.elements[0]?.weightFull ?? 12 }} ／ 未结构化 -{{ rules.completeness.elements[0]?.weightPartial ?? 6 }}</span>
          </div>
          <div class="st">
            <span class="st-k">格式</span>
            <span class="st-v">{{ rules.format.map((f) => f.label || f.field).join('、') || '未配置' }}</span>
          </div>
          <div class="st">
            <span class="st-k">一致性</span>
            <span class="st-v">{{ rules.consistencySummary || '—' }}</span>
          </div>
          <div class="st">
            <span class="st-k">重复</span>
            <span class="st-v">-{{ rules.duplicateWeight }}</span>
          </div>
          <div class="st">
            <span class="st-k">分级</span>
            <span class="st-v">合格 ≥{{ rules.thresholds.reviewUpper }} ／ 无效 &lt;{{ rules.thresholds.invalid }}</span>
          </div>
        </div>
        <!-- 右列：成段的口径说明（长文本），两块并排填满右半张卡 -->
        <div class="std-col std-col--text">
          <div class="st st--block">
            <span class="st-k">术语归一</span>
            <span class="st-v">{{ normTypeNames.length ? normTypeNames.join('、') : '全部不归一' }}</span>
          </div>
          <div class="st st--block">
            <span class="st-k">术语标准化</span>
            <span class="st-v" :title="rules.standardization.enabled
              ? ('未命词典每个 -' + rules.standardization.weightEach
                 + '；超过 ' + rules.standardization.cap + ' 个后每再满 ' + rules.standardization.cap
                 + ' 个追加一档（分段扣分，避免大量未归一时触顶、分数失去区分度）')
                : ''">{{ rules.standardization.enabled
              ? ('开 · 计分类型 ' + (scoredTypeNames.length ? scoredTypeNames.join('、') : '无')
                 + '；未命中词典每个 -' + rules.standardization.weightEach
                 + '；满 ' + rules.standardization.cap + ' 个升一档（分段扣分）'
                 + (excludedTypeNames.length ? '；未开归一不计分：' + excludedTypeNames.join('、') : ''))
              : '默认不计分 · 未命中只提示，归一情况看首页看板的术语归一率' }}</span>
          </div>
        </div>
      </div>
      <!-- 规则告警只在规则本身有问题时出现，概率低，让它在卡内滚也不会常态遮挡 -->
      <div v-if="ruleWarnings.length" class="trunc-hint">规则告警：{{ ruleWarnings.join('；') }}</div>
      <EmptyState v-if="!rules" text="标准加载中…" :image-size="60" />
        </div>
      </div>
    </PanelCard>
    </div>

    <!-- 历史任务详情：点「查看」只把结果塞回 recomputeProgress 时，卡片里所有渲染块
    都挂在「任务正在跑」或「有失败明细」上 —— 已完成且 0 失败的任务取回后页面纹丝不动，
    看起来像点了没反应。所以终态任务用独立弹窗，把这条任务的完整结论一次说清。 -->
    <el-dialog v-model="taskDetailVisible" title="重算任务详情" width="600px" append-to-body>
      <template v-if="taskDetail">
        <div class="task-detail">
          <div class="td-row"><span class="td-k">任务ID</span><span class="td-v mono">{{ taskDetail.id }}</span></div>
          <div class="td-row"><span class="td-k">提交时间</span><span class="td-v">{{ fmtDateTime(taskDetail.createTime) }}</span></div>
          <div class="td-row"><span class="td-k">开始／结束</span>
            <span class="td-v">{{ fmtDateTime(taskDetail.startedAt) }} → {{ fmtDateTime(taskDetail.finishedAt) || '—' }}</span>
          </div>
          <div class="td-row"><span class="td-k">状态</span><span class="td-v">{{ taskStatusText(taskDetail) }}</span></div>
          <div class="td-row"><span class="td-k">处理条数</span>
            <span class="td-v">{{ num(taskDetail.total) }} 条 · 成功 {{ num(taskDetail.success) }} · 失败 {{ num(taskDetail.failed) }}</span>
          </div>
          <div class="td-row"><span class="td-k">分级结果</span>
            <span class="td-v">合格 {{ num(taskDetail.qualified) }} · 待复核 {{ num(taskDetail.pendingReview) }} · 无效 {{ num(taskDetail.invalid) }}</span>
          </div>
        </div>
        <div v-if="taskDetail.failures && taskDetail.failures.length" class="task-fail">
          <div class="rf-hd">
            失败清单（{{ taskDetail.failures.length }} 条{{ taskDetail.failureTruncated ? '，仅显示前 500 条' : '' }}）
          </div>
          <el-table :data="taskDetail.failures" border size="small" max-height="220">
            <el-table-column prop="recordId" label="病历ID" width="290" show-overflow-tooltip />
            <el-table-column prop="reason" label="失败原因" show-overflow-tooltip />
          </el-table>
        </div>
        <div v-else class="task-ok">这条任务没有失败记录</div>
      </template>
      <template #footer>
        <el-button type="primary" @click="taskDetailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <QcDeductionDialog
      v-model="detailVisible"
      :detail="detail"
      :structured-data="detailStructured"
      :stored="detailStored"
      :qualified="qualified"
    />

    <!-- 评分口径（只读）：装在评分标准卡底的「查看完整规则说明」折叠条里时，
    245 高的卡塞不下，所以改成卡头链接 + 弹窗；不受「规则配置」的写权限限制，谁都能看 -->
    <el-dialog v-model="stdInfoVisible" title="评分口径说明" width="640px" append-to-body>
      <div v-for="(l, i) in descriptions" :key="i" class="std-desc">· {{ l }}</div>
      <div v-if="!descriptions.length" class="std-desc">标准加载中…</div>
      <div v-if="ruleWarnings.length" class="trunc-hint">规则告警：{{ ruleWarnings.join('；') }}</div>
      <template #footer>
        <el-button type="primary" @click="stdInfoVisible = false">知道了</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>

/**
 * 页面：质控校验（路由 /qc-check）
 * 区域：单条评分区（选病历 → 评分 → 扣分明细）、批量重算卡、质控规则弹窗、扣分分布图。
 * 接口：POST /api/qc/score、POST /api/qc/score/batch、GET /api/qc/score/batch/{id}、
 *       GET /api/qc/score/batch、POST /api/qc/score/batch/{id}/cancel、
 *       POST /api/qc/score/batch/{id}/retry-failed、GET/PUT/POST /api/qc/rules、GET /api/qc/deduction-stats。
 * 流程：选病历 → 现算评分展示扣分明细 → 批量任务提交后轮询 → 终态刷新统计与列表。
 * 边界：单条评分不落库，避免误改线上分数；规则写权限仅本组组长，非组长按钮置灰。
 */

// 质控页：范围查询是整页口径 —— 一次「查询」同时刷新「扣分构成」与「AI 预检列表」两块。
// 有写权限者另有「规则配置」弹窗，保存后规则立即生效，无需重启后端。
import VisitTimeCell from '@/components/cells/VisitTimeCell.vue'
import AgeGenderCell from '@/components/cells/AgeGenderCell.vue'
import { reactive, ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '@/utils/confirm'
import EmptyState from '@/components/EmptyState.vue'
import { usePagedList } from '@/composables/usePagedList'
import { useUrlFilters } from '@/composables/useUrlFilters'
import RecordTable from '@/components/RecordTable.vue'
import LoadingSkeleton from '@/components/LoadingSkeleton.vue'
import QcRulesDialog from '@/components/QcRulesDialog.vue'
import QcDeductionDialog from '@/components/QcDeductionDialog.vue'
import { swapFade } from '@/utils/settle'
import PanelCard from '@/components/PanelCard.vue'
import RunBeam from '@/components/RunBeam.vue'
import RangeFilter from '@/components/RangeFilter.vue'
import ScopeBar from '@/components/ScopeBar.vue'
import { recomputeQc, listQcBatch, getQcBatch, cancelQcBatch, retryQcBatchFailed, qcScore, getQcRules, getDeductionStats } from '@/api/qc'
import { searchRecords, getRawRecord, countRecords } from '@/api/records'
import { GRADE_OK } from '@/utils/grade'
import { useUserStore } from '@/stores/user'
import { fmtDateTime } from '@/utils/format'
import { PAGE_SIZES_STANDARD } from '@/utils/constants'

// 规则写入口按 admin / owner / 授权成员 三档判定（与后端 qc/rules 写接口一致）
const userStore = useUserStore()
const canWriteRules = computed(() => userStore.canWriteQcRulesEntry)

// 整页共用的筛选条件，由上方 RangeFilter 通过 v-model 维护。
// 默认不带时间范围：进页面即看全库（两端都空 = 不按时间过滤）。
// 想看「刚导进来的这批」用筛选条上的「今天」按钮临时圈定。
const filters = reactive({ department: '', dateRange: null, grade: '', sortBy: '', sortOrder: '', importRange: null })

// ===== 评分标准 / 扣分构成=====
// 评分标准：rules 为当前生效规则，descriptions 为自然语言说明，catalog* 为可选项目录
const rules = ref(null)
const ruleWarnings = ref([])
const descriptions = ref([])
// 评分口径弹窗（卡底折叠条改到这里，见模板注释）
const stdInfoVisible = ref(false)
const catalogElements = ref([])
const catalogFormats = ref([])
const dedStats = ref(null)
const dedLoading = ref(false)
// 本范围扣分构成的卡身
const dedBodyRef = ref(null)
watch(dedStats, (v) => {
  if (!v || !dedBodyRef.value) return
  // out: 0 —— 只做淡入 160ms。卡片定高，数据换一批时高度不变，不必也不该演高度
  swapFade(dedBodyRef.value, null, { out: 0, inn: 160 })
})

/**
 * 千分位：本卡片里横条、表格、分级分布的数字必须一个写法。
 * 报告 P3「数字格式不统一」只在这一页落地 —— 页面内自洽，不改跨页全局格式。
 */
const num = (v) => (typeof v === 'number' ? v.toLocaleString() : (v ?? ''))

/**
 * 「扫描 N 份」后面的补充语。
 *
 * 未截断 → 「即本范围全部」，省掉百分比这层；
 * 截断 → 标出占比与范围总数，把「扫描 1000 份」和列表「共 34182 条」的关系讲明白。
 */
const sampleNote = computed(() => {
  const s = dedStats.value
  if (!s || !s.scanned) return ''
  const tot = Number(s.rangeTotal || 0)
  if (!tot || tot <= s.scanned) return '，即本范围全部'
  const pct = Math.max(0.1, Math.round((s.scanned / tot) * 1000) / 10)
  // 中文顿号串联，避免出现「（扫描 N 份，占本范围 X%（共 M 份））」这种括号套括号
  return `，占本范围 ${pct}%，全范围共 ${num(tot)} 份`
})

// ===== 并排两栏的等高 =====
// 不在前端按卡片高度反算表格像素（那套 JS 量取依赖 DOM 时机，
// 换档/数据变化就要重量，漏一次就塌）；纯布局：
//   · 两卡等高 —— .grid-2 是 grid，行内两项默认 stretch，天然齐平；
//   · 卡内表格吃满剩余高度 —— .fill-table（flex:1）+ 表格 height:100%，
//     高度链全部由 CSS 定（见样式段），无需 JS 参与。

// 读取当前生效规则与说明文案
const loadRules = async () => {
  try {
    // 1. 拉取当前生效的规则、说明文案与可选项目录
    const res = await getQcRules()
    // 2. 回填规则本体与自然语言说明
    rules.value = res.data?.rules || null
    descriptions.value = res.data?.descriptions || []
    // 3. 回填要素/格式目录与规则告警（供规则配置弹窗使用）
    catalogElements.value = res.data?.catalogElements || []
    catalogFormats.value = res.data?.catalogFormats || []
    ruleWarnings.value = res.data?.warnings || []
  } catch {
    // 拦截器已提示
  }
}

// 标准里的合格线。规则未就绪时给 null（显示「—」），不再退回出厂默认 ——
// 那个默认是后端出厂值的拷贝，管理员改过合格线后，等待期里界面会按旧值
// 算出「距合格线还差 N 分」，与服务端结论矛盾。
const qualified = computed(() => rules.value?.thresholds?.reviewUpper ?? null)

// 术语类型 key → 中文名：用目录，目录没有（后端新增类型 / 未加载）时回退 key 本身。
const typeName = (k) => catalogElements.value.find((e) => e.typeKey === k)?.name || k
// 术语归一的类型（哪些做「原文 → 标准词」归一）
const normTypeNames = computed(() => (rules.value?.normalization?.elementTypes || []).map(typeName))
// 术语标准化里勾选、但未开归一 → 其实体不写 normLevel、不计分（QcScorer 取交集）
const excludedTypeNames = computed(() => {
  const norm = new Set(rules.value?.normalization?.elementTypes || [])
  return (rules.value?.standardization?.elementTypes || []).filter((t) => !norm.has(t)).map(typeName)
})
// 实际计分类型 = 标准化勾选 ∩ 归一范围 —— 面板显示这一份，才是服务端真正用的口径
const scoredTypeNames = computed(() => {
  const norm = new Set(rules.value?.normalization?.elementTypes || [])
  return (rules.value?.standardization?.elementTypes || []).filter((t) => norm.has(t)).map(typeName)
})

// 拉取当前范围的扣分聚合（按类型、按项、分级分布）
const loadDedStats = async () => {
  // 1. 置加载态：本范围扣分构成整块进入 loading
  dedLoading.value = true
  try {
    // 2. 按当前范围拉取扣分聚合（按类型 / 按项 / 分级分布）
    const res = await getDeductionStats(params())
    // 3. 回填聚合结果，供横条图与明细表渲染
    dedStats.value = res.data
  } catch {
    // 拦截器已提示
  } finally {
    dedLoading.value = false
  }
}

// 最大扣分点数：在 barWidth 里每次调用都 Math.max 一遍时，
// barWidth 又在模板里每行调一次 —— 渲染 N 行就是 N 次全量扫描。
const maxDeductPoints = computed(
  () => Math.max(1, ...(dedStats.value?.byType || []).map((t) => t.points))
)

// 条形宽度：按最大扣分点数归一
const barWidth = (points) => Math.round((points / maxDeductPoints.value) * 100) + '%'

// 组装接口参数：dateRange 是 [起, 止] 两元素数组，缺任一个都视为未选
const params = () => {
  // 1. 取日期区间（RangeFilter 给出的是 [起, 止] 两元素数组）
  const d = filters.dateRange
  // 1.1 取导入时间区间：独立维度，同样两端齐全才发
  const ir = filters.importRange
  // 2. 组装接口参数：起止缺任一端都按未选处理，空串交给后端忽略
  return {
    department: filters.department || '',
    start: d && d.length === 2 ? d[0] : '',
    end: d && d.length === 2 ? d[1] : '',
    importStart: ir && ir.length === 2 ? ir[0] : '',
    importEnd: ir && ir.length === 2 ? ir[1] : '',
    grade: filters.grade || ''
  }
}

// ===== 规则配置（有写权限者）=====
// 弹窗本体抽为 components/QcRulesDialog.vue：本页只负责打开，以及保存后刷新标准摘要
const rulesVisible = ref(false)
// 打开规则配置：规则尚未加载时先补拉一次，保证弹窗有内容可编辑
const openRules = async () => {
  if (!rules.value) {
    await loadRules()
  }
  rulesVisible.value = true
}
// 保存 / 恢复默认成功后就地刷新标准与说明（无需重进页面）
const applyRules = (res) => {
  rules.value = res.data?.rules || rules.value
  descriptions.value = res.data?.descriptions || descriptions.value
  ruleWarnings.value = res.data?.warnings || []
}
// ===== 预检列表 / 扣分明细 =====
// 分级不再单独持有：统一由上方「范围查询」的 filters.grade 驱动，
// 否则同一页会出现两个互不相干的分级口径
// 预检列表状态
const precheckPage = ref(1)
const precheckSize = ref(20)

// 28.12：预检列表把「非合格」行整行高亮 —— 质控场景就是来找缺陷病历的，
// 逐行看分级标签不如整行底色来得快。分级名口径来自 utils/grade，不另立标准。
const precheckRowClass = ({ row }) => (row.grade && row.grade !== GRADE_OK ? 'qc-defect-row' : '')
// 预检列表加载失败：与「范围内确实没有病历」区分开（三态统一）

// 加载预检列表；传数字即跳到该页
// latest-wins：发起时取号，回来时号不是最新就整体丢弃 —— 快速连点翻页时慢的旧响应
// 不覆盖新结果，也不提前收掉 loading（范式同 components/TermChips.vue 的候选查询）
// 列表骨架统一走 usePagedList：失败保留已有行并标记失败（空态据此给重试入口）
const {
  list: precheckRows, total: precheckTotal, loading: precheckLoading,
  failed: precheckFailed, load: loadPrecheckList
} = usePagedList({
  fetcher: (signal) => searchRecords({ ...filters, page: precheckPage.value, pageSize: precheckSize.value }, { signal }),
  extract: (res) => ({ list: res.data?.records, total: res.data?.total }),
  clearOnFailure: false
})

// 对标 E5「可分享视图」：整页筛选 + 预检列表分页同步到 URL。
// filters 是整页共用条件（同时喂给批量提交与预检列表），precheckPage/Size 是预检列表分页 ——
// 正好是组合式期望的形状。在 setup 阶段同步还原，onMounted 的首次加载自动带上条件。
useUrlFilters(filters, precheckPage, precheckSize)

// 加载预检列表；传数字即跳到该页
const loadPrecheck = async (p) => {
  if (typeof p === 'number') precheckPage.value = p
  await loadPrecheckList()
}

// B3 列头排序（评分 / 接诊时间）：写入 filters 回第 1 页重查。
// sortBy/sortOrder 随 useUrlFilters 入 URL；这两个键随重算/扣分统计发给 FiltersDTO
// 端点时被 Jackson / Spring 绑定忽略（未知字段），不影响范围语义。
const onPrecheckSortChange = ({ sortBy, sortOrder }) => {
  filters.sortBy = sortBy
  filters.sortOrder = sortOrder
  loadPrecheck(1)
}

// 每页条数变化回到第 1 页
const handleSizeChange = () => {
  precheckPage.value = 1
  loadPrecheck()
}

// 查询按钮 loading：两块数据任意一块在加载就转（范围查询是整页口径，刷新时各块必须一起走）
const queryLoading = computed(() => precheckLoading.value || dedLoading.value)
// 应用筛选：两块一起刷新（整页口径）
const applyFilters = () => {
  loadPrecheck(1)
  loadDedStats()
}
// 重置筛选并立即重新查询：清空全部条件（含导入时间），回到「全库」口径 —— 与初始进入页面一致
const resetFilters = () => {
  filters.department = ''
  filters.dateRange = null
  filters.importRange = null
  filters.grade = ''
  applyFilters()
}

// ===== 质控评分计算（§七 L5/L6：异步任务）=====
// 重算已从「同步等结果」改为「提交拿 taskId → 2s 轮询进度 → 终态提示分级汇总」。
// 同步跑 40000 条会把请求挂到超时，用户关页面任务也还在跑；异步后可以离开再回来。
const recomputing = ref(false)
// 取消请求在途：按钮进入 loading，避免连点发出第二次 cancel
const cancelling = ref(false)
// 仅重试失败请求在途
const retrying = ref(false)
// 当前任务进度：{ done, total, status, ... }，用于按钮上的进度文案
const recomputeProgress = ref(null)
// 历史任务详情弹窗（终态任务点「查看」时用，见 viewTask 注释）
const taskDetail = ref(null)
const taskDetailVisible = ref(false)
// 轮询句柄；null 表示当前没有在轮询
let pollTimer = null

// 终态判定：不再变化的状态
const isActiveTask = (t) => !!t && (t.status === 'QUEUED' || t.status === 'RUNNING')

// 「最近重算任务」清单里只要还有在跑的批次，卡片就点亮边框流光（进行中的视觉提示）
const anyTaskActive = computed(() => (taskList.value || []).some(isActiveTask))

// 按钮文案：运行中显示进度，终态回到常态
const recomputeButtonText = computed(() => {
  const t = recomputeProgress.value
  if (!isActiveTask(t)) return '质控评分计算'
  return t.status === 'QUEUED' ? '重算排队中…' : `重算中 ${t.done} / ${t.total}…`
})

// 工具条进度条百分比（I7）：按钮文案只有「x / y」，看不出推进快慢。
// total 为 0（刚提交、分母还没算出来）时给 0，避免除零；上限 100 防后端回包越界
const recomputePercent = computed(() => {
  const t = recomputeProgress.value
  if (!t || !t.total) return 0
  return Math.min(100, Math.round((t.done / t.total) * 100))
})

/**
 * 进度条的两态配置（统一口径见 Governance.vue 的清洗进度条）。
 *
 * 排队中（total 还没算出来）、或一条都还没处理完时，recomputePercent 为 0 ⇒
 * 填充宽度就是 0（el-progress 的填充宽度恒等于 percentage%，见 Element Plus
 * progress.vue 的 barStyle），条子静止且什么都看不见。这段时间改用不确定流动条
 * 只表达「在推进」，不显示百分比数字，避免暗示一个并不存在的精确进度；
 * 有可信数字后切回真实百分比，条纹继续流动表示仍在处理。
 *
 * 本条只在任务运行时渲染（模板里的 v-if），故不必再判终态。
 */
const recomputeBar = computed(() => {
  const t = recomputeProgress.value
  // 1. 还没有任何推进 ⇒ 没有可信数字，走不确定态
  if (!t || !t.done) {
    // percentage 必须给 100：不确定动画是在「100% 宽」的填充上左右滑动，给 0 就看不见
    return { percentage: 100, indeterminate: true, striped: false, stripedFlow: false, showText: false }
  }
  // 2. 有可信数字 ⇒ 真实百分比 + 条纹流动
  return {
    percentage: recomputePercent.value,
    indeterminate: false,
    striped: true,
    stripedFlow: true,
    showText: true
  }
})

// 停掉轮询并清空句柄，防止重复启动或组件卸载后继续发请求
const stopPoll = () => {
  if (pollTimer) {
    clearTimeout(pollTimer)
    pollTimer = null
  }
}

// 进度轮询：2s 一次（与 NlpExtract 的批量解析同频率），终态自动停
const pollTask = async (id) => {
  // P4.8 同款（NlpExtract.vue:780）：页面不可见时不发请求，但仍把定时器续上 ——
  // 后台标签页每 2s 打一次接口纯属浪费；直接 return 会让轮询永久停摆，故重排而非丢弃
  if (document.visibilityState !== 'visible') {
    pollTimer = setTimeout(() => pollTask(id), 2000)
    return
  }
  try {
    const res = await getQcBatch(id)
    const t = res.data || {}
    recomputeProgress.value = t
    if (!isActiveTask(t)) {
      // 终态：提示分级汇总 + 刷新两块依赖评分的列表
      stopPoll()
      ElMessage.success(
        t.status === 'COMPLETED'
          ? `重算完成：合格 ${t.qualified}，待复核 ${t.pendingReview}，无效 ${t.invalid}，失败 ${t.failed}`
          : `重算${t.status === 'CANCELLED' ? '已取消' : t.status === 'INTERRUPTED' ? '被中断（服务重启，可重新提交）' : '失败'}：已处理 ${t.done} / ${t.total}`
      )
      loadPrecheck(1)
      loadDedStats()
      loadTaskList()
      return
    }
    pollTimer = setTimeout(() => pollTask(id), 2000)
  } catch {
    // 轮询失败不重试：任务多半已被清理或服务异常，停止即可，用户可刷新页面看结果
    stopPoll()
  }
}

// 质控评分计算：二次确认后提交异步任务，轮询进度直到终态
const handleRecompute = async () => {
  // 1. 确认框的条数要现取：precheckTotal 是「预检列表上一次查询」的 total，而筛选条上的
  //    「今天」只填时间、不触发查询（全站约定），用户填完直接点重算时它还是旧范围的数字 ——
  //    选「导入今天」后确认框写 34184 条、实际只重算 2 条。与清洗页同一做法：
  //    确认前用 /records/count 按 filters 现数一遍；数不到就退回列表 total，不阻塞提交。
  const affected = await countRecords({ ...filters })
    .then((res) => (Number.isFinite(Number(res.data)) ? Number(res.data) : precheckTotal.value))
    .catch(() => precheckTotal.value)
  if (!(await confirmBox(
      `将按质控规则重算当前筛选范围内 ${affected} 条病历的评分与分级（覆盖现有分数），确认？`,
      '质控评分计算',
      { type: 'warning', confirmButtonText: `确认重算 ${affected} 条`, cancelButtonText: '取消' }))) {
    return
  }
  // 2. 置重算态：按钮进入 loading，避免重复触发
  recomputing.value = true
  recomputeProgress.value = null
  stopPoll()
  try {
    // 3. 按当前范围提交重算（只拿 taskId，不等结果）
 // 带幂等键 —— 一次用户动作一个键；网关/代理重放同一请求时键相同，
    //    服务端会返回同一条任务，不会又建一条。用户再点一次是新意图，故每次执行都新生成。
    const res = await recomputeQc({ filters: { ...filters }, requestKey: crypto.randomUUID() })
    const t = res.data || {}
    recomputeProgress.value = t
    loadTaskList()
    // 4. 空范围提交出来的是 total=0 的任务：直接当完成，不必轮询
    if (isActiveTask(t)) {
      pollTask(t.id)
    } else {
      ElMessage.success('重算完成：范围内没有需要重算的病历')
    }
  } catch {
    // 拦截器已提示（超上限 / 已有任务在跑）
    stopPoll()
  } finally {
    // 4. 按钮立刻解锁：进度由 recomputeProgress 单独表达，不该让按钮一直转圈
    recomputing.value = false
  }
}

// 取消重算：只发取消信号，不自己把状态改成 CANCELLED ——
// 终态以服务端轮询结果为准，避免本地先行乐观更新后与真实状态分叉。
const handleCancelRecompute = async () => {
  const t = recomputeProgress.value
  if (!isActiveTask(t)) return
  if (!(await confirmBox(
      '取消后已处理完的病历会保留结果，剩余病历不再重算。确认取消？',
      '取消重算',
      { type: 'warning', confirmButtonText: '取消重算', cancelButtonText: '继续计算' }))) {
    return
  }
  cancelling.value = true
  try {
    await cancelQcBatch(t.id)
    ElMessage.info('已请求取消，正在收敛…')
    // 轮询若已停（失败分支）则重新接上，否则等下一次 2s 轮询拿到 CANCELLED 终态
    if (!pollTimer) pollTask(t.id)
  } catch {
    // 拦截器已提示（任务已结束 / 无权取消）
  } finally {
    cancelling.value = false
  }
}

// 仅重试失败：按原任务失败集合重新提交一个只跑这批病历的重算任务，随后轮询新任务
const retryFailed = async (taskId) => {
  if (!(await confirmBox('将对本次失败的那批病历重新提交重算（不重跑已成功的），确定？', '仅重试失败'))) {
    return
  }
  retrying.value = true
  try {
    const res = await retryQcBatchFailed(taskId)
    const t = res.data || {}
    recomputeProgress.value = t
    loadTaskList()
    if (isActiveTask(t)) {
      pollTask(t.id)
    }
    ElMessage.success(`已提交，计划重试 ${t.total} 条`)
  } catch {
    // 拦截器已提示（无失败记录 / 已有任务在跑）
  } finally {
    retrying.value = false
  }
}

// ===== 最近重算任务清单（T1）=====
// 页面只表达「当前/最近一次」任务时：刷新或切页返回能接上在跑的那条，
// 但已结束的任务详情无处可看。后端列表接口回包是 { tasks, truncated, limit }（不是裸数组），
// 截断标记要显式说出来 —— 页面不能自己写死「最多 50 条」，不足 50 条时那句话本身就是错的。
const taskList = ref([])
const taskListTruncated = ref(false)
const taskListLimit = ref(50)
// 「只看有失败的」：长任务要能一眼找到出过错的批次，不必逐条看状态
const onlyFailedTasks = ref(false)

// 拉取最近任务；失败静默（拦截器已提示），不阻塞页面其余部分。返回任务数组供复用。
const loadTaskList = async () => {
  try {
    const res = await listQcBatch()
    const tasks = res.data?.tasks || []
    taskList.value = tasks
    taskListTruncated.value = res.data?.truncated === true
    taskListLimit.value = res.data?.limit || 50
    return tasks
  } catch {
    // 拦截器已提示
    return []
  }
}

// 状态文案：与上方进度提示同一口径，避免列表里出现 QUEUED/RUNNING 这类裸码
const taskStatusText = (t) => {
  switch (t.status) {
    case 'QUEUED': return '排队中'
    case 'RUNNING': return `进行中 ${t.done}/${t.total}`
    case 'COMPLETED': return '已完成'
    case 'CANCELLED': return '已取消'
    case 'INTERRUPTED': return '已中断（可重跑）'
    case 'FAILED': return '失败'
    default: return t.status
  }
}

// 回看某条历史任务的进度与失败明细：列表接口不带 failures（省流量），明细走详情接口。
// 若点到的其实还在跑，则接上轮询；否则停轮询（已结束的任务不该再动）。
const viewTask = async (id) => {
  try {
    const res = await getQcBatch(id)
    const t = res.data || null
    recomputeProgress.value = t
    if (isActiveTask(t)) {
      // 还在跑：接上轮询，进度条与失败计数就在页面上，不需要弹窗
      pollTask(id)
      return
    }
    stopPoll()
    if (!t) {
      ElMessage.warning('该任务已不存在或已被清理')
      return
    }
    // 终态：弹窗给出这条任务的完整结论（含 0 失败的正常任务）
    taskDetail.value = t
    taskDetailVisible.value = true
  } catch {
    // 拦截器已提示
  }
}

// 回到本页时接上正在跑的重算任务。
//
// 重算是长任务（几千条要跑几分钟），用户切到别的页面再回来时本组件已重新挂载，
// recomputeProgress 回到 null —— 不接的话页面看起来「什么都没发生」，而任务其实还在后台跑，
// 且此时点「重算」只会被幂等保护拒绝（「已有重算任务在排队或运行中」），用户无从知道它跑到哪了。
// 列表接口本就只返回本组织的任务，直接找状态为排队/进行中的那条接着轮询即可
// （后端保证同一组织同时只有一条重算任务在跑，故取首条即可）。
const resumeRunningTask = async () => {
  const tasks = await loadTaskList()
  const running = tasks.find((t) => isActiveTask(t))
  if (!running) {
    return
  }
  recomputeProgress.value = running
  pollTask(running.id)
}

// 组件卸载时停掉轮询，避免离开页面后还在发请求
onBeforeUnmount(stopPoll)

// 扣分明细改回弹窗；关闭时只收起、不清数据，避免关闭动画期间内容闪空
const detail = ref(null)
const detailVisible = ref(false)
// 该病历的结构化数据（供弹窗列出「未命中标准词典」的具体词）。拿不到就保持 null，
// 弹窗退化为只显示原因行 —— 列表是增强，不能因为取数失败挡住弹窗本身。
const detailStructured = ref(null)
// 该病历**库里已落库**的评分（null = 尚未评分；undefined 不用，取数失败时保持 null 不提示）
// 用途：未评分的病历点「扣分明细」，弹窗里显示的是现算预检分，与列表「—/—」看着矛盾，
// 弹窗据此补一行说明。取数失败时不提示，避免误报。
const detailStored = ref(null)

// 打开扣分明细：按病历 ID 单独取一次评分结果；评分与结构化数据并行拉取
const openDetail = async (recordId) => {
  detailStructured.value = null
  detailStored.value = null
  try {
    // 1. 按病历 ID 单独取一次评分结果
    const res = await qcScore({ recordId })
    // 2. 回填明细数据（分数 / 分级 / 扣分列表）
    detail.value = res.data
    // 3. 并行拉原始病历（含 structuredData），失败不阻断弹窗
    getRawRecord(recordId)
      .then((r) => {
        detailStructured.value = r?.data?.structuredData ?? null
        // 5. 记下库里已落库的评分：null 表示这条病历还没评分（弹窗要说明本单是预检）
        detailStored.value = {
          score: r?.data?.score ?? null,
          grade: r?.data?.grade ?? null
        }
      })
      // 吞掉失败：结构化数据只是弹窗里的补充展示，接口报错时保持「未解析」形态即可，弹窗照常打开
      .catch(() => {})
    // 4. 打开弹窗
    detailVisible.value = true
  } catch {
    // 拦截器已提示
  }
}

// 只收起弹窗、不清 detail，避免关闭动画期间内容闪空

// 进页面：规则 + 预检列表 + 扣分构成并行拉取；另接上可能仍在跑的重算任务
onMounted(() => {
  loadRules()
  loadPrecheck(1)
  loadDedStats()
  resumeRunningTask()
})
</script>

<style scoped>
/* 条内右端动作组。
   原 .page-actions 独占页首一行，与 .scope-bar 各占一块、中间空一格，读作两个区块。
   现在 margin-left:auto 推到条右端，窄屏换行后仍贴右；
   垂直方向 align-items:center 让说明文字与按钮中线对齐，
   中线由 .scope-bar 的 align-items:center 与同排控件统一。 */
.bar-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: var(--sp-3);
  flex-wrap: wrap;
}
/* 筛选与右侧动作同排；一排放不下时整条按行折，动作组落到第二行右端，
   不把筛选控件挤到彼此重叠（筛选项不参与收缩，硬压只会溢出到按钮下面）。 */
.qc-scope {
  flex-wrap: wrap;
  gap: var(--sp-2);
  row-gap: var(--sp-3);
}
/* 筛选条按内容宽度排布，剩余空间由右侧动作组的 margin-left:auto 吸收，
   这样动作组始终贴条右端，筛选项也不会被压窄 */
.qc-scope .range-filter {
  flex: 0 1 auto;
  min-width: 0;
}
/* 筛选控件不参与收缩：宁可整条留白变窄，也不把日期框压成一个图标 */
.qc-scope .rf-item,
.qc-scope .rf-import .el-date-editor {
  flex-shrink: 0;
}
.qc-scope .bar-actions {
  flex: none;
  margin-left: auto;
}
/* 窄屏筛选折行后，「查 询 / 重置」跟条右端的动作组一起靠右，
   第二行不再从左边空白处起步 */
@media (max-width: 1439px) {
  .qc-scope .qc-search-btn {
    margin-left: auto;
  }
}
/* 重算进度条：贴在按钮行下方，限宽避免横贯整块面板 */
.recompute-progress {
  max-width: 420px;
  margin-top: var(--sp-2);
}
/* 失败清单：终态后展示失败的是哪条、为什么，并提供「仅重试失败」入口 */
.recompute-failures {
  margin-top: var(--sp-3);
  padding-top: var(--sp-3);
  border-top: 1px dashed var(--line-soft);
}
.recompute-failures .rf-hd {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: var(--sp-2);
}
.recompute-failures .rf-actions {
  margin-top: var(--sp-2);
}
/* 历史任务详情弹窗：键值成对排布，长值（任务ID/时间区间）自动换行不撑破弹窗 */
.task-detail {
  display: grid;
  gap: var(--sp-2);
}
.task-detail .td-row {
  display: flex;
  gap: var(--sp-3);
  font-size: var(--fs-sm);
  line-height: 1.6;
}
.task-detail .td-k {
  flex: 0 0 88px;
  color: var(--text-sub);
}
.task-detail .td-v {
  flex: 1;
  min-width: 0;
  color: var(--text-main);
  word-break: break-all;
}
.task-detail .td-v.mono {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: var(--fs-xs);
}
.task-fail {
  margin-top: var(--sp-3);
  padding-top: var(--sp-3);
  border-top: 1px dashed var(--line-soft);
}
.task-fail .rf-hd {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: var(--sp-2);
}
.task-ok {
  margin-top: var(--sp-3);
  font-size: var(--fs-xs);
  color: var(--text-sub);
}
/* 最近重算任务清单（T1）：用户指令「最近任务用滑动条、不要无限增加长度」——
   表体固定高度，超出内滚，不再随任务条数撑高到页面底部。
   这组「最多 N 条 / 只看有失败的」从正文首行挪进卡头右侧，
   所以要取消卡头标题的字号与字重（否则提示语跟着变粗变大、行高被顶到 30+）。 */
.rt-hd {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  font-size: var(--fs-xs);
  font-weight: normal;
  color: var(--text-sub-strong);
  white-space: nowrap;
}
.rt-hd :deep(.el-checkbox) {
  margin-left: var(--sp-2);
  height: auto;
}
.rt-hd :deep(.el-checkbox__label) {
  font-size: var(--fs-xs);
  font-weight: normal;
}
.rt-trunc {
  margin-left: var(--sp-2);
  color: var(--ochre-text);
}
/* 扣分构成与 AI 预检左右并排（写法与 Dashboard 的 .grid-2 一致）：
四张卡纵向堆到 1235px、第 4 块落在屏外（L2）。
   面板自带 var(--sp-3) 下边距，网格内改由 gap 供间距（:deep 置 0），避免双重留白；
   容器自己补 14px，与卡间节奏一致 */
.grid-2 {
  display: grid;
  /* ⚠️ 列必须用 minmax(0, …)：右栏 AI 预检表列宽合计 ~936px，其 min-content 会把
     默认的 1fr（= minmax(auto,1fr)）撑破 —— 整行越出 main 右缘、页面出现横向滚动条
     （1366/1600 两档会踩到）。minmax(0,…) 允许列收缩，表内容由表格自身的横向滚动
     承接（滚动条已全局放开，可见可拖）。


     左列比例与下方 .task-std-row 统一成 1.15 : 1.6。1 : 1.9 时 ——
     本卡左栏 490、任务卡左栏 594（上一轮为把 6 列表格撑开改的），两行左缘不齐。
     现在两行同一比例，1695 视口左栏都 594；代价是右栏 AI 预检表从 931 收到 836，
     横向滚动量多 95px（该表本来就按「横向滚动可达」设计，见上方注释）。 */
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1.6fr);
  gap: var(--sp-3);
  margin-bottom: var(--sp-3);
}
.grid-2 :deep(.panel) {
  margin-bottom: 0;
  display: flex;
  flex-direction: column;
 /* 「空页面的话内容什么都显示不出来，要设置一个最小值能把空列表状态显示完全」：
     右表是 contain:size 的（高度不吃内容影响），空范围时整行高度由左卡那句「本范围内没有扣分项」
     决定，只有 210px —— 表体只剩 60px，`筛选范围内没有病历` 那张 el-empty 有 267px，
     于是整块画在表体外面、什么都看不见。这里给每张卡一个 430px 的下限：
     49 卡头 + 14 内边距 + 310 表（33 表头 + 267 空态 + 余量）+ 10 + 32 分页 + 14 ≈ 430。
     有数据时行高 521 > 430，照旧由内容决定，一点都不动。 */
  min-height: 430px;
 /* 表格默认长度会把最后一行字遮挡：
     上一轮为「调小」给两卡压了固定 520 高，但定高模式下表体可视高不是行高的整数倍，
     最后一行就永远只露半截。改回「高度由内容决定、表格只在超过上限后内滚」，
     这样内容不满时整表完整显示，内容超出时滚动条可滚到最后一行 —— 与下方
     「最近重算任务」的 max-height 口径一致。两卡仍由 grid 默认 stretch 拉成等高。 */
}
/* 「这种边框也要对齐」：左卡内 Top 扣分项表格到卡片中部就截断，
   下面到「分级分布」之间空出 300+px，表格边框与右侧 AI 预检表的边框完全错位。
   原因是 .panel-bd 与它的内层 div 一直是普通 block，.fill-table--left 的 flex:1
   没处生效，表格只按内容高排。
   补上纵向弹性链（panel-bd → 内层 div → .fill-table--left），表格 height:100%
   随之拉到底，「分级分布」被推到卡底，两卡内部边框、卡片外框都与右卡对齐。 */
.ded-card :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.ded-card :deep(.panel-bd) > div {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
/* 用户指令升级：两卡列宽要与上方 .grid-2 的两列**对齐** ——
   最近重算任务 = 本范围扣分构成（第 1 列），质控评分标准 = AI 预检列表 / 扣分明细（第 2 列）。
   所以不复用 flex 自定义比例，直接照抄 .grid-2 的列模板（minmax(0,1fr) / minmax(0,1.45fr)）
   与同一个 gap，两行卡才会逐像素对齐。 */
.task-std-row {
  display: grid;
 /* 表格没撑满：1 : 1.9 时左卡只有 490 宽，
     6 列表格挤到日期列出省略号，而右卡 931 里「口径说明/规则配置」只用掉一半。
     1.15 : 1.6（1695 视口 583 : 836）：表格拿到 555 的内容宽，
     右卡仍够两列 label/value 平铺。 */
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1.6fr);
  gap: var(--sp-3);
  margin-bottom: var(--sp-3);
  align-items: start;
}
.task-std-row :deep(.panel) {
  margin-bottom: 0;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
/* 用户指令：评分标准卡的高度与左侧「最近重算任务」一致，内容超出走上下滚动条
   （点开「查看完整规则说明」之后同理，只在卡内滚，不撑高整行）。
   左卡高度是稳定的 479（卡头 + 提示行 + 表格 max-height 360），两卡统一取 480；
   正文层各自 overflow-y:auto —— 环断在这里（不给 .panel-bd 定高 + 滚动）的话，
   右卡会被内容（尤其是折叠区展开后）顶高，行高跟着变，两卡就不等长了。 */
.task-std-row__task,
.task-std-row__std {
 /* 下面两个列表相对上面两张卡调小：457 → 245（1884×997），
 约为上排 521 的一半；同档主区滚动量 212 → 0，整页正好一屏（下沿 971，余 10px）。
     三段 clamp 的作用：
       - 下限 240：窗口再矮也不至于把「最近重算任务」压成两三行；
       - 中间 100vh-752：跟随窗口收缩/放大，与上排保持同一比例关系；
       - 上限 320：大屏上不无限长高，始终明显矮于上排。
     起表格不再按「卡高 - 120」给 max-height，改成吃满正文（见下方
     .fill-table--task）：卡高只有这一处定义，表格跟着走，不用再同步两处数字。 */
  height: clamp(240px, calc(100vh - 752px), 320px);
  min-height: 0;
}
.task-std-row__task :deep(.panel-bd),
.task-std-row__std :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
}
/* 表单没有撑满列表容器：左卡正文改成纵向弹性容器，
   给 .fill-table--task 一个「确定高度」——等高链上任一环没有 flex/高度，
   百分比高度就会静默退化成 auto，表格缩回内容高、卡底再空一块（同 .grid-2 那条注释）。 */
.task-std-row__task :deep(.panel-bd) {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
/* ⚠️ 选择器多带一层 .task-std-row__task：文件后半还有一条通用的
   `.fill-table { flex: 0 0 auto }`，同特异度、源码在后，会把这里的 flex 压回去
   （第一次改就踩到了：表格仍是 1099 的内容高）。 */
.task-std-row__task .fill-table--task {
  /* 吃满卡内剩余高度；表格自身 height="100%"，数据不满时空白落在表体内、行多时表体内滚。
     ⚠️ flex-basis 必须是 0，不能是 auto：auto 时这个 div 的高度由内容（26 行的表格 1099px）
     决定，`height:100%` 就没有可解析的确定高度，会退化成内容高、整张表撑出卡外
     （gap 为 -916）。写成 1 1 0 后表格 169 = 正文内容区高，底部 0 留白。 */
  flex: 1 1 0;
  min-height: 0;
}
/* 右卡正文层改成纵向 flex：滚动容器里百分比高度不可靠（details 只到 355px，
   下部仍空 120px），改用「父 flex + 子 flex:1」把 details 拉到正文层高度 */
.task-std-row__std :deep(.panel-bd) {
  display: flex;
  flex-direction: column;
}
/* 任务清单为空（卡被 v-if 摘掉）时只剩评分标准：单列占满整行，
   否则它会落进第 1 列的窄位、展开内容被挤 */
.task-std-row--taskless {
  grid-template-columns: minmax(0, 1fr);
}
.task-std-row__task {
  min-width: 0;
}
/* 任务清单表：列宽改由模板 width 决定（见上方注释），这里只负责密排行距。
   6 列挤在 462px 里，20px 的左右内边距要占掉 120px —— 收到 6px，
   日期与 5 位数字才站得下（不是靠内边距把溢出藏起来）。 */
.task-std-row__task :deep(.el-table .cell) {
  white-space: nowrap;
  padding-left: 6px;
  padding-right: 6px;
}
.task-std-row__std {
  min-width: 0;
  overflow: hidden;
}
/* 用户反馈「下部显得空白」：让正文在卡内撑满（卡高固定，正文 flex:1）。
   摘要行、卡底折叠条都撤了，这里只负责把网格顶到正文顶、多余高度留卡底 */
.task-std-row__std .std-panel {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  box-sizing: border-box;
}
.task-std-row__std .std-body {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.task-std-row__std .std-grid {
  flex: 1 1 auto;
  align-content: start;
  padding-bottom: var(--sp-1);
}
.task-std-row__std .st {
  /* 顶对齐：长值（术语归一那串类型）折行时标签不再吊在行中间 */
  align-items: flex-start;
  min-height: 26px;
}
/* 两卡等高 + 卡内表格吃满剩余高度，全部交给布局本身 =====
   等高：.grid-2 是 grid，行内两项默认 align-items: stretch，行高取两者较大的
        内容高，矮的那张被拉平 —— 不需要任何 JS 参与。
   吃满：① 两张卡都改成纵列弹性容器（.panel 本身是块状、正文高度由内容决定，
           只给正文加 flex 没有「可分配空间」—— flex-basis:0 会把正文压成 0 高、
            内容溢出到卡外，卡片只剩卡头）；
         ② 正文（.panel-bd）拿到确定高度后自己也是纵列容器，把确定高度传给
            卡内需要「吃满」的那块（.fill-table：flex:1 吃剩余空间）；
         ③ .fill-table 里的 el-table 用 height="100%"（EP 把这个字符串直接写进
            根元素 style，纯 CSS 解析），数据不满时空白落在表体内、行多时表体内滚。
   ⚠️ 这条链上任一环的高度必须是「确定的」：环断裂（例如中间夹一层没有 flex/高度的
      普通 div）时百分比高度会静默退化成 auto，表现为表格缩回内容高、卡片底部空一块。 */
.grid-2 :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: auto;
}
/* 左卡正文（v-loading 包装层）：内容居中，保证「本范围内没有扣分项 / 暂无可统计的
   评分结果」这类空态落在卡片中间，而不是顶在卡头下面把下面四百多像素全空着
   （1366/1680 两档 450px+）；safe center 让内容超出时退回顶部、不被推出可视区。
   有数据时 .fill-table 靠 flex:1 吃满剩余高度，居中自然无效、不影响常态。 */
.grid-2 > :deep(.panel:first-child) .panel-bd > * {
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  /* 单列布局（<1600px）时卡片高度由内容决定，正文在「统计中」这段还没有内容，
     卡片会缩成卡头一条、v-loading 的遮罩与转圈被压成 0 高。给正文一个下限，
     加载态与「范围内无扣分项」态都有正常的一屏内高度。 */
  min-height: 132px;
}
/* 加载态骨架占满卡内剩余高度：行从顶上排（safe center 对「撑满的子项」无效），
   读起来是「内容正在一条条来」，而不是悬在卡片正中的一截色带。 */
.grid-2 > :deep(.panel:first-child) .panel-bd .load-skel {
  flex: 1 1 auto;
}
/* 卡内「吃满剩余高度」的表格容器：flex 吃掉卡内剩余空间，表格自身 height="100%"。
   min-height 与固定档位一致（左 200 / 右 420），保证单列（<1600px，卡片高度
   由内容决定、百分比退化为 auto）时不会比那时更矮。 */
.fill-table {
  flex: 0 0 auto;
  min-height: 0;
}
.fill-table--left {
  /* 不撑高：表格自己按内容排（上限见模板的 max-height），多出来的高度留给下方「分级分布」 */
  flex: 0 0 auto;
  min-height: 0;
}
/* 用户指令：「Top 项 4 列要直接自适应所在 div 宽度」。
   EP 对「不设 width」的列一律按默认 80px 排布、不随容器拉伸（4 列合计 320 /
   容器 983，右侧空出 663），min-width 也被当成固定列宽。这里直接改 colgroup 的列宽为
   25%：header 与 body 两段 colgroup 同步，4 列随卡片宽度等比伸缩，永远撑满正文区。 */
.fill-table--left :deep(.el-table colgroup col) {
  width: 25% !important;
}
.fill-table--right {
 /* 改回吃满卡内剩余高度 —— 定 max-height 时表格在分页上方留一大块空白，
     与左卡内容底边对不齐。表格 height="100%"、分页贴卡底。
     contain:size 让这张表不再参与「卡该多高」的计算，卡片高度由左卡内容决定，
     否则 height:100% 会与网格自动行高互相撑高（整行涨到 966）。 */
  flex: 1 1 auto;
  min-height: 0;
  contain: size;
}
/* 右表外边距过大：在 DevTools 里选中右表的 ::after 右边框线，能看到那条线只有
   比卡片短一截。
   成因不在 padding：右表写死 height=790，卡片被左侧内容拉高后，表格下方空出
   一段，看上去就是「表格没撑满、外面留白」。
   留白与「最后一行只露半截」是同一个定高问题的两面 ——
   现在右表改为 max-height（内容不满则整表显示，超出则内滚），不再撑满卡片。 */
.grid-2 > :deep(.panel:last-child) :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
/* 右表同样要解决「最后一行只露半截」：
   右卡为「撑满卡片」用一串 min-height（根 360 / inner-wrapper 360 / empty-block 328 定高），
   那是为定高模式服务的；现在右表已改成 max-height（见模板 :max-height="360"），
   这些撑高下限全部撤掉，表格按内容排、超出 360 就内滚。
   空态由 el-table 自己的 empty-block 承接（不再定高 328，避免空态又和整行对齐打架）。 */
.grid-2 > :deep(.panel:last-child) .el-table {
 /* 右表上边框要与左侧第一行「核心字段缺失」同线：
     顶边距若写在 RecordTable 的行内 style 上（12px），那适用于「表格上方还有
     筛选行」的页面准备的；本卡上方只有卡头，多出的 12px 会把表头整体压低一格。
     现在由 RecordTable 的 flush prop 统一管（模板传 flush），这里不再需要 !important。 */
}
/* 空态左卡：显示「本范围内没有扣分项」(.ok) 时，紧随其后的「分级分布」标题(.sub-hd)
会悬在卡中部（.grade-chips 为空 h=0）。用 margin-top:auto 把它连同空 chips 一起推到卡底，
   形成顶部「无扣分项」+ 底部「分级分布」的沉底分布，与右栏空态对称；有数据时 .ok 不存在、
   此规则不命中，不回归。 */
.grid-2 > :deep(.panel:first-child) .panel-bd > div .ok + .sub-hd {
  margin-top: auto;
}
/* 报告口径：≥1600 档才左右并排；1366 档半幅宽连一行筛选都放不下，收回单列 */
@media (max-width: 1599px) {
  .grid-2 {
    grid-template-columns: 1fr;
  }
 /* 用户指令是「左右排列」，因此 .task-std-row 不跟 .grid-2 一起退回纵向：
     两卡始终同一行，宽度靠 .task-std-row__std 的 flex-shrink 自行让位 */
}
/* 截断 / 告警提示条：浅黄底，与错误红区分 */
.trunc-hint {
  background: var(--ochre-surface);
  border: 1px solid var(--cmp-qc-warn-border);
  color: var(--ochre-text);
  border-radius: var(--radius-md);
  padding: var(--sp-2) var(--sp-3);
  font-size: var(--fs-xs);
  margin-bottom: var(--sp-2);
}
/* 预检列表上方说明行 */
.precheck-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.precheck-bar > span:first-child {
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
}
/* 「无扣分项」等正向文案 */
.ok {
  padding: var(--sp-2);
  color: var(--ink-mid);
  font-size: var(--fs-xs);
}
/* 面板内二级标题（左竖线）：竖条改走伪元素，取值与面板标题同源（--hd-bar-*）。
   用 border-left 时高度跟着整行撑满，比面板标题那道 14px 短条长一截，同页并排时高低不齐 */
.sub-hd {
  position: relative;
  margin: var(--sp-4) 0 var(--sp-2);
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
  padding-left: calc(var(--hd-bar-w) + var(--hd-bar-gap));
}
.sub-hd::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  transform: translateY(calc(-50% + var(--hd-bar-nudge)));
  width: var(--hd-bar-w);
  height: var(--hd-bar-h);
  border-radius: var(--hd-bar-r);
  background: var(--ink-mid);
}

/* ===== 评分标准面板===== */
/* 以下 .std-title / .std-body / .std-cols / .std-col / .std-dim / .std-grade / .rule-card
   为旧标准面板样式；模板已改用 .std-grid / .st / .chip，这些类暂无引用（保留待清理） */
.std-title {
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
}
.std-body {
  padding-top: var(--sp-1);
}
.std-cols {
  display: flex;
  gap: 28px;
  align-items: flex-start;
}
.std-col {
  flex: 1;
  min-width: 0;
}
.std-dim {
  display: flex;
  align-items: baseline;
  gap: 10px;
  padding: var(--sp-2) 0;
  border-bottom: 1px dashed var(--line);
  font-size: var(--fs-xs);
}
.std-dim .sd-name {
  font-weight: bold;
  color: var(--ink);
  flex: 0 0 96px;
}
.std-dim .sd-desc {
  flex: 1 1 auto;
  color: var(--text-sub-strong);
}
.std-dim .sd-w {
  flex: 0 0 auto;
  color: var(--ochre-text);
  font-weight: bold;
}
.std-grade {
  padding: var(--sp-2) var(--sp-3);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  margin-bottom: 6px;
}
.std-grade.ok {
  background: var(--ink-light);
  color: var(--ink);
}
.std-grade.mid {
  background: var(--ochre-light);
  color: var(--ochre-strong);
}
.std-grade.bad {
  background: var(--danger-surface);
  color: var(--el-color-danger-dark-2);
}
.rule-card {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: 6px;
  border: 1px solid var(--line);
  border-left: 3px solid var(--ink-mid);
  border-radius: var(--radius-sm);
  background: var(--paper);
  font-size: var(--fs-xs);
  color: var(--ink);
}
.rule-card.tongue {
  border-left-color: var(--danger);
}

/* ===== 本范围扣分构成 ===== */
/* 按类型的扣分分布 */
.dist {
  margin-bottom: var(--sp-2);
}
/* 单行：类型名 + 横条 + 数值 */
.dist-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 6px;
  font-size: var(--fs-xs);
}
.dist-row .dr-l {
  flex: 0 0 130px;
  color: var(--ink);
}
.dist-row .dr-bar {
  flex: 1 1 auto;
  height: 12px;
  background: var(--paper);
  border-radius: var(--radius-md);
  overflow: hidden;
}
.dist-row .dr-bar i {
  display: block;
  height: 100%;
  background: var(--ochre);
}
.dist-row .dr-v {
  flex: 0 0 130px;
  text-align: right;
  color: var(--text-sub-strong);
}
/* 分级分布：胶囊标签 */
.grade-chips {
  display: flex;
  gap: var(--sp-2);
  flex-wrap: wrap;
}
.grade-chips .gc {
  font-size: var(--fs-xs);
  padding: var(--sp-1) var(--sp-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  color: var(--ink);
}

/* 复核闭环一行：与分级分布同档字号，不加边框，避免把整张卡再切成块 */
.closure {
  margin-top: var(--sp-2);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.closure b {
  color: var(--ink);
}

/* 典型错漏案例：一条一行。类型/项/扣分/登记号固定宽，原因占满剩余宽度并省略 ——
   原因是长文本（含未命中词、冲突描述），整句撑开会把卡片拉得很高 */
.case-hd {
  display: flex;
  align-items: baseline;
  gap: var(--sp-2);
  margin: var(--sp-4) 0 var(--sp-2);
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
}
.case-tip {
  font-weight: normal;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.case-list {
  display: flex;
  flex-direction: column;
  gap: var(--sp-1);
}
.case {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  width: 100%;
  padding: 5px var(--sp-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--paper);
  font-size: var(--fs-xs);
  text-align: left;
  cursor: pointer;
}
.case:hover {
  border-color: var(--ochre);
}
.case-type {
  flex: 0 0 auto;
  color: var(--ochre-strong);
}
.case-item {
  flex: 0 0 auto;
  color: var(--ink);
}
.case-pts {
  flex: 0 0 auto;
  color: var(--danger);
  font-weight: bold;
}
.case-reason {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-sub-strong);
}
.case-no {
  flex: 0 0 auto;
  color: var(--text-sub-strong);
}

/* ===== 规则配置弹窗 ===== */
.hd-action {
  margin-left: var(--sp-3);
}
/* 折叠区内的单条规则说明 */
.std-desc {
  font-size: var(--fs-xs);
  line-height: 1.9;
  color: var(--ink);
  padding: var(--sp-1) 0;
}
/* 标准：展开后横向吃宽度（auto-fit 多列），而不是竖着把页面拉长 ——
   原 flex-direction:column 每项独占一行，7 项 + 说明折叠区把展开态撑出一屏 */
.std-grid {
  display: grid;
 /* 内容显示不完全：改成 2 列 × 4 行的紧凑网格 ——
     短值成对（病历应包含｜缺失扣分 / 格式｜一致性 / 重复｜分级），
     两段长文（术语归一、术语标准化）各占通栏。行高合计约 154，正文 163 装得下。
     列用 minmax(0,1fr)：右列长句允许折行，不许把网格撑宽。 */
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  align-items: start;
  gap: 6px var(--sp-5);
}
/* 左短值 / 右长文不各用 .std-col 包着；display:contents 让 8 个 .st 直接成为网格项，
   顺序不变，只是不再各占一整列（这是取消「竖着排 6 行」的唯一改动，DOM 不动） */
.std-col {
  display: contents;
  min-width: 0;
}
/* 通栏项：术语归一 / 术语标准化（标签在左、长文本在右，省掉「标签单独一行」的 20px） */
.st--block {
  grid-column: 1 / -1;
  flex-direction: row;
  gap: 10px;
}
.st--block .st-k { flex: none; }
/* 一行：标签固定宽 + 值自适应。顶对齐（baseline 时，长文本把标签吊在半空） */
.st {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  font-size: var(--fs-xs);
  line-height: 1.6;
}
/* 成段说明：整块占满通栏宽度（标签在左，见上） */
/* 窄一档（1448 屏）：列变窄后长句折行更多，收紧列间距 */
@media (max-width: 1600px) {
  .std-grid { gap: 6px var(--sp-3); }
}
.st-k {
  /* 110 → 96：把宽度让给值列，短值（-12 / 未结构化 -6）不再被挤断行 */
  flex: 0 0 96px;
  color: var(--text-sub-strong);
}
.st-v {
  flex: 1 1 auto;
  color: var(--ink);
}
/* 要素标签（描边胶囊） */
.chip {
  display: inline-block;
  margin: 0 6px 2px 0;
  padding: 0 var(--sp-2);
  font-size: var(--fs-xs);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--ink-light);
  color: var(--ink);
}
/* 完整说明（评分口径弹窗里的条目） */
/* 摘要行与卡底折叠条都已撤掉（摘要与网格内容重复、折叠条改到卡头弹窗），
   正文直接贴着卡头，不再需要那条虚线分隔与上内边距 */
.std-panel {
  padding-top: 0;
}
/* 28.12：预检列表的缺陷行（分级非「合格」）整行浅赭石底。
   RecordTable 是本组件的子组件，行 DOM 在其内部，故用 :deep 穿透。 */
:deep(.qc-defect-row) > td.el-table__cell {
  background: var(--ochre-light);
}
</style>
