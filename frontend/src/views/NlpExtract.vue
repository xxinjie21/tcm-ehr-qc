<template>
  <div class="nlp-page" :style="pickerVars">
    <!-- 2026-12-02（用户：侧栏改文件树）：页级「单条解析 / 批量解析」切换条收进左侧树
         （/nlp-extract?tab=single|batch），这里不再画 —— 与病历数据页同一口径。
         下方右栏的 el-tabs 仍是纯内容容器（header 已隐藏），等高链全部沿用。 -->

    <!-- 服务状态提示条（25.7；2026-12-03 用户两轮批注：「改成顶部警告弹条」→
         「我要的是和未登录的页面的提示信息的那个弹条一样的」）：
         皮肤直接照抄全站那条 ElMessage（未登录 / token 失效时顶上弹出的「未登录或token失效」）——
         浅红底 + 浅红描边 + 2px 圆角 + 红色圆叉图标 + 14px 字，连位置都取同一条水平中线、同一个 16px 顶距。
         只改两点，因为它是**常驻**的、不是 3 秒就走：
         ① 多一个「重新探测」，服务恢复了能立刻再问一次；
         ② position: fixed —— 不占页面高度，出现/消失都不推任何内容（上一版整行条会让两栏上下跳 42px）。
         已有抽取结果时不显示（结果自带的 emptyReason 说的是抽取那一刻的真相，见 probeHint）。 -->
    <div
      v-if="probeHint"
      class="nlp-alert"
      :class="probeTone"
      data-no-reveal
      role="status"
      aria-live="polite"
    >
      <span class="na-mark" aria-hidden="true">
        <svg viewBox="0 0 16 16" width="16" height="16" focusable="false">
          <circle cx="8" cy="8" r="7.2" fill="currentColor" />
          <path d="M5.9 5.9 L10.1 10.1 M10.1 5.9 L5.9 10.1" stroke="#fff" stroke-width="1.4" stroke-linecap="round" />
        </svg>
      </span>
      <b class="na-hd">{{ probeTitle }}</b>
      <span class="na-text">{{ probeText }}</span>
      <!-- 探测结论是「此刻」的：服务恢复了但页面还是旧结论时，用户需要能手动再问一次 -->
      <el-button class="na-act" link type="danger" :loading="nlpProbing" @click="probeNlp(true)">重新探测</el-button>
    </div>

  <div class="split split-picker">
    <!-- ① 选择病历：看板式列表，常驻可见-->
    <div class="pane" ref="pickerPaneRef">
    <PanelCard>
      <!-- 2026-12-02（用户：卡头那一栏取消，数据时间挪走）：标题行与内容重复，整行去掉；
           查询/重置、共 N 条、数据时间收成筛选上方的一条紧凑工具条（24px 高，原来那行 49px） -->
      <div class="picker-bar">
        <!-- 2026-12-02（用户：所有查询/重置按钮大小与样式要一致）：去掉 size="small"，
             与其余页一样走默认档圆形按钮（同一套 30px 圆、主色/白底两档） -->
        <el-button type="primary" circle :loading="listLoading" title="查 询" aria-label="查 询" @click="search(1)">
          <AppIcon name="search" />
        </el-button>
        <el-button circle :disabled="listLoading" title="重置筛选条件" aria-label="重置筛选条件" @click="resetFilters">
          <AppIcon name="refresh" />
        </el-button>
        <span class="pf-count" title="点击行即载入该病历原文">共 {{ total }} 条</span>
        <FreshnessTag :time="loadedAt" reason="数据为本次页面读取时刻；解析/质控更新后请刷新" />
      </div>
      <!-- compact：这条筛选放在窄左栏卡片里（约 450px），用紧凑两列排布；
           不传这个 prop 的其它页面仍按整页单行排 -->
      <RangeFilter v-model="query" compact />

      <!-- max-height 与病历数据 / 人工复核同口径（420，2026-10-07 调档）：
           默认每页 20 行（2026-10-18 由 10 调为 20，与 Qc 页 AI 预检列表同口径），
           行数足以填满与右栏工作区等高后的卡片剩余高度，消除左栏大片留白。
           切 10 / 50 条时表体在固定高度内出内部滚动条，属预期。
           slim：左栏是窄分栏，8 列全渲染会把摘要挤没、并冒出不可发现的横向滚动条；
           slim 只留「病历ID(90) / 摘要 / 操作」三列（内容宽约 420px），其余信息在
           右侧详情区可见（载入后有完整原文与结构化结果）。不传 slim 的共用页不受影响。 -->
      <!-- P0-2：高度不再由 JS 按卡片实测反算（原 V5 的 useFillTableHeight），改由布局决定 ——
           外层 .fill-table 吃掉卡片剩余高度、表格自身 height="100%"（纯 CSS 解析）：
           左栏与右侧工作区等高后，表格填满卡片剩余高度，分页不再悬在卡底、
           表格下方也不再空一大块；420 仍是最小值（见 .fill-table--picker）。 -->
      <div class="fill-table fill-table--picker">
        <RecordTable
          ref="tableRef"
          slim
          :rows="rows"
          :loading="listLoading"
          loading-text="正在读取任务列表…"
          highlight-current
          :row-class-name="rowClass"
          height="100%"
          :action-width="90"
          @row-click="loadRecord"
        >
          <template #action="{ row }">
            <el-button link type="primary" @click.stop="loadRecord(row)">载入</el-button>
          </template>
          <template #empty>
            <!-- 与病历数据页同口径：范围筛选的列表，空态要说「无符合条件」而不是
                 Element 默认的「暂无数据」—— 后者读起来像系统没数据 -->
            <EmptyState :failed="listFailed" :loading="listLoading"
              text="无符合条件的病历" @retry="() => search(1)" />
          </template>
        </RecordTable>
      </div>

      <!-- 2026-10-19 分页器布局定高：原 layout="total, sizes, prev, pager, next, jumper"
          是 flex-wrap 流动布局 —— 总条数 34182 时 20 条/页的末页号是 4 位数「1710」，
          按钮行更宽把 jumper 挤到第三行（分页器高 124px）；切 50 条/页末页号 3 位数
          「684」放得下（84px）→ 分页器高度随页数位数变化，直接改变左栏/页面长度
          （用户反馈「20 条时长为 20、切 50 后长度变 21」即此）。
          改为固定两行结构：上一行 = 上一页/页码/下一页，下一行 = 每页条数/跳页，
          两行宽度都远小于栏宽，与总页数位数无关；total 移除（「共 N 条」已在左卡
          筛选行的提示里展示，不重复）。分页器恒高、切分页不再改变页面长度。 -->
      <!-- 2026-12-02：查询/重置、共 N 条、数据时间已上移到筛选上方的一条工具条，
           这里只剩分页器 -->
      <!-- 2026-12-02（用户：合并成一行）：原来「页码行 + 每页条数/跳页行」排两行 74px，
           现在压成一行 32px，表格多吃一截高度；页码数收成 5 个（末页 1710 时也只有
           「1 … 4 5 6 … 1710」7 格），每页条数与跳页缩到最小宽度，一行放得下、不换行 -->
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :page-sizes="PAGE_SIZES_STANDARD"
        :total="total"
        :pager-count="5"
        layout="prev, pager, next, sizes, jumper"
        :disabled="listLoading"
        class="picker-pager"
        @current-change="search"
        @size-change="handleSizeChange"
      />
    </PanelCard>
    </div>
    <!-- ② 工作区：高度跟随左卡实测值（pickerPaneH），内部滚动，底边与左卡齐 -->
    <div class="pane" :style="pickerPaneH ? { height: pickerPaneH } : null">

    <el-tabs v-model="activeTab" class="nlp-tabs">
      <!-- ============ 单条解析 ============ -->
      <el-tab-pane label="单条解析" name="single">
        <PanelCard>
          <!-- 2026-12-02：未载入时的提示条去掉 —— 空态本身已写着「先在左侧点一份病历」；
               载入后这条仍保留（病历标识 + 关闭详情出口）。 -->
          <div v-if="recordId" class="loaded-bar">
            <template v-if="recordId">
              已载入病历：<b>{{ loadedLabel }}</b>
              <span v-if="loadedMeta" class="tip">{{ loadedMeta }}</span>
              <span class="tip">关闭详情将清空当前病历与抽取结果</span>
              <!-- 与人工复核一致的「关闭详情」出口：清空当前病历，列表仍常驻可见 -->
              <el-button
                link
                type="primary"
                class="picker-toggle"
                :disabled="extracting"
                @click="closeDetail"
              >
                关闭详情
              </el-button>
            </template>
          </div>

          <!-- 2026-12-03（用户：优化一下抽取未生效的前端）：原先这里还有一条横贯整卡的红字块，
               说「没抽到要素 / 归一一直在跑 / 请找管理员」，而右栏「抽取结果」里又叠着
               「自动抽取未生效」「本次没有抽取到要素（原因见上方提示）」「抽取不完整」
               「已抽取，但没有识别出要素」四段 —— 同一件事在一屏里说了五遍，还有互相打架的。
               现在只留「抽取结果」栏里那一块（.np-empty-result）：结论、原因、归一状态在
               信息发生的那一栏一次说清，这里不再重复。 -->

          <!-- 原文与结果**左右并排**：这一页的核心动作就是「对着原文核实体」，
               上下排会把两者推到两屏之外，用户得来回滚 —— 比输入框窄更难受。
               输入框窄的问题不在这一层，而在外层（挑病历的列表原本比工作区还宽），
               已由 .split-picker 把宽度让给工作区。 -->
          <!-- 2026-12-03（用户：组件切换也要有动效）：换病历时这一整块（原文 + 抽取结果）
               的内容会被整体换掉，容器本身不动，属 ⑥ swap-in 的场景 ——
               watch(recordId) 落地后摘类 → 强制回流 → 加类，重播 140ms 纯淡入。
               不做位移：两栏高度由病历内容决定，位移会把下面整块带着抖。 -->
          <div ref="splitRef" class="split split-compare">
            <!-- 原文：按字段模块化，可单独修改-->
            <div class="pane">
              <div class="pane-hd">原文（按字段模块化，可单独修改）</div>
              <!-- 分区常显 + 多列栅格：原先 4 组折叠、默认只开 2 组，
                   用户仍要逐组展开、整页依旧要滚动；与病历数据页同一口径。
                   控件尺寸由 size="large" 决定（40px）；多行字段高度由 v-autoheight
                   指令按内容自适应（不再用 Element autosize —— 实测它在病历载入、
                   手动输入时都不撑高，内容超出就出内部滚动条）。 -->
              <el-form
                ref="fieldFormRef"
                class="compact-form field-form"
                label-width="72px"
                size="large"
                @submit.prevent>
                <div v-for="g in FIELD_GROUPS" :key="g.title" class="form-group">
                  <div class="group-hd">{{ g.title }}</div>
                  <div class="form-grid">
                    <el-form-item
                      v-for="f in groupFields(g)"
                      :key="f.key"
                      :label="f.label"
                      :data-field="f.key"
                      :class="{ wide: f.wide, 'src-hit': hitKey === f.key }"
                    >
                      <el-input
                        v-model="fields[f.key]"
                        v-autoheight
                        :type="f.multi ? 'textarea' : 'text'"
                        :rows="f.multi ? 1 : undefined"
                        clearable
                      />
                    </el-form-item>
                  </div>
                </div>
              </el-form>

              <!-- 整段文本只读对照：抽取请求就是这段拼接结果
                   2026-12-03（用户：所有能展开收起的组件都要有动效）：原生 <details> 的开合
                   没有任何过渡，换成本站 ⑤ .collapse（高度 0fr↔1fr + 淡入），
                   三角改 rotate 90°，与导出历史 / 原文对照的收起节奏一致 -->
              <div class="composed-panel" :class="{ 'is-open': composedOpen }">
                <button
                  type="button"
                  class="composed-hd"
                  :aria-expanded="composedOpen"
                  @click="composedOpen = !composedOpen"
                >整段文本（只读对照）</button>
                <div class="collapse" :class="{ 'is-open': composedOpen }">
                  <div class="composed-wrap">
                    <div class="composed">
                      <template v-if="composedParts.length">
                        <template v-for="(p, i) in composedParts" :key="i"><mark v-if="p.hit" class="hit">{{ p.text }}</mark><template v-else>{{ p.text }}</template></template>
                      </template>
                      <template v-else>（当前无内容）</template>
                    </div>
                  </div>
                </div>
              </div>

              <div class="actions pane-actions">
                <el-button type="primary" :loading="extracting" :disabled="!composedText" @click="runExtract">
                  <AppIcon v-if="!extracting" name="play" :size="15" />执行抽取
                </el-button>
                <el-button
                  :disabled="!canSave"
                  title="把本次抽取结果写入该病历的结构化数据（覆盖原有的），不是新增病历"
                  @click="save"
                ><AppIcon name="upload" :size="15" />写回结构化数据</el-button>
                <!-- 禁用时说明原因，而不是让用户猜-->
                <span v-if="!recordId" class="tip">请先在上方列表选择一份病历，再保存</span>
                <span v-else-if="!result" class="tip">先执行抽取才能保存</span>
                <span v-else-if="resultEmpty" class="tip">
                  本次没有抽到任何要素，写回会把原有结构化数据清空，已禁用
                </span>
              </div>
            </div>

            <!-- 抽取结果：术语已归一，展示「原文 → 标准词」对照-->
            <div class="pane">
              <div class="pane-hd">
                抽取结果
                <!-- 来源标注同样按原因细分：原先只有「模型抽取 + 规则补充」与
                     「自动抽取未开启」两种，后者会把「服务连不上」也说成「未开启」。
                     2026-12-03：空结果时不再标 —— 下方整块已经把原因说全，
                     再标一次就是同一句话在同一个栏里出现两遍。 -->
                <span v-if="result && !resultEmpty" class="src-note" :class="{ warn: !result.modelAvailable }">
                  {{ sourceNote }}
                </span>
              </div>
              <!-- 抽取整体失败（当前主要是术语索引不可用 → 503）：就地留痕，不只是一个会消失的 toast -->
              <div v-if="extractError" class="nlp-off">
                <b>本次抽取没有完成</b> —— {{ extractError }}
                抽取与术语归一依赖 ES 术语索引，索引不可用时不会退化成「全部未收录」，请处理后再重试。
              </div>
              <!-- 文本超长被 NER 截断：尾部实体可能静默丢失，必须显式告知（否则用户以为抽全了） -->
              <div v-if="result?.truncated" class="norm-note warn">
                文本超长已截断，<b>尾部实体可能丢失</b> —— 模型侧只看得到前若干 token（规则兜底仍用全文）。
                可分段抽取后合并。
              </div>
              <!-- 归一状态行：明说「归一跑没跑、跑出了什么」。
                   空结果不走这里（原因与「归一没内容」已在下方空结果块里一并说清），
                   否则同一栏会出现「原因见上方提示」这类指来指去的套话。 -->
              <div v-if="result && !resultEmpty" class="norm-note">
                已归一为<b>标准术语</b>，灰色小字是原文。
              </div>

              <!-- 归一汇总：正文只留「数字行 + 两行图例」，ES 口径与三档含义收进 ⓘ。
                   2026-12-03：原文 201 字 / 241px 太难读 —— 用户「描述不够清楚，字数太多」。 -->
              <div v-if="normStat && normStat.total" class="norm-stat">
                <div class="ns-line">
                  <span class="ns-kv">参与归一 <b>{{ normStat.total }}</b></span>
                  <span class="ns-kv">命中 <b>{{ normStat.hit }}</b></span>
                  <span class="ns-kv">未命中 <b :class="{ bad: normStat.miss > 0 }">{{ normStat.miss }}</b></span>
                  <span v-if="normStat.noDict" class="ns-kv">无词典 {{ normStat.noDict }}</span>
                  <el-tooltip placement="bottom-end" effect="dark" popper-class="ns-tip-pop" :show-after="60">
                    <template #content>
                      <div class="ns-tip-pop">
                        <p>归一由 <b>ES 术语索引</b> 提供（唯一权威，没有内存兜底）。索引不可用时抽取直接失败并说明原因，不会把词静默判成「未收录」。</p>
                        <p><b>精确</b>＝词形一致；<b>包含</b>＝词典词是原文片段；<b>模糊</b>＝相似度达标 —— 后两档属推断命中，需人工确认。</p>
                        <p>「未收录」＝词典里没有这个词，可到词典页补充。</p>
                      </div>
                    </template>
                    <span class="ns-info" tabindex="0" aria-label="归一统计口径"><AppIcon name="info" :size="12" /></span>
                  </el-tooltip>
                </div>
                <div v-if="normStat.hit" class="ns-line ns-detail">
                  {{ LEVEL_TINY[1] }} {{ normStat.exact }} · {{ LEVEL_TINY[2] }} {{ normStat.contain }} · {{ LEVEL_TINY[3] }} {{ normStat.fuzzy }}
                  <span v-if="normInferred" class="ns-warn">· 推断命中 {{ normInferred }} 个，需人工确认</span>
                </div>
                <div class="ns-legend">
                  <span class="lg"><i class="dot solid"></i><span class="lg-t">实心＝来源，「置信 %」与归一无关</span></span>
                  <span class="lg"><i class="dot hollow"></i><span class="lg-t">描边＝归一结果；「未收录」＝词典里没有</span></span>
                </div>
              </div>

              <!-- 28.17：点击结果里的实体，左侧原文区定位到对应字段并高亮原文片段。
                   「空态 ↔ 结果态」是典型的页内状态切换：加 panel-fade 让结果「浮现」
                   而不是「啪」地出现。用 mode="out-in" 先让空态淡出再让结果淡入 ——
                   两个分支都很高，同时在场会让容器高度瞬间翻倍、下方内容整体下跳。
                   不做位移：容器嵌在卡片里，位移会带动整块抖动。
                   V4：结果列被拉到与左栏等高（align-self:stretch）后，空态用
                   .empty-center 在列内垂直居中，留白上下对称、不再整块堆在底部。
                   ⚠️ 分支必须包成**同为 div** 的 wrapper（key 区分）：直接让两个不同
                   组件（StructuredDataCard / EmptyState）互为 v-if/v-else 分支。
                   Vue 3.5 的 Transition out-in 对「两个不同组件分支」实测会卡死
                   （占位注释常驻、新旧都不渲染），换成同类型根节点后才有正确的
                   类型匹配与 key 替换路径。 -->
              <Transition name="panel-fade" mode="out-in">
                <!-- 空结果块（2026-12-03）：此前这一栏同时出现四段说法 ——
                     「自动抽取未生效」「本次没有抽取到要素…（原因见上方提示）」「抽取不完整：服务连不上」
                     「已抽取，但没有识别出要素：原文里没有可归一的要素」，最后一句与前三句互相矛盾。
                     现在收成一块：标题一句结论、正文一句原因、脚注一句「归一跑过但没内容」、右侧一个重试。
                     入场沿用外层 Transition 的 panel-fade（纯淡入），块内不再叠第二段位移。 -->
                <div v-if="result && resultEmpty" key="empty-result" class="sd-branch is-top">
                  <!-- 与右下角服务提示卡同一副样子（2026-12-03 用户：改成和它一样就行）：
                       状态点 + 一句结论 / 右上角动作 + 一句正文，不再是一条带脚注的长卡片。 -->
                  <div class="np-empty-result" :class="emptyCopy.tone" role="status">
                    <span class="ner-mark" aria-hidden="true"><i class="ner-dot"></i></span>
                    <div class="ner-body">
                      <div class="ner-top">
                        <span class="ner-hd">{{ emptyCopy.title }}</span>
                        <el-button class="ner-act" link type="primary" :loading="extracting" @click="runExtract">重新抽取</el-button>
                      </div>
                      <div class="ner-text">{{ emptyCopy.text }}</div>
                    </div>
                  </div>
                </div>
                <div v-else-if="result" key="result" class="sd-branch">
                  <StructuredDataCard :data="result" locatable @locate="locateSourceText" />
                </div>
                <!-- 28.13：空态补行动引导 —— 此前只有「尚未抽取」四个字，
                     用户不知道该在哪一步、做什么，空白区又占满一屏 -->
                <div v-else key="empty" class="sd-branch empty-center">
                  <EmptyState text="尚未抽取">
                    <div class="empty-hint">
                      先在左侧「选择病历」中选择一份载入原文，切到「结构化抽取」后点<b>执行抽取</b>；
                      识别出的要素会在这里按疾病 / 症状 / 证候等 9 类展示，并可逐项归一。
                    </div>
                  </EmptyState>
                </div>
              </Transition>
            </div>
          </div>
        </PanelCard>
      </el-tab-pane>

      <!-- ============ 批量解析 ============ -->
      <el-tab-pane label="批量解析" name="batch" lazy>
        <NlpBatchPanel :active="activeTab === 'batch'" />
      </el-tab-pane>
    </el-tabs>
    </div>
  </div>
  </div>
</template>

<script setup>
// 单条 / 批量 NLP 结构化解析页：上方病历列表点行载入原文，下方「单条解析」「批量解析」两个 Tab。
// 单条：原文按字段模块化可逐项改，抽取后展示归一结果、可写回该病历结构化数据（覆盖原有）；
// 批量：后端异步任务（提交后可关页面、靠轮询刷新进度）；权限为「登录即可」——nlp 域 5 个端点皆 LOGIN，本页无任何管理员守卫（原注释写「仅管理员可见」有误，2026-10-05 校正）。归一只认 ES 词典，索引不可用即整体失败。
import VisitTimeCell from '@/components/cells/VisitTimeCell.vue'
import FreshnessTag from '@/components/FreshnessTag.vue'
import RecordTable from '@/components/RecordTable.vue'
import AgeGenderCell from '@/components/cells/AgeGenderCell.vue'
import { computed, reactive, ref, nextTick, onMounted, onActivated, onBeforeUnmount, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import EmptyState from '@/components/EmptyState.vue'
import { usePagedList } from '@/composables/usePagedList'
import { useUrlFilters } from '@/composables/useUrlFilters'
import { useNlpStatus } from '@/composables/useNlpStatus'
import PanelCard from '@/components/PanelCard.vue'
import StructuredDataCard from '@/components/StructuredDataCard.vue'
import NlpBatchPanel from '@/components/NlpBatchPanel.vue'
import RangeFilter from '@/components/RangeFilter.vue'
import { runNlpExtractAsync, submitNlpBatch, getNlpBatchProgress, cancelNlpBatch, listNlpBatch } from '@/api/nlp'
import { isMotionReduced } from '@/utils/motion-pref'
import { searchRecords, getRawRecord, updateRecord } from '@/api/records'
import { fmtDateTime, fmtDate } from '@/utils/format'
import { apiErrorMessage } from '@/utils/errorMessage'
import { vAutoheight } from '@/utils/autoheight'
import { LEVEL_TINY, summarizeNorm } from '@/utils/structured'
import { confirmBox } from '@/utils/confirm'
import { PAGE_SIZES_STANDARD } from '@/utils/constants'

// 抽取服务状态（25.7）：模块级单例探测，与下方结构化数据卡片共用同一次探测结果。
// 页面加载时先探一次，用户点「执行抽取」之前就能看到「这次抽不抽得出东西」。
const { status: nlpStatus, loading: nlpProbing, probeNlp } = useNlpStatus()

const activeTab = ref('single')

// 2026-12-02（侧栏改文件树）：「单条解析 / 批量解析」由侧栏链接带 tab 参数切换，
// URL 是唯一真源；页内若因代码改动 activeTab（如批量提交后跳回单条），同时写回 URL，
// 侧栏高亮才不会和内容对不上。
const route = useRoute()
const router = useRouter()
const TAB_KEYS = ['single', 'batch']
const tabOf = (v) => (TAB_KEYS.includes(v) ? v : 'single')

/**
 * 把 URL 里的 tab 规范化成 single / batch 之一，并让 activeTab 跟上。
 *
 * <p>2026-12-03（用户：点「结构化解析」时状态条应停在「单条解析」，与点「病历数据」一致）：
 * 侧栏高亮是拿 URL 的 tab 去比子项（MainLayout 的 currentTab）。走侧栏父项进来时 URL 没有
 * tab、或从别处带了个本页不认的值（比如残留的 ?tab=query）时，内容其实已经按 tabOf 落到了
 * 单条，但 URL 没跟着改 —— 侧栏就比不中任何子项，只能亮父项「结构化解析」。
 * 这里把「缺省 / 非法」两种情况都补写成解析后的值，URL 与内容、高亮三者同源。</p>
 *
 * <p>KeepAlive 切回时 URL 往往没变（watch 不触发），故 onActivated 再同步一次。</p>
 *
 * <p>⚠️ 2026-12-03 返工（用户：病历数据页点侧栏跳转坏掉）：本页在 KeepAlive 里常驻，
 * 路由离开本页时 route.query.tab 仍然会变 —— 若不加 path 判断，离开瞬间会把**对方的**
 * tab 参数（如 /records 的 ?tab=query）按本页口径算成 single，再 router.replace 写回去，
 * 于是刚点开的病历查询被改成 /records?tab=single（病历数据整页错位）。
 * 所以写 URL 的每一处都必须先确认「现在就在本页」。</p>
 */
const isMyRoute = () => route.path === '/nlp-extract'
const syncTabFromUrl = () => {
  if (!isMyRoute()) return
  const raw = route.query.tab
  const t = tabOf(raw)
  if (activeTab.value !== t) activeTab.value = t
  if (raw !== t) router.replace({ query: { ...route.query, tab: t } }).catch(() => {})
}
syncTabFromUrl()
watch(() => route.query.tab, syncTabFromUrl)
onActivated(syncTabFromUrl)
watch(activeTab, (t) => {
  // 同上：只有停在本页时才把 activeTab 写回 URL，否则会改到别人家的 tab 上
  if (!isMyRoute()) return
  if (route.query.tab === t) return
  router.replace({ query: { ...route.query, tab: t } }).catch(() => {})
})

// 两栏底边对齐（2026-11-18，用户「底部没有对齐」）：
// 右栏内容（原文表单 + 抽取结果）远长于左栏「选择病历」，高度写死 1066 会与左卡错开
// （左栏高度随筛选项换行在 1029~1144 之间浮动，窄一档就多一行）；而完全交给 grid
// stretch 又会让右栏把整行顶高、内部滚动条消失（4999848 因此被回滚）。
// 折中：只把左卡的**自然高度**写到右栏，右栏仍是固定高度 + 内部滚动 —— 底边齐、滚动条在。
const pickerPaneRef = ref(null)
const pickerPaneH = ref('')
let pickerRO = null

// 2026-12-02（用户：左右两栏表格的顶线/底线不论什么尺寸都要对齐）：
// 把左栏表格的高度、以及表格底边到卡底的距离（分页器那一截）量出来，交给批量解析页的
// 任务表复用 —— 右表的表体高度和「底部留白」都与左表同值，两表顶线/底线自然重合。
const pickerTableH = ref('')
const pickerFootH = ref('')
const pickerVars = computed(() => ({
  '--picker-table-h': pickerTableH.value || '395px',
  '--picker-foot-h': pickerFootH.value || '98px',
}))

function syncPickerPaneHeight() {
  const el = pickerPaneRef.value
  // 读左卡自身高度（不是 pane，也不是整个 split）：卡片才是「底边」的参照物
  const card = el && el.firstElementChild
  if (!card) return
  // 2026-12-02（用户「首次进入该页面时左右栏长度被压缩」）：
  // 行高＝右栏 height，而左卡又被 grid stretch 拉到行高 —— 首次挂载若在表格还没出数据、
  // 卡片只有「卡头+筛选+空表」时量到 620，就写死 620 并把自己锁在那里，比视口矮一截。
  // 兜底下限与 CSS 的 height: calc(100vh - 162px) 同口径：只允许变大（筛选换行、内容变高），
  // 不允许被一次过早的测量压小。
  const floor = window.innerHeight - 162
  pickerPaneH.value = Math.max(card.offsetHeight, floor) + 'px'

  const tbl = el.querySelector('.fill-table--picker .el-table')
  if (tbl) {
    const tb = tbl.getBoundingClientRect()
    // 参照下界取卡内 panel-bd 的内容底（扣掉它自己的下内边距），右栏面板同样有下内边距，
    // 这样右表底边才对得上左表底边
    const bd = card.querySelector('.panel-bd') || card
    const cs = getComputedStyle(bd)
    const bdBottom = bd.getBoundingClientRect().bottom - parseFloat(cs.paddingBottom || 0)
    if (tb.height > 0) pickerTableH.value = tb.height + 'px'
    if (bdBottom - tb.bottom > 0) pickerFootH.value = bdBottom - tb.bottom + 'px'
  }
}

// P0-2：左栏「选择病历」表格不再由 JS 定高 —— 左栏与右侧工作区等高（见 .split-picker 样式），
// 表格填满卡片剩余高度这件事由 CSS 完成（外层 .fill-table 吃剩余空间 + 表格 height="100%"）。

// P2-9 数据新鲜度：页面读取时刻（诚实、不依赖后端字段、不猜加载函数内部）
const loadedAt = ref(new Date().toLocaleString())
// ===== 病历列表=====
// 默认不带时间范围：进页面即看全库（两端都空 = 不按时间过滤）。
// 想看「刚导进来的这批」用筛选条上的「今天」按钮临时圈定。
const query = reactive({ department: '', dateRange: null, grade: '', importRange: null })
const page = ref(1)
// 默认每页 20 条：与 Qc 页 AI 预检列表同口径（10→20），让表体行数足以填满
// 与右栏工作区等高后的卡片剩余高度，消除左栏大片留白（2026-10-18 用户拍板）。
// 切 10 / 50 条时表体在固定高度内出内部滚动条，属预期（见 .fill-table--picker）。
const pageSize = ref(20)
// 列表加载失败：与「确实没有匹配」区分开（三态统一）

// 查询病历列表（分页 / 筛选 / 重试共用）：传数字即跳到该页；失败置 listFailed 与「确实没有匹配」区分，toast 由拦截器出
// latest-wins：发起时取号，回来时号不是最新就整体丢弃 —— 快速连点翻页时慢的旧响应不覆盖新结果，
// 也不提前收掉 loading（范式同 components/TermChips.vue 的候选查询）
// 列表骨架统一走 usePagedList：失败保留已有行，但仍标记失败（与「确实没有匹配」区分）
const { list: rows, total, loading: listLoading, failed: listFailed, load: loadRecords } = usePagedList({
  fetcher: (signal) => searchRecords({ ...query, page: page.value, pageSize: pageSize.value }, { signal }),
  extract: (res) => ({ list: res.data?.records, total: res.data?.total }),
  clearOnFailure: false
})

// 对标 E5「可分享视图」：筛选与分页同步到 URL。
// 本函数在 setup 阶段同步还原条件，因此下面 onMounted 的首次加载会自动带上它们。
useUrlFilters(query, page, pageSize, { keep: ['tab'] })

// 查询病历列表（分页 / 筛选 / 重试共用）：传数字即跳到该页
const search = async (p) => {
  if (typeof p === 'number') page.value = p
  await loadRecords()
}

// 每页条数变化：重置回第 1 页再查，避免停留在越界页码上拿到空列表
const handleSizeChange = () => {
  page.value = 1
  search()
}

// 2026-12-03（用户）：「今天」按钮只把导入时间填上，不触发查询 —— 查询由用户按「查 询」发起。

// 重置筛选条件并回到第 1 页重新查询：清空全部条件（含导入时间），回到「全库」口径
const resetFilters = () => {
  query.department = ''
  query.dateRange = null
  query.importRange = null
  query.grade = ''
  search(1)
}

const recordId = ref('')
// 2026-12-03：换病历时给右栏整块重播一次 ⑥ swap-in（140ms 纯淡入）。
// 容器常驻、只有数据变，没有 DOM 增删可挂 Transition → 用「摘类 + 强制回流 + 加类」重播；
// 300ms 后摘掉类（动画 140ms 已跑完），避免 animation 常驻占用合成层。
const splitRef = ref(null)
let splitTimer = 0
watch(recordId, () => {
  const el = splitRef.value
  if (!el || isMotionReduced()) return
  el.classList.remove('swap-in')
  void el.offsetWidth
  el.classList.add('swap-in')
  window.clearTimeout(splitTimer)
  splitTimer = window.setTimeout(() => el.classList.remove('swap-in'), 300)
}, { flush: 'post' })
// 已载入病历的展示标识（优先登记号），保存确认与成功提示都要回显它
const loadedLabel = ref('')
// 病历基本信息（只读）：给出上下文，但不参与抽取
const loadedMeta = ref('')

// 高亮当前已载入病历所在行，方便在列表里定位（样式见 .row-active）
const rowClass = ({ row }) => (row.id === recordId.value ? 'row-active' : '')

// ===== 原文：模块化字段=====
/**
 * 抽取输入字段与分组，与「病历数据」的单条新增保持同一套分区命名；
 * 只列真正参与抽取的 12 个字段，基本信息另在载入条里只读展示。
 */
const FIELD_GROUPS = [
  { title: '主诉与病史', keys: ['chiefComplaint', 'selfReport', 'presentIllness'] },
  { title: '四诊', keys: ['inspection', 'tongue', 'pulse', 'physicalExam'] },
  { title: '诊断', keys: ['tcmDiagnosis', 'pattern'] },
  { title: '处方与随访', keys: ['prescription', 'followUp', 'treatmentEffect'] }
]

/**
 * 字段标签与形态。
 *
 * <p>`wide` 只留给长叙述（主诉 / 自诉 / 现病史 / 草药），占 2 列；
 * `multi` 用文本域、单行起步随输入自增，其余短字段单行输入。
 * 之前 12 个字段里 10 个是 wide，span 2 在 3 列栅格排不紧，纵向多出好几行。</p>
 */
const FIELD_LABELS = {
  chiefComplaint: { label: '主诉', multi: true, wide: true },
  selfReport: { label: '自诉', multi: true, wide: true },
  presentIllness: { label: '现病史', multi: true, wide: true },
  inspection: { label: '望诊', multi: true },
  tongue: { label: '舌诊', multi: true },
  pulse: { label: '脉诊', multi: true },
  physicalExam: { label: '查体', multi: true },
  tcmDiagnosis: { label: '中医诊断', multi: true },
  pattern: { label: '辨证结论', multi: true },
  prescription: { label: '草药', multi: true, wide: true },
  followUp: { label: '随访', multi: true },
  treatmentEffect: { label: '治疗效果', multi: true }
}

// 参与抽取的全部字段键，顺序即拼接顺序；由分组推导，新增字段只改 FIELD_GROUPS 即可
const ALL_KEYS = FIELD_GROUPS.flatMap((g) => g.keys)
// 把分组的 key 展开成带标签与形态的表单项，供模板遍历渲染
const groupFields = (group) => group.keys.map((k) => ({ key: k, ...FIELD_LABELS[k] }))

// 生成一份全空字段对象；换病历 / 关闭详情时用它整体重置，避免残留上一位患者的原文
const emptyFields = () => ALL_KEYS.reduce((o, k) => ({ ...o, [k]: '' }), {})
const fields = reactive(emptyFields())

// 抽取请求的文本：字段拼接，分隔符与后端既有口径一致（后端接口不变）
const composedText = computed(() => ALL_KEYS
  .map((k) => fields[k])
  .filter((s) => s && String(s).trim())
  .map((s) => String(s).trim())
  .join('。'))

// 28.17：原文 ↔ 结构化结果联动定位。点结果里的实体 → 找到含该原文串的字段并滚动高亮，
// 同时在「整段文本」里把命中的原文片段标记出来，4 秒后自动消退。
const fieldFormRef = ref(null)
const hitKey = ref('')
const hitText = ref('')
const composedOpen = ref(false)
let hitTimer = null

const clearHit = () => {
  clearTimeout(hitTimer)
  hitKey.value = ''
  hitText.value = ''
  composedOpen.value = false
}

// 命中片段切分：没有 hitText 时整段返回，命中处包成 { hit: true } 供模板画 <mark>
const composedParts = computed(() => {
  const t = composedText.value
  const needle = hitText.value
  if (!t) return []
  if (!needle) return [{ text: t, hit: false }]
  const parts = []
  let idx = 0
  for (;;) {
    const at = t.indexOf(needle, idx)
    if (at < 0) {
      parts.push({ text: t.slice(idx), hit: false })
      break
    }
    if (at > idx) parts.push({ text: t.slice(idx, at), hit: false })
    parts.push({ text: t.slice(at, at + needle.length), hit: true })
    idx = at + needle.length
  }
  return parts.filter((p) => p.text)
})

// 从结果卡片点实体进来：原文串可能同时出现在多个字段，取第一个命中的滚动过去
const locateSourceText = (raw) => {
  const needle = String(raw || '').trim()
  if (!needle) return
  hitText.value = needle
  hitKey.value = ALL_KEYS.find((k) => String(fields[k] || '').includes(needle)) || ''
  composedOpen.value = true
  nextTick(() => {
    if (!hitKey.value) return
    const el = fieldFormRef.value && fieldFormRef.value.$el
      ? fieldFormRef.value.$el.querySelector('[data-field="' + hitKey.value + '"]')
      : null
    if (el && el.scrollIntoView) el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  })
  clearTimeout(hitTimer)
  hitTimer = setTimeout(clearHit, 4000)
}

const text = ref('')
const result = ref(null)
const extracting = ref(false)
/**
 * 抽取整体失败的原因（当前最主要的一种：术语索引不可用 → 后端 503）。
 *
 * <p>归一自 2026-09-23 起只认 ES 索引、不再有内存兜底，索引挂掉会让抽取<b>整体失败</b>而不是
 * 返回一份全是「未收录」的结果。只弹一个几秒就消失的 toast 用户很容易错过，所以就地留一条，
 * 直到下次抽取成功才清掉。</p>
 */
const extractError = ref('')

// 可写回的前提：既载入了病历、又有抽取结果，且结果不是「9 类全空」。
// 最后一条是必须的：上游不可用时后端会规范化成「200 + 空 9 类」，
// 空对象也是真值，只判 !!result 会让保存按钮可用，一点就把已有结构化数据清成空，
// 而且写回会打上人工修改标记，清洗链路从此跳过该病历、再也补不回来。
const canSave = computed(() => !!recordId.value && !!result.value && !resultEmpty.value)

// 载入一份病历：换病历时必须清空上一次抽取结果，否则会把 A 的结果存进 B
const loadRecord = async (row) => {
  // 1. 无有效行号直接返回，避免拿空 id 发请求
  if (!row?.id) return
  // 2. 进入加载态；先清掉上一份病历的定位高亮，避免高亮残留到新病历
  clearHit()
  listLoading.value = true
  try {
    // 3. 拉取该病历原文，缺字段统一兜底为空
    const res = await getRawRecord(row.id)
    const d = res.data || {}
    // 4. 逐字段回填，先整体清空避免残留上一位患者的原文
    Object.assign(fields, emptyFields())
    ALL_KEYS.forEach((k) => {
      fields[k] = d[k] == null ? '' : String(d[k])
    })
    // 5. 记下当前病历标识与只读基本信息，供保存确认回显
    recordId.value = row.id
    loadedLabel.value = d.registrationNo || row.registrationNo || row.id
    // age 有的自带「岁」（源数据 98% 如此），别再拼一层，否则「60岁 岁」
    const ageText = d.age ? (/岁/.test(String(d.age)) ? String(d.age) : `${d.age} 岁`) : ''
    loadedMeta.value = [d.gender, ageText, d.department,
      d.visitTime ? String(d.visitTime).replace('T', ' ').substring(0, 16) : '']
      .filter(Boolean).join(' · ')
    // 6. 换病历必须清掉上一次的抽取结果与失败留痕，否则会把 A 的结果存进 B
    result.value = null
    extractError.value = ''
    // 7. 同步拼接文本并切到单条解析页
    text.value = composedText.value
    activeTab.value = 'single'
  } catch {
    // 拦截器已提示
  } finally {
    // 8. 无论成败都收掉加载态
    listLoading.value = false
  }
}

// 关闭详情：清空当前病历与抽取结果，列表常驻可见
const closeDetail = () => {
  recordId.value = ''
  loadedLabel.value = ''
  loadedMeta.value = ''
  Object.assign(fields, emptyFields())
  result.value = null
  extractError.value = ''
  text.value = ''
  clearHit()
}

// 执行抽取：请求体是字段拼接文本；整体失败（如术语索引不可用 503）时就地留痕并清空旧结果，
// 避免用户对着上一份结果继续操作
const runExtract = async () => {
  // 1. 进入抽取态并清掉上一次的失败留痕
  extracting.value = true
  extractError.value = ''
  try {
    // 2. 提交字段拼接文本，落抽取结果（异步：提交拿任务号后轮询，不占请求线程）
    const data = await runNlpExtractAsync({ text: composedText.value })
    result.value = data
    // 3. 抽不到要素时**不再弹顶部 toast**（2026-12-03 用户：这个是什么东西）：
    //    右栏的 .np-empty-result 已经把「为什么没有」讲全（标题 + 原因 + 重新抽取），
    //    而且是常驻的；toast 3 秒后自己消失、还压住顶栏，同一句话出现两次反而像报错。
    //    判定与文案统一由 emptyCopy / probeText 那套负责，这里只管落结果。
  } catch (e) {
    // 拦截器已弹过 toast；这里再就地留一条 —— 503（术语索引不可用）是关键故障，不该只靠 toast
    // 4. 失败就地留痕并清空旧结果，不让用户对着上一份结果继续操作
    extractError.value = apiErrorMessage(e, '抽取失败')
    result.value = null
  } finally {
    // 5. 无论成败都收掉抽取态
    extracting.value = false
  }
}

/**
 * 抽取无产出。
 *
 * <p>用户在再次提出「结构化解析也应该执行术语归一」。实测
 * {@code NlpController.extract} 确实调用了 {@code EntityNormalizer.normalize}，
 * 归一一直有跑；之所以看起来「没执行」，是因为上游降级只回空 9 类，归一没有可归的内容。
 * 所以这里把「有没有产出、为什么没有」直接讲出来，而不是让一片空白自己表达。</p>
 *
 * <p>：{@code modelAvailable} 只是一个布尔值，「功能没开」与「服务挂了」在前端无法区分，
 * 文案只能写成「未开启，或抽取服务暂时不可用」，用户看不出该找谁、也不知道能不能自助解决。
 * 后端现在下发 {@code unavailableReason}，这里按原因分开：开关没开要找管理员开、服务连不上要找
 * 管理员恢复服务、模型没加载只出规则兜底、四者都不是则是原文确实没写要素。</p>
 */
const ENTITY_KEYS = [
  'diseases', 'symptoms', 'tongueList', 'pulseList', 'patternList',
  'causeList', 'formulaList', 'herbs'
]
// 抽取结果是否「无产出」：9 类实体全为空即视为空；结果本身为 null 时不判空，交给空态展示
const resultEmpty = computed(() => {
  const r = result.value
  if (!r) return false
  return ENTITY_KEYS.every((k) => !(Array.isArray(r[k]) && r[k].length))
})
/**
 * ''＝有产出；否则＝降级原因。
 * 取值：DISABLED（开关没开）/ SERVICE_UNREACHABLE（服务连不上）/ MODEL_MISSING（模型未加载）
 *      —— 这三个来自后端 unavailableReason；
 *      NO_ENTITY（抽取正常，但原文确实没写要素）在前端判定；
 *      UNKNOWN 只在后端未下发原因（版本未同步）时兜底，退回原先的合并说法。
 */
const emptyReason = computed(() => {
  const r = result.value
  if (!r || !resultEmpty.value) return ''
  if (r.unavailableReason) return r.unavailableReason
  return r.modelAvailable ? 'NO_ENTITY' : 'UNKNOWN'
})

/**
 * 降级措辞表（2026-12-03 收口）：右下角服务提示卡与「抽取结果为空」块共用这一份。
 *
 * <p>用户批注「改成和『抽取服务连不上 / 现在点「执行抽取」只会得到空结果。请联系系统管理员
 * 恢复抽取服务。』一样就行的出现形式」—— 同一个原因在页面上只能有一种说法、一种颜色：
 * 标题一句结论，正文一句「现在会发生什么、该找谁」，不再一边三行长句、一边一句话。</p>
 *
 * <p>色彩：连不上是故障（红），没开启 / 模型没加载是配置降级（赭）。</p>
 */
const DEGRADE_COPY = {
  DISABLED: {
    tone: 'is-warn',
    title: '自动抽取未开启',
    text: '现在点「执行抽取」只会得到空结果。开启由系统管理员在服务端完成，页面上无法自助打开。'
  },
  SERVICE_UNREACHABLE: {
    tone: 'is-danger',
    title: '抽取服务连不上',
    text: '现在点「执行抽取」只会得到空结果。请联系系统管理员恢复抽取服务。'
  },
  MODEL_MISSING: {
    tone: 'is-warn',
    title: '模型未加载 · 仅规则兜底',
    text: '服务在跑，但模型没有加载成功；识别只剩舌象、脉象、病因这些规则要素，数量会明显偏少。'
  }
}
// 抽取正常、原文确实没写要素：不是故障，用中性墨色，别拿红框吓人
const EMPTY_NO_ENTITY = {
  tone: 'is-neutral',
  title: '抽取已完成，没有识别出要素',
  text: '这段原文里确实没有可识别的疾病 / 症状 / 证候 / 方剂 / 中药，不算抽取失败。'
}
// 后端没下发原因（版本未同步）：不冒充「原文没写」，退回中性说法
const EMPTY_UNKNOWN = {
  tone: 'is-warn',
  title: '这次没有产出要素',
  text: '后端没有下发具体原因（可能版本未同步），可稍后点「重新抽取」再确认一次。'
}
const emptyCopy = computed(() => {
  if (emptyReason.value === 'NO_ENTITY') return EMPTY_NO_ENTITY
  if (emptyReason.value === 'UNKNOWN') return EMPTY_UNKNOWN
  return DEGRADE_COPY[emptyReason.value] || EMPTY_UNKNOWN
})

/**
 * 服务状态横幅（25.7）：只在「还没有抽取结果、且探测到服务降级」时出现。
 *
 * <p>已有 result 时不显示：结果自带的 emptyReason 说的是抽取那一刻的真相，比事后探测更准；
 * 两条同时出现会出现「上方说连不上、下方结果又说摘到了要素」的自相矛盾。</p>
 */
const probeHint = computed(() => {
  if (result.value) return ''
  return nlpStatus.value?.unavailableReason || ''
})

/**
 * 服务提示卡的标题 / 正文 / 色彩档（2026-12-03 美化）。
 *
 * <p>文案取上面的 DEGRADE_COPY：与「抽取结果为空」块同一份话术，
 * 差别只在提示卡多一个「重新探测」动作、块里换成「重新抽取」。</p>
 */
const probeTone = computed(() => DEGRADE_COPY[probeHint.value]?.tone || 'is-warn')
const probeTitle = computed(() => DEGRADE_COPY[probeHint.value]?.title || '模型未加载 · 仅规则兜底')
const probeText = computed(() => DEGRADE_COPY[probeHint.value]?.text || '')

// 结果来源标注：按原因各说一句，避免把「服务连不上」也说成「未开启」
const sourceNote = computed(() => {
  const r = result.value
  if (!r) return ''
  if (r.modelAvailable) return '模型抽取 + 规则补充'
  if (r.unavailableReason === 'MODEL_MISSING') return '仅规则兜底（模型未加载）'
  if (r.unavailableReason === 'SERVICE_UNREACHABLE') return '自动抽取未生效（服务连不上）'
  if (r.unavailableReason === 'DISABLED') return '自动抽取未开启'
  return '自动抽取未生效'
})

/**
 * 归一汇总（第九轮）：命中多少、未命中多少、精确/包含/模糊各几条；ES 是唯一权威、无内存兜底，故不区分途径。
 *
 * <p>口径实现放在 {@code utils/structured.js}，与实体卡片共用同一份分区定义 ——
 * 两处各写一份必然漂移。</p>
 */
const normStat = computed(() => summarizeNorm(result.value))
// 「包含 / 模糊」＝推断命中：只有它 > 0 时才在数字行提醒人工确认，命中全是精确时不再多一句话
const normInferred = computed(() => (normStat.value ? normStat.value.contain + normStat.value.fuzzy : 0))

// 写回结构化数据：先二次确认（覆盖原有内容、不可撤销），确认后才提交，取消则直接返回不发请求
const save = async () => {
  // 1. 取用于回显的病历标识（优先登记号）
  const label = loadedLabel.value || recordId.value
  if (!(await confirmBox(
      `将本次抽取结果写入病历「${label}」的结构化数据，覆盖原有内容。确认？`,
      '写回结构化数据',
      { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '取消' }))) {
    return
  }
  try {
    // 4. 确认后写回结构化数据并提示成功
    await updateRecord(recordId.value, { structuredData: result.value })
    ElMessage.success(`已写回病历「${label}」的结构化数据`)
  } catch {
    // 拦截器已提示
  }
}

onMounted(() => {
  search(1)
  // 先探一次服务状态：探测失败（后端连不上）不提示、不阻塞首屏，探测自身也不抛
  probeNlp()
  // 左栏高度随筛选行换行、表格分页变化 —— 挂载后量一次，之后 RO 续量、resize 补量
  nextTick(() => {
    syncPickerPaneHeight()
    if (typeof ResizeObserver !== 'undefined' && pickerPaneRef.value) {
      pickerRO = new ResizeObserver(() => syncPickerPaneHeight())
      pickerRO.observe(pickerPaneRef.value)
    }
  })
  window.addEventListener('resize', onPickerResize)
})

function onPickerResize() {
  nextTick(() => syncPickerPaneHeight())
}

onBeforeUnmount(() => {
  window.removeEventListener('resize', onPickerResize)
  if (pickerRO) { pickerRO.disconnect(); pickerRO = null }
  window.clearTimeout(splitTimer) // 换病历的 swap-in 收尾定时器，别留到下一页
})
</script>

<style scoped>
.tip { line-height: 1.7; }
/* 2026-11-17：补下间距 —— 原来只有 margin-top，查询/重置这一行与下方病历表直接贴在一起
   （页面实测两者 gap=0）。上间距保持 --sp-3 与筛选行统一，下间距取 --sp-2（表头自带分隔感） */
.actions { margin: var(--sp-3) 0 var(--sp-2); display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.nlp-tabs :deep(.el-tabs__header) { margin-bottom: var(--sp-3); }
.nlp-tabs :deep(.el-tabs__nav-wrap::after) { display: none; }
/* 「换病历」入口：选择病历卡收起后挂在载入条右侧 */
.picker-toggle { margin-left: auto; }
.loaded-bar {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  flex-wrap: wrap;
  background: var(--ink-light);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-2) var(--sp-4);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: var(--sp-3);
}
.loaded-bar b { color: var(--ink); }
/* 左栏（原文）给 1.25 份宽（第九轮实测校准，原为 1.5）。
   2026-10-19 起（用户反馈「单条解析的 NLP 结构化解析也是左右分布，要用「固定一边 +
   滚动条」方案解决留白」）：内层 .split-compare 两栏改为**等高锚定 + 内容超高时
   各自内部滚动**（见下方 V6 块）——原先「框不限高、内容自然撑开、由页面统一滚动」
   的写法在右栏结果长于左栏时会让行高随内容变化（用户反馈「执行后长度变了」即此）。
   现在列高恒等于等高框，找实体在单列内滚动即可，不再需要页面来回滚两栏；
   操作条仍 sticky bottom，列内滚动时恒在可视底边。比例依据（第九轮实测，仍有效）：
   - 左栏高度对宽度不敏感 —— 799→666px 区间内左表单恒为 545px（1366 下 517px），收窄它没有代价；
   - 右栏的实体卡高度对宽度极敏感 —— 1366 下右栏 439px 宽时 sd-card 高达 1056px，488px 宽即降到
     701px 并触底（标签不再反复折行）；1600 下 533px 宽本来已触底，加宽无收益。
   - 1.25 是拐点：再往下（1.1 / 1.0）右栏只再降 20~40px，却把左栏压得过窄。
   实测效果（已注入 normVia，即后端重启后的真实状态）：
     1366 下两栏高度差 808 → 429px；1600 下 404 → 381px；两档 sd-card 均落在 701px 地板值。
   注意：右栏比左栏高是内容量差异（9 类实体分区 + 归一汇总，对 12 个字段的表单），
   不可能靠比例抹平；这里只把「因宽度不足而白折的行」消掉。 */
/* 页级切换器已撤（2026-12-02：收到侧栏文件树，见模板顶部注释），这几条样式随之作废。 */

.split {
  display: grid;
  grid-template-columns: minmax(0, 1.25fr) minmax(0, 1fr);
  gap: var(--sp-4);
  align-items: start;
}
/* 外层是「左＝选择病历（挑一份就够）／右＝工作区（改原文 + 看结果）」。
   原来是 1.25fr : 1fr —— 挑病历的列表反而比干活的工作区宽，优先级是反的；
   多层分栏叠起来后工作区只剩不到四成屏宽，长文本字段逐字换行。
   这里把宽度让给工作区，列表给一个能看全登记号 + 日期的下限即可。
   V3：左栏下限 300px → 460px，右栏 1.7fr → 1.6fr。
   原因：左栏表格在 slim 模式下内容宽约 420px（90 ID + 240 摘要下限 + 90 操作，
   加单元格内边距约需 440~460px），300px 下限等于把 6 列塞进看不见的横向滚动条；
   460px 保证「内容宽 ≤ 容器宽」，不再横向滚动。右栏仍拿大头（1.6fr），
   工作区表单与实体卡不被挤窄。 */
.split-picker {
  grid-template-columns: minmax(460px, 1fr) minmax(0, 1.6fr);
}
/* 2026-11-18（用户「底部没有对齐」）：只有并排（>1200px）才需要「两卡底边齐」。
   上面那条写死的 height:1066 有两个毛病：左栏高度随筛选项换行在 1029~1144 之间浮，
   写死值必然错开；而删掉高度交给 grid stretch，右栏又会把整行顶高、内部滚动条消失
   （4999848 就因此被回滚）。
   这里给右栏加 contain:size —— 它**不再参与网格行高的计算**，行高只由左卡决定，
   stretch 再把右栏拉到同一高度，内部仍按该高度排版、内容超高由 .panel-bd 内滚承接。
   单列（≤1200px）时两栏上下堆叠、没有齐底边这回事，故只在并排档启用。 */
@media (min-width: 1201px) {
  /* 内层「原文 / 抽取结果」：行高必须吃满卡片正文。
     只写 align-items:start 时行高＝内容高（实测 463，而容器 837），下半截全是裸空白，
     .pane-actions 的 sticky 便停在半空，右侧「执行抽取」与左卡分页行差出一大截。
     minmax(0,1fr) + stretch 后两栏都等于容器高，超高内容由各自 overflow-y:auto 内滚承接。 */
  .split-compare {
    grid-template-rows: minmax(0, 1fr);
    align-items: stretch;
  }
}
/* 内层「原文 / 抽取结果」保持**左右并排**（这是本页的核心：对着原文核实体）。
   比例给原文略多（1.15 : 1）：原文里长文本字段多，实体侧是标签云，同样宽度下原文更吃紧。
   原先的问题不是"该不该左右"，而是外层没给工作区足够宽 —— 见 .split-picker。 */
.split-compare {
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr);
}
/* 2026-10-19：内层两栏等高规则集中在下方 V6 块（含 min-height:0 / overflow-y:auto /
   space-between，2026-10-19 更新）；旧 V4 单设 last-child 的写法已并入，不再单独保留。 */
/* V6（留白·对称专项）：原文列（.split-compare 左栏）同样拉到与右栏等高。
   此前左栏继承 .split 的 align-items:start，只按自身表单内容高排布（约 545px），
   右栏结果卡 701px+，高度差整块裸露在左栏卡底下方。stretch 后左栏填满该列：
   表头与 4 个表单分组自然打包在顶部（.form-group 间距保持 6px，绝不拉伸输入框行），
   .pane-actions 用 margin-top:auto 贴住列底 —— 左右两栏底边齐平，多余弹性空间
   只落在「整段文本」与操作条之间这一处，而不是摊在输入行之间。
   2026-10-19（用户反馈「单条解析的 NLP 结构化解析也是左右分布，要用同一套
   「固定一边 + 滚动条」方案解决留白」）：网格项默认 min-height:auto，内容超高时
   拒绝收缩、把 .split-compare 撑破 —— 实测执行抽取后右卡 1247px 内容把内栏顶到
   1565px、溢出 918px 等高框，卡底以下整段外溢（这正是「执行后长度变了」的观感来源）。
   修正：两栏补 min-height:0 + overflow-y:auto —— 列高恒等于等高框，内容超高时各自
   内部滚动（不裁内容）；短内容时用 space-between 在列内均匀分布、消除大块留白
   （原先 margin-top:auto 会把全部弹性空间堆在「整段文本」与操作条之间一处）。
   与右栏空态 .empty-center{margin:auto 0} 不冲突：auto 边距优先于 space-between，
   空态仍上下居中。 */
/* 2026-12-02（用户：抽出结果栏快速上滑时右上角页面抖动）：
   两栏各自是滚动容器，内滚到底/到顶后滚轮会继续传给外层（.panel-bd → main），
   页面跟着弹一下；同时内滚的每帧重绘会漫到滚动区外的顶栏右侧。
   两条 CSS 收口：overscroll-behavior 断开与祖先的滚动链、contain:paint 把重绘
   关在本栏里（两栏本就是 overflow 裁剪区，不改变任何布局）。 */
.split-compare > .pane:first-child {
  align-self: stretch;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  contain: paint;
  justify-content: space-between;
  /* 2026-12-03（用户：「输入框宽度调小一点，右侧顶到边框了」）：
     本栏原先左右内边距都是 0，输入框右沿正好压在滚动条轨道上 ——
     实测文本框右沿 1374.4，与栏内容右边 1374.4 完全重合，一条缝都没有。
     右内边距 8px 让字段右侧留出气口（加上 7px 滚动条，距栏边 15px，
     与两栏之间的 14px 沟槽同一节奏）。
     scrollbar-gutter: stable 把这条 7px 沟槽常驻：否则内容不超高时滚动条消失，
     输入框会突然变宽 7px、右沿重新贴边（原先就是这样来回跳）。 */
  padding-right: 8px;
  scrollbar-gutter: stable;
}
.split-compare > .pane:last-child {
  align-self: stretch;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  contain: paint;
  justify-content: space-between;
}
/* 2026-10-19：操作条不再用 margin-top:auto 吸底（auto 边距会优先吸收全部弹性空间，
   使上方的 justify-content:space-between 恒为 no-op）；分布交给列级 space-between，
   操作条作为末子项自然落在列底。内部滚动时 position:sticky bottom:0 仍把操作条
   钉在滚动视口底边 —— 长表单滚动时「执行抽取 / 写回」按钮恒可见，交互不受影响。 */
.split-compare > .pane:first-child .pane-actions {
  flex: 0 0 auto;
  /* 2026-11-18（用户「没有对齐」）：.actions 通用规则带 8px margin-bottom，
     操作条是列内末项，这 8px 让它整体比左侧分页行高出一截。
     这里清零，两栏的「最后一行」同落在卡片正文的下内边距上。 */
  margin-bottom: 0;
  /* 自身 padding-bottom 同理：留着会让操作条比左卡分页再多压 8px，
     靠 sticky 吸底时这一档直接决定底边是否同线。卡内边距已有 16px，不挤。 */
  padding-bottom: 0;
}
/* V4：空态（尚未抽取）在列内垂直居中。
   margin:auto 上下均分剩余空间 —— flex 列布局中 auto 边距先于 justify-content
   吸收空隙，故留白上下对称而不是全堆在底部。
   .empty-center 挂在 EmptyState 组件上，Vue 会把它透传到 el-empty 根节点。 */
.split-compare > .pane:last-child .empty-center { margin: auto 0; }
/* 2026-11-17：原先左栏靠 `margin-top: 45px` 去对齐右栏那只 el-tabs 的标签行。
   标签行已提到整页顶部（.nlp-tabs-top）、右栏 header 隐藏，这笔补偿随之删除 ——
   两栏现在天然同线起点（都从 split 顶部开始），左栏还多出 45px 给表格。
   历史：45px 为实拍测量值，用于修「左卡起 y≈105、右卡起 y≈150」的错位；
   当年还刻意收窄到 .split-picker，避免误伤内层 .split-compare 的原文栏。 */
/* V5（2026-10-17）：外层左栏「选择病历」也拉到与右栏工作区**等高**并让卡内内容撑满。
   此前外层沿用 .split 的 align-items:start，左栏只有自身内容高（1680 下 652px），
   右栏 949px —— 297px 空白整块裸露在左卡下方的页面底上（用户反馈的「两栏不齐、
   下面一大块空」）。stretch 后左卡填满该列，卡内纵向弹性：标题条固定、主体吃掉剩余高度、
   表格吃掉主体剩余高度（表是卡内最大的那块），分页紧随其后。
   多余空间落在表格**内部**（行不满时表现为表体留白，空态则居中），而不是裸露在卡片外面。
   P0-2：表格高度改由这条 CSS 链决定（.fill-table + height="100%"），
   不再用 useFillTableHeight 量卡片像素（那套依赖 DOM 时机，换档/数据变化都要重量）。
   ⚠️ 内层 .split-compare 的右栏另有 V4 的处理（.empty-center 上下均分），两处不冲突。 */
.split-picker { align-items: stretch; }
.split-picker > .pane:first-child {
  display: flex;
  flex-direction: column;
}
.split-picker > .pane:first-child > :deep(.panel) {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
  /* 等高后卡片贴住列底，去掉 PanelCard 自带的 12px 下外边距，避免底部多出一截 */
  margin-bottom: 0;
}
/* .panel-bd 在 PanelCard 内部（是 .panel 的子元素，不是 .pane 的），故用后代选择器，
   不能写子选择器 —— 写错会静默失效：卡片高度被撑开了，但主体不会跟着长高、分页也不会沉底 */
.split-picker > .pane:first-child :deep(.panel-bd) {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
/* 卡内「吃满剩余高度」的表格容器：flex 吃掉主体剩余空间，表格自身 height="100%"。
   min-height 420 与改造前写死的档位一致（列高由内容决定时不会比那时更矮）。 */
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
}
.fill-table--picker {
  min-height: 260px;
  /* 2026-12-02：由「固定 calc(100vh - 573px)」改成吃满左卡剩余高度。
     原来固定值时，切到「批量解析」右栏（任务列表）比这更高，左卡被 .pane 的 stretch 拉高、
     表却停在旧高度，卡底就空出一条（用户截图「底部没对齐、左侧留白」）。
     现在左卡多高、表格就多高，两栏底边始终齐平；行多时仍是表体内滚。 */
  flex: 1 1 auto;
  height: auto;
  max-height: none;
  /* 表格不再参与「卡该多高」的测算：否则 height:100% 与网格自动行高互相撑高
     （实测整卡涨到 1270、表格 863、整页溢出 532） */
  contain: size;
}
/* V5：分页紧跟表格（表格已吃满卡片剩余高度，多余空间落在表体内部），padding 只保证 12px 间距。
   这里**不能**写 margin-top:auto —— 自动外边距会被 getComputedStyle 解析成一个具体像素值，
   早先那版 JS 定高会把它算进「表格下方的占位」，可用高度于是恒等于当前表格高度、
   表格永远停在最小值上；改成 CSS 定高后这个坑不再成立，但分页紧贴表格仍是本页口径。 */
/* 2026-11-17：表格与分页贴得太近（用户截图「载入」那一行直接咬住页码行）。
   原来这里用 padding-top 撑 12px 且把 margin 清零，与全局 .el-pagination 的口径不一致；
   改为「全局那档 margin 12 + 自身 padding 4」，视觉落 16px —— 本页页码是两行结构
   （页码行 / 每页条数行），第一行天然离表格更近，留多一点才不显挤。 */
/* 2026-12-02：卡头整行取消后，查询/重置、共 N 条、数据时间收成筛选上方的一条工具条 */
.picker-bar {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  min-width: 0;
  margin-bottom: var(--sp-3);
}
.pf-count { font-size: var(--fs-xs); color: var(--text-sub-strong); white-space: nowrap; }
.split-picker > .pane:first-child :deep(.picker-pager) {
  margin-top: var(--sp-3);
  padding-top: var(--sp-1);
  justify-content: flex-end;
  /* 全局 .el-pagination 是 flex-wrap:wrap（防窄容器溢出），这里左栏分页要一行吃完，
     改为不换行 + 收紧各段宽度；真放不下时由 .picker-pager 自己横向收敛，不外溢 */
  flex-wrap: nowrap;
  align-items: center;
  gap: 0;
  overflow: hidden;
}
.split-picker > .pane:first-child :deep(.picker-pager .el-pager li) {
  min-width: 24px;
  padding: 0;
  margin: 0;
}
.split-picker > .pane:first-child :deep(.picker-pager .el-pager) {
  gap: 0;
}
.split-picker > .pane:first-child :deep(.picker-pager .btn-prev),
.split-picker > .pane:first-child :deep(.picker-pager .btn-next) {
  min-width: 24px;
  margin: 0;
  padding: 0;
}
.split-picker > .pane:first-child :deep(.picker-pager .el-pagination__sizes) {
  margin-left: var(--sp-2);
}
.split-picker > .pane:first-child :deep(.picker-pager .el-pagination__sizes .el-select) {
  /* 2026-12-02 遮挡诊断：84px 的盒子里「20条/页」只有 40px 可用（剩 30 给箭头），
     后两个字被压在箭头底下。按内容算：50px 文字 + 30px 箭头 + 16px 内边距 = 96px，
     只加这 12px，仍然保证「684」这类三位页码在左栏一行放得下。 */
  width: 96px;
}
.split-picker > .pane:first-child :deep(.picker-pager .el-pagination__jump) {
  margin-left: var(--sp-2);
}
.split-picker > .pane:first-child :deep(.picker-pager .el-pagination__jump .el-input) {
  width: 38px;
  margin: 0 4px;
}
/* 2026-10-18 用户最终方案「固定一边 + 滚动条」：右 pane 补等高链，穿透 el-tabs 两层。
   左栏已用 .fill-table--picker{max-height:700} 锚定行高 1111px；右栏从 pane 到 PanelCard
   逐层 flex:1/min-height:0 拉到同一行高并填满，内容超高时在 .panel-bd 内部滚动，
   不再无限撑长页面。右 pane 上限 1111px = 左栏锚定行高（45 标签行 + 366 非表格块 + 700 表高），
   防止载入长病历后右卡自然高把整行再顶高，保证「固定一边」生效。
   选择器层级：.pane:last-child（本组件模板节点，无需 :deep）→ .nlp-tabs（el-tabs 根，
   class 由本模板传入，直接选）→ :deep(.el-tabs__content / .el-tab-pane)（Element 内部 DOM）
   → :deep(.panel / .panel-bd)（PanelCard 内部 DOM）。隐藏的 tab-pane 是 display:none 不参与布局。
   2026-10-19 修正：max-height → height（定锚）。max-height 只封顶、高度仍由内容驱动——
   右侧内容短（未载入/空态/结果少）时行高缩水，左列表与分页跟着变短；这正是用户反馈
   「切分页 / 执行抽取后选择病历与 NLP 解析长度会变」的根因。改为固定 height 后右栏恒定
   1111px，网格行高恒定 → 左列表恒 700、内层 .split-compare 恒等高，切分页 / 执行 /
   换病历 / 服务横幅出现均不改变页面长度；内容超高由 .panel-bd / 内栏 overflow:auto 内部滚动承接。 */
.split-picker > .pane:last-child {
  display: flex;
  flex-direction: column;
  /* 详见下方 @media (min-width:1201px)：两栏时靠 contain:size 让本栏脱开行高计算；
     单列（≤1200px，两栏上下堆叠）时没有「齐底边」这回事，用固定高度保证内部滚动。 */
  height: calc(100vh - 162px);
}
.split-picker > .pane:last-child .nlp-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
/* 本栏只留内容：标签行已由页级 .nlp-tabs-top 承担，这里隐藏 header，
   等高链从 .el-tabs__content 起算（见下几条）。 */
.split-picker > .pane:last-child .nlp-tabs :deep(.el-tabs__header) {
  display: none;
}
.split-picker > .pane:last-child .nlp-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.split-picker > .pane:last-child .nlp-tabs :deep(.el-tab-pane) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.split-picker > .pane:last-child .nlp-tabs :deep(.panel) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  margin-bottom: 0;
}
.split-picker > .pane:last-child .nlp-tabs :deep(.panel-bd) {
  flex: 1;
  min-height: 0;
  /* 必须声明 flex column：否则 .panel-bd 是 block，其子项 .split-compare 的 flex:1 1 auto
     不生效、按内容高停放，卡内 split-compare 下方残留裸空白（实测 149px）。
     与左栏 .panel-bd 同款；本规则带 .nlp-tabs 前缀，只命中右侧工作区卡，不影响批量 Tab
     （批量卡 .panel-bd 由 NlpBatchPanel 自己的 space-between 规则接管）。 */
  display: flex;
  flex-direction: column;
  overflow: auto;
  /* 同上层两栏：右卡外框不再把滚动传给 main（内层两栏才是真正滚的那一层） */
  overscroll-behavior: contain;
}
/* 右卡内「原文 / 抽取结果」两栏吸收多余高度：在 .panel-bd(flex column) 里吃满剩余空间 */
.split-picker > .pane:last-child .split-compare {
  flex: 1 1 auto;
  min-height: 0;
}
.pane { min-width: 0; }
.pane-hd { font-size: var(--fs-base); font-weight: bold; color: var(--ink); margin-bottom: var(--sp-2); }
.src-note { font-size: var(--fs-xs); color: var(--ink-mid); margin-left: var(--sp-2); }
.src-note.warn { color: var(--danger); }
.norm-note {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: 10px;
  line-height: 1.7;
}
.norm-note b { color: var(--ink); }
.norm-note.warn {
  background: var(--danger-surface);
  border-color: var(--danger-border-soft);
  color: var(--el-color-danger-dark-2);
}
/* 归一汇总（2026-12-03 重排）：一行数字 + 两行图例，ES 口径收进行尾 ⓘ。
   上一版是三段长句（201 字、241px 高），用户在质检页批注「描述不够清楚，字数太多」。 */
.norm-stat {
  position: relative;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: 10px;
  line-height: 1.7;
}
.norm-stat b { color: var(--ink); font-weight: bold; }
/* 未命中数算「该看一眼」的数：命中率偏低说明词典没收这个词，用户可能要补词典 */
.norm-stat b.bad { color: var(--danger); }
.ns-line + .ns-line { margin-top: 2px; }
/* 数字行：三个 KV 之间插一个中点分隔（列宽 361 时整行不折，避免出现落单的「0」） */
.ns-line { display: flex; flex-wrap: wrap; align-items: baseline; }
/* 首行给右上角 ⓘ 让出 20px，窄列（1280 时卡片仅 225px）时数字不会钻到图标底下 */
.norm-stat > .ns-line:first-child { padding-right: 20px; }
.ns-kv { white-space: nowrap; }
.ns-kv + .ns-kv::before { content: "·"; margin: 0 7px; color: var(--text-sub-strong); }
/* 三档明细：跟着「命中」走，字号不变、颜色降一档，与上面三个总数形成层级 */
.ns-detail { color: var(--text-sub-strong); }
/* 推断命中（包含 / 模糊）＝归一结果里唯一需要人看的一档，用次级强调色区分于正文 */
.ns-warn { color: var(--ochre-text); white-space: nowrap; }
.ns-info {
  /* 锚在卡片右上角：它不参与数字行的流式布局，1280 窄列时不会把行尾挤出一个落单的「0 ⓘ」 */
  position: absolute;
  top: 6px;
  right: 8px;
  display: inline-flex;
  align-items: center;
  color: var(--text-sub-strong);
  cursor: help;
}
.ns-info:hover { color: var(--ink); }
.ns-tip-pop { max-width: 340px; line-height: 1.6; }
.ns-tip-pop p { margin: 0 0 5px; }
.ns-tip-pop p:last-child { margin-bottom: 0; }
.ns-tip-pop b { color: #fff; font-weight: bold; }
.ns-legend {
  margin-top: var(--sp-2);
  padding-top: var(--sp-2);
  border-top: 1px dashed var(--line-soft);
  display: flex;
  flex-direction: column;
  gap: 1px;
  font-size: var(--fs-xs);
}
.ns-legend .lg { display: flex; align-items: flex-start; gap: 5px; }
/* 文案必须包在一个 span 里：.lg 是 flex 容器，裸文本节点与 <b> 会各自变成匿名 flex 项，
   于是「…把握，| 与归一无关 | ；规则兜底…」被 gap 拆成三段、换行后断成三行 */
.ns-legend .lg-t { flex: 1 1 auto; }
.ns-legend b { color: var(--ink); }
/* 图例上的小圆点：实心＝实体来源标签，空心＝归一标签，与卡片上的两种描边风格对应；
   none 只占位对齐，第三行没有对应标签 */
.dot { flex: 0 0 auto; width: 9px; height: 9px; border-radius: var(--radius-xs); margin-top: 5px; }
.dot.solid { background: var(--ink-mid); }
.dot.hollow { background: transparent; border: 1px solid var(--ochre); }
.dot.none { background: transparent; }
/* 无产出提示：把「为什么没有结果」摆到填写区上方，不藏在空态里 */
.nlp-off {
  background: var(--danger-surface);
  border: 1px solid var(--danger-border-soft);
  border-left: 3px solid var(--danger);
  border-radius: var(--radius-md);
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: var(--sp-3);
  font-size: var(--fs-xs);
  line-height: 1.8;
  color: var(--el-color-danger-dark-2);
}
.nlp-off b { color: var(--danger); }
/* 空结果块（2026-12-03）：与右下角服务提示卡同一副样子 ——
   状态点 + 标题 / 右上角动作 + 一句正文；配色、字号、内边距、圆角全部对齐那张卡，
   用户的原话是「改成和『抽取服务连不上 / 现在点执行抽取只会得到空结果…』一样就行」。
   位置：右栏是 space-between 的弹性格，分支不加 auto 边距会被推到底边；
   这里用 margin-bottom:auto 把它顶在「抽取结果」标题下面。 */
.sd-branch.is-top { margin-bottom: auto; }
.np-empty-result {
  display: flex;
  align-items: flex-start;
  gap: var(--sp-2);
  width: 100%;
  padding: 9px var(--sp-3) 9px 12px;
  background: var(--paper);
  border: 1px solid var(--line);
  border-left: 3px solid var(--ink-mid);
  border-radius: var(--radius-md);
}
.np-empty-result.is-danger {
  background: var(--danger-surface);
  border-color: var(--danger-border-soft);
  border-left-color: var(--danger);
}
.np-empty-result.is-warn {
  background: var(--ochre-surface);
  border-color: rgba(150, 113, 79, 0.32);
  border-left-color: var(--ochre);
  color: var(--ochre-ink);
}
/* 状态点不带呼吸环：这一栏记的是「这一次抽取的结果」，是留痕不是实时状态，
   会呼吸的只有右下角那张实时探测卡 */
.ner-mark {
  flex: 0 0 auto;
  width: 14px;
  height: 14px;
  margin-top: 3px;
  display: grid;
  place-items: center;
}
.ner-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--ink-mid); }
.np-empty-result.is-danger .ner-dot { background: var(--danger); }
.np-empty-result.is-warn .ner-dot { background: var(--ochre); }
.ner-body { flex: 1 1 auto; min-width: 0; }
/* 标题行：标题吃满、动作贴右 —— 与提示卡的 .np-top 同构 */
.ner-top { display: flex; align-items: center; gap: var(--sp-2); }
.ner-hd {
  flex: 1 1 auto;
  min-width: 0;
  font-size: var(--fs-base);
  font-weight: bold;
  line-height: 1.5;
  color: var(--ink);
}
.np-empty-result.is-danger .ner-hd { color: var(--danger); }
.np-empty-result.is-warn .ner-hd { color: var(--ochre-text); }
.ner-act { flex: 0 0 auto; }
.ner-text {
  margin-top: 1px;
  font-size: var(--fs-xs);
  line-height: 1.65;
  color: var(--text-sub-strong);
}
/* 服务状态提示条（25.7；2026-12-03 用户「我要的是和未登录的页面的提示信息的那个弹条一样的」）：
   取的是全站 ElMessage 的皮肤：浅红底 #fef0f0 / 描边 #fde2e2 / 2px 圆角 / 无投影 /
   16px 红色圆叉 / 14px 字。位置也照抄：水平居中、距顶 16px。
   fixed 是第 4 代的唯一结构性改动 —— 它不再是页面流里的整行条，出现与收起都不改任何盒尺寸。 */
.nlp-alert {
  position: fixed;
  /* 与 ElMessage 同一条水平中线；纵向比它低 44px：顶栏 52 高、标题占满 20–783，
     居中弹条压到 16 会盖住标题尾巴（401 那条 3 秒就走，可以盖；这条是常驻的，不行）。
     60 = 顶栏 52 + 8，正好落在顶栏与内容之间的空带里，两头都不挡。 */
  top: 60px;
  left: 50%;
  translate: -50% 0;
  z-index: 2050;
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  max-width: min(880px, calc(100vw - 32px));
  padding: 9px 12px 9px 11px;
  /* 直接用 Element Plus 自己的错误档三色，和 ElMessage 同一个来源，免得两处各调一遍 */
  background: var(--el-color-error-light-9, #fef0f0);
  border: 1px solid var(--el-color-error-light-8, #fde2e2);
  border-radius: var(--radius-xs);
  /* 没有入场动画，也不许被别人的动画借走 —— 两个坑都在切页时显形：
     ① 页面逐块显现（reveal.js）会把页根的直接子块编号上 .rv-in，它带的 page-rise 是
        animation 简写，权重 (0,3,0) 会整条覆盖这里的动画；240ms 后摘掉 .rv-in，
        animation 又回到这里、从 0% 重放 —— 一进一出正好闪两下（实测 BACK_150ms 时挂的
        是 page-rise 而不是本组件自己的动画）。模板上的 data-no-reveal 把它排除在编号之外。
     ② KeepAlive 切回缓存页时 DOM 被重新插入文档，任何 CSS 动画都会重放一遍。
     结论：常驻状态不要入场动效，它该一直在，而不是每次切页都「长出来」一次。 */
}
.nlp-alert .na-mark {
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  width: 16px;
  height: 16px;
  color: var(--el-color-error, #f56c6c);
}
.nlp-alert .na-mark svg { display: block; }
/* 标题红、正文深绿灰：整句 30 多字的正文如果也铺红，长驻在顶栏上会太吵；
   红色只留在「这是什么问题」这四个字上，与弹条的轻重一致 */
.nlp-alert .na-hd {
  flex: 0 0 auto;
  font-size: 14px;
  font-weight: bold;
  line-height: 1.5;
  white-space: nowrap;
  color: var(--el-color-error, #f56c6c);
}
.nlp-alert .na-text {
  flex: 1 1 auto;
  min-width: 0;
  font-size: 14px;
  line-height: 1.5;
  color: var(--text-sub-strong);
}
.nlp-alert .na-act { flex: 0 0 auto; }
/* 赭档（没开启 / 模型没加载）：系统是好的，只是抽得少，不该借报错的浅红底。
   换成赭色浅底 + 32% 描边（ochre 没有现成的浅边框令牌，与 danger 那条 #e3c3bb 同一轻重）。 */
.nlp-alert.is-warn {
  background: var(--ochre-surface);
  border-color: rgba(150, 113, 79, 0.32);
}
.nlp-alert.is-warn .na-mark { color: var(--ochre); }
.nlp-alert.is-warn .na-hd { color: var(--ochre-text); }

/* 28.13：空态引导文案，居中但不喧宾夺主 */
.empty-hint { max-width: 360px; margin: 0 auto; font-size: var(--fs-xs); color: var(--text-sub-strong); line-height: 1.8; }

/* 原文模块化字段；分区常显 + **单列**栅格（2026-12-02 用户：「一行只填写一个实体」）。
   原先 2 列时四诊/诊断/处方并排塞两个字段（望诊|舌诊、中医诊断|辨证结论、随访|治疗效果），
   读原文要左右跳；现在每个实体独占一行、输入框铺满卡宽，长句不再挤成 150px 一截。
   控件尺寸统一由 el-form 的 size="large" 决定（40px） */
.form-grid { display: grid; grid-template-columns: minmax(0, 1fr); gap: 0 10px; }
.form-grid .wide { grid-column: auto; }
.form-group { margin-bottom: var(--sp-1); }
.group-hd {
  position: relative;
  padding: var(--sp-1) 0 var(--sp-1) var(--sp-2);
  margin-bottom: 6px;
  font-size: var(--fs-xs);
  font-weight: bold;
  color: var(--ink);
  border-bottom: 1px solid var(--line);
}
/* 竖条取值与面板标题同源（theme.css 的 --hd-bar-*）；垂直位置以行盒中线为准，
   原先写死 top:4px，条子会浮在 13px 字身的上半截外面 */
.group-hd::before {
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
.form-grid :deep(.el-form-item) { margin-bottom: 6px; }
.form-grid :deep(.el-form-item__label) { font-size: var(--fs-xs); color: var(--text-sub-strong); line-height: 1.5; padding-bottom: 0; }
.field-form { margin-bottom: 6px; }
/* 28.17：点结果实体后命中的字段高亮，与下方原文片段标记同一色系 */
.form-grid :deep(.el-form-item.src-hit) {
  background: var(--ochre-light);
  border-radius: var(--radius-md);
  box-shadow: 0 0 0 1px var(--ochre);
}
/* 整段文本只读对照：默认收起，不占填写区版面。
   2026-12-03：标题行改按钮（details/summary 已换掉，理由见模板注释），
   开合交给 theme.css 的 ⑤ .collapse —— 这里只管标题外观与三角旋转。 */
.composed-panel {
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: 0 var(--sp-3);
  margin-bottom: 10px;
}
.composed-hd {
  appearance: none;
  -webkit-appearance: none;
  display: block;
  width: 100%;
  padding: var(--sp-2) 0;
  border: 0;
  background: none;
  font: inherit;
  font-size: var(--fs-xs);
  color: var(--ink-mid);
  text-align: left;
  cursor: pointer;
}
.composed-hd:focus-visible {
  outline: 2px solid rgba(47, 70, 57, 0.45);
  outline-offset: 2px;
  border-radius: var(--radius-xs);
}
/* 折叠三角改矢量（2026-12-01）：字形 ▸/▾ 在 13px 下会糊、基线随字体漂，改内联 SVG。
   2026-12-03：不再换第二张图，改成同一张图 rotate 90°，展开时三角「转过去」而不是瞬移 */
.composed-hd::before {
  content: '';
  display: inline-block;
  width: 10px;
  height: 10px;
  margin-right: 5px;
  vertical-align: -1px;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='%233d5a4c' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='m9 5.5 6.5 6.5-6.5 6.5'/%3E%3C/svg%3E");
  background-repeat: no-repeat;
  background-size: 100% 100%;
  transition: transform var(--dur-fast) var(--ease-out);
}
.composed-panel.is-open .composed-hd::before { transform: rotate(90deg); }
.composed-panel.is-open { padding-bottom: 10px; }
/* 执行抽取 / 保存吸底：字段区较长，主操作始终可见 */
.pane-actions {
  position: sticky;
  bottom: 0;
  background: var(--surface);
  padding: var(--sp-2) 0;
  border-top: 1px solid var(--line);
  z-index: 1;
}
.composed {
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--sp-3) var(--sp-3);
  font-size: var(--fs-xs);
  line-height: 1.9;
  color: var(--text);
  /* 批次16 · 16.5：去掉框内滚动。
     这里原本是 max-height:220px + overflow:auto —— 正是本项目「长内容同页展开」口径要避免的
     那种框内滚动：内容在 220px 处被截断，用户得在面板里再滚一层才能看全（本页上方注释
     记为「第九轮改回同页展开」时漏掉的这处）。同页展开即可，页面自身滚动。 */
  white-space: pre-wrap;
  margin-bottom: 10px;
}
/* 28.17：整段文本里被点中的原文片段标记 */
.composed mark.hit {
  background: var(--ochre-light);
  color: var(--ochre-text);
  font-weight: 600;
  border-radius: var(--radius-sm);
  padding: 0 var(--sp-1);
}
:deep(.row-active) td { background: var(--ink-light) !important; }

/* 2026-12-04（用户：结构化解析的下沿与日志审计差一截）：两栏卡底原为 935，日志审计是 967，
   差 32px。全站基线是 min-height: calc(100vh − 130px)（见 theme.css .page-fill）；
   本页没有单一主面板（左右两卡并列），不能套 .flow-fill，所以直接把根节点拉到同一高度，
   再让 .split-picker 吃掉剩余空间、两列 stretch 到同一行高 —— 卡底随之下移到内容区下沿 −17px。
   只在并排档（>1200px）stretch：单列堆叠时两卡上下排，没有齐底边这回事。 */
.nlp-page {
  display: flex;
  flex-direction: column;
  min-height: calc(100vh - 130px);
}
.nlp-page > .split {
  flex: 1 1 auto;
  min-height: 0;
}
@media (min-width: 1201px) {
  .nlp-page > .split.split-picker {
    align-items: stretch;
  }
  .nlp-page > .split.split-picker > .pane {
    min-height: 0;
    display: flex;
    flex-direction: column;
  }
  .nlp-page > .split.split-picker > .pane > .panel {
    flex: 1 1 auto;
    min-height: 0;
    /* PanelCard 默认 10px 下边距会让卡底比其它页高 10px */
    margin-bottom: 0;
  }
}

/* V8：原先这里有一条 `@media (max-width: 1560px) { .form-grid { 2 列 } }` ——
   基础栅格已改为 2 列（见上方 .form-grid），该断点与基础样式重复，故删除；
   降 1 列的职责只留给 ≤900px，不再需要中间档。 */
@media (max-width: 1200px) {
  .split { grid-template-columns: 1fr; }
}
@media (max-width: 900px) {
  .form-grid { grid-template-columns: 1fr; }
  .form-grid .wide { grid-column: auto; }
}
</style>
