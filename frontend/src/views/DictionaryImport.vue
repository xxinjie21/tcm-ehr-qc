<template>
  <div class="dict-import">
    <!-- M2：导入页常驻返回入口 —— 面包屑不可点，未成功导入/导入失败时
         页面不能连一条出路都没有，否则用户卡死在这；全部角色都需要。
         L6：复用 rh-link 不合适（那是给提示条用的 13px 文字链），
         挂在页头主入口上显得突兀；改用与页内其余操作一致的 el-button。 -->
         <!-- （用户）：顶部「返回术语词典」按钮去掉 —— 侧栏已有独立入口，
         页面顶部这条只为「没有出路」兜底，现在出路在侧栏，留着重了。
         导入成功 / 失败区的返回按钮仍然保留（那两处是流程结束时的下一步）。 -->
         <!-- 组员进本页时整页按钮都是灰的（后端也会 403），但界面上没有一句话说清为什么。
         不加这条，读起来就是「功能坏了」「为什么点不动」。 -->
    <div v-if="!userStore.canWriteOrgDict && !userStore.canWriteBaseDict" class="readonly-bar">
      组内词典仅本组组长可维护，系统默认词典仅管理员可维护。你当前只能查看：需要补词请把词表发给组长。
    </div>
    <!--
      批量导入词典。

      **两种去向，都需要组长 / 管理员**：
        · 「合并进组内词典」：只增不删，同标准词合并别名
        · 「整层替换」：以文件为准，文件里没有的词条会被删除（确认框会报净删除条数）
      组员只读词典，需要补词请把词表发给组长。写前自动归档，可在「术语词典」页回滚。
      提案审核与本机个人词典均已下线；原「词典维护」中间页已撤。
    -->
 <!-- 导入后的重跑引导：
         词表改了不等于归一结果改了 —— structured_data 是解析时写下的快照。
         不说清楚，用户会以为「导入没生效」，然后反复重传同一个文件。

         ⚠️ 修正说明：让用户重跑「结构化解析 + 质控」方向错了。
         解析只负责把文本抽成实体，实体→标准词的映射由**归一**完成；
         补词表只需重跑归一（接口 /nlp/extract/batch/normalize-only），
         不必重跑解析 —— 后者代价大得多（重抽约 1 小时 vs 仅归一约 17 分钟），
         且会重算全部抽取结果，引入不必要的波动。
         质控仍要重跑：归一结果变了，扣分明细跟着变。 -->
    <div v-if="rerunNeeded" class="rerun-hint">
      <div class="rh-title">词表已生效，重跑一次归一即可套到已有病历</div>
      <div class="rh-desc">
        已有病历里的归一结果是<b>上次归一那一刻</b>算好的快照，新词条不会自动套上去 ——
        重跑<b>归一</b>（不必重跑解析）+ 质控即可生效。
      </div>
      <div class="rh-ops">
        <el-button type="primary" size="small" :loading="rerunning" @click="rerunAll">
          立即重跑归一与质控
        </el-button>
        <router-link class="rh-link" to="/dashboard">查看首页质量概览</router-link>
        <!-- 与「查看首页质量概览」并排：导入完这一页的任务就结束了，用户要么去看结果，
             要么回词典确认新词条 —— 两条出口都给，别让人靠侧边栏自己找路 -->
        <router-link class="rh-link" :to="backPath">{{ backLabel }}</router-link>
        <!-- 「稍后再说」：与左侧两条出口的区别是「什么都不做」，所以给它一个真按钮，
             点了把这条提示收起来 —— 重跑入口在首页看板的「标准化质量」区，随时能回去。 -->
        <el-button link class="rh-skip" @click="dismissRerun">
          稍后再说（可随时回来重跑）
        </el-button>
      </div>
    </div>

    <PanelCard title="批量导入词典">
      <!-- 第一步：选类型 -->
      <div class="step">
        <div class="step-no">1</div>
        <div class="step-body">
          <div class="step-t">选术语类型</div>
          <div class="step-d">导入内容归入所选类型的词典，与词典页的类型切换一致。</div>
          <el-select v-model="type" style="width: 160px" size="small" aria-label="术语类型">
            <el-option v-for="t in TYPES" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </div>
      </div>

      <!-- 第二步：选文件 -->
      <div class="step">
        <div class="step-no">2</div>
        <div class="step-body">
          <div class="step-t">上传词典文件</div>
          <div class="step-d">
            支持 Excel / CSV / JSON。首列<b>标准术语</b>，第二列<b>别名</b>（可选，多个用「、」分隔）。
          </div>
          <el-upload
            ref="uploadRef"
            v-model:file-list="dictFileList"
            drag
            :auto-upload="false"
            :limit="1"
            :on-change="onFileChange"
            :on-remove="onFileRemove"
            :on-exceed="onFileExceed"
            accept=".xlsx,.xls,.csv,.json"
          >
            <div class="upload-tip">
              拖拽文件到此处，或<em>点击选择</em>
              <div class="sub">支持 Excel / CSV / JSON，单个文件不超过 50MB</div>
            </div>
          </el-upload>

          <!-- 上传文件这条路径也要能用 AI 建议。
               AI 按钮只长在下面的粘贴块里时，上传的人不会把它和文件联系起来；
               这里给一个属于「上传」自己的入口。两条路径各按各的输入取词，
               但结果落到**同一块**建议面板（见下方 .ai-suggest）。
               形态取「我的 LLM」里「启用 LLM」同款的 el-switch（只借外观，不借那边的逻辑）：
               打开 = 对文件解析出的词条跑一次建议，关闭 = 收起建议面板。 -->
          <div class="upload-foot">
            <span class="uf-label">开启 AI 建议</span>
            <el-switch
              v-model="uploadSuggestOn"
              :loading="suggestLoading"
              :disabled="!importTerms.length || isPastedFile"
              @change="onUploadSuggestToggle"
            />
            <span class="tip">
              逐条判断「挂别名 / 新建标准词」，确认后再导入
            </span>
          </div>

          <!-- 没有现成文件时不必先去造一个：直接在这里录词即可。两个方式：
               · 逐条填写（默认）—— 标准词 / 别名 各占一个输入框，列头写死标签，
                 不再靠「Tab 分隔」这种看不见的约定来区分两列（用户反馈：
                 标准词与别名很难区分填写）；
               · 批量粘贴 —— 整列粘进来（Excel 两列、或一串顿号分隔的标准词）。
               两种方式共用一个出口：词条数组 → JSON File → 与上传完全相同的预览 / 提交链路。 -->
          <div class="entry-block">
            <div class="entry-head">
              <div class="paste-t">手动录入词条</div>
              <el-radio-group v-model="entryMode" size="small">
                <el-radio-button value="rows">逐条填写</el-radio-button>
                <el-radio-button value="paste">批量粘贴</el-radio-button>
              </el-radio-group>
            </div>

            <!-- 逐条填写：左框只收标准词、右框只收别名，列头写明各自是什么 -->
            <div v-if="entryMode === 'rows'" class="rows-editor swap-in">
              <div class="row-line row-head">
                <span>标准词<span class="req">*</span></span>
                <span>别名（可选，多个用「、」分隔）</span>
                <span class="row-op-hd"></span>
              </div>
              <div v-for="(r, i) in manualRows" :key="i" class="row-line">
                <el-input v-model="r.std" size="small" placeholder="标准词，如：神疲乏力" />
                <el-input v-model="r.alias" size="small" placeholder="别名，如：乏力、疲乏（可留空）" />
                <!-- 第三列只有 44px：文字「删除」在这里既拥挤又抢视线，换成与全站同一套的矢量垃圾桶 -->
                <el-button
                  text
                  size="small"
                  class="row-del"
                  title="删除这一行"
                  aria-label="删除这一行"
                  @click="removeRow(i)"
                ><AppIcon name="trash" :size="14" /></el-button>
              </div>
              <div class="row-foot">
                <el-button size="small" @click="addRow">+ 添加一行</el-button>
                     <!-- 两个录入方式给同一个入口：
                     入参各取自己那份词条，不靠 computed 猜来源 -->
                <el-button
                  size="small"
                  type="primary"
                  plain
                  :loading="suggestLoading"
                  :disabled="!manualTerms.length"
                  @click="askSuggest(manualTerms)"
                >AI 建议怎么补</el-button>
                <span class="tip">标准词必填，别名可留空；填写后自动预览</span>
                <span v-if="manualTerms.length" class="paste-ok">已识别 {{ manualTerms.length }} 条</span>
              </div>
            </div>

            <div v-else class="paste-block swap-in">
              <div class="paste-d">
                每行一条，标准词与别名之间用 Tab 分隔（Excel 复制即 Tab）；也可粘贴「A、B、C」这类连续的标准词。<b>粘贴后自动预览。</b>
              </div>
                   <!-- 初始一行；
                   粘贴多行后由 v-autoheight 撑开，不再一上来就占 4 行空白 -->
              <el-input
                ref="pasteTextRef"
                v-model="pastedText"
                type="textarea"
                v-autoheight
                :rows="1"
                @keydown.tab="onPasteTab"
                placeholder="神疲乏力&#10;食少纳呆&#10;恶风&#9;平时也怕风"
              />
              <div class="paste-foot">
                <!-- 主路径是「粘完自动解析」，这颗按钮只在自动解析漏掉时兜底（比如粘完立刻切窗口回来） -->
                <el-button size="small" :disabled="!parsedPasted.length" @click="usePastedText()">
                  立即解析（{{ parsedPasted.length }} 条）
                </el-button>
                <el-button
                  size="small"
                  type="primary"
                  plain
                  :loading="suggestLoading"
                  :disabled="!parsedPasted.length"
                  @click="askSuggest(parsedPasted)"
                >AI 建议怎么补</el-button>
                <el-button
                  v-if="pastedText.trim()"
                  size="small"
                  text
                  @click="pastedText = ''"
                >清空</el-button>
                <span v-if="!pastedText.trim()" class="tip">
                  粘贴内容会自动识别，AI 建议基于此处内容生成
                </span>
                <span v-if="pastedText.trim() && !parsedPasted.length" class="paste-warn">
                  未解析出词条，请检查格式
                </span>
                <span v-if="pastedText.trim() && parsedPasted.length" class="paste-ok">
                  已识别 {{ parsedPasted.length }} 条{{ isPastedFile ? '，预览见下方第 3 步' : '' }}
                </span>
              </div>
            </div>

            <!-- 已有真实文件时输入不会被自动顶掉，得说清楚，否则用户以为没生效 -->
            <div v-if="hasEntryInput && importFile && !isPastedFile" class="paste-warn">
              已上传文件，手动录入不会替换它；要改用手动录入，先点第 3 步的「撤回」。
            </div>
            <!-- M3①：AI 不可用的前置提示 —— 先告诉用户会拿到什么，
                 而不是让他点完、等一次往返、再发现是张需要手工逐条填的空表。 -->
            <div v-if="llmAvailable === false" class="ai-off">
              没有可用模型（右上角「导入 LLM」填 API Key）。现在点「AI 建议怎么补」只返回词表里字面相近的候选，需人工判断。
            </div>
          </div>

          <!-- AI 建议结果：只出候选，必须逐条确认后才生成词条。
               不直接落库是刻意的 —— 归一链路不消费 LLM 判定，判定地基仍是规则与人工。 -->
          <div v-if="suggestions.length" class="ai-suggest swap-in">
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
                  <el-tag
                    v-if="row.source === 'model'"
                    size="small"
                    type="warning"
                    effect="plain"
                    class="as-tag"
                  >AI 生成</el-tag>
                  <el-tag v-else-if="row.source === 'dict'" size="small" effect="plain" class="as-tag">
                    词表命中
                  </el-tag>
                </template>
              </el-table-column>
            </el-table>
            <div class="as-foot">
              <el-button size="small" type="primary" :disabled="!confirmable.length" @click="applySuggestions">
                采用结果（{{ confirmable.length }} 条）
              </el-button>
              <el-button size="small" @click="suggestions = []">关闭</el-button>
              <span class="tip">
                {{ entryMode === 'rows' ? '采用后会填回上方「逐条填写」，核对无误再导入' : '采用后会填回上方粘贴框，核对无误再导入' }}
              </span>
            </div>
          </div>
        </div>
      </div>

      <!-- 第三步：确认 -->
      <div class="step">
        <div class="step-no">3</div>
        <div class="step-body">
          <div class="step-t">选择去向并确认</div>
          <div class="step-d">{{ modeTip }}</div>
 <!-- dry-run 预览。后端 /dictionary/parse 明确「只解析、不落库」，
               所以可以放心在点确认之前先把影响面摆出来（条数 + 前几条样例）。 -->
          <div class="prev-slot">
            <span v-if="previewLoading" class="tip">正在解析文件（只解析，不会写入任何数据）…</span>
            <template v-else-if="preview && preview.terms.length">
              <div class="prev-head">
                <b>将写入 {{ preview.count }} 条术语</b>
                <!-- AI 判「应忽略」的条目若只写在建议面板里，「将写入 N 条」会照样把它算进去，
                     两个数字互相矛盾。这里给一个显式剔除动作：点一下按建议重建待导入文件，
                     预览 / 文件 / 实际导入三者同步减少 —— 建议仍不自动生效，改不改由用户定。 -->
                <el-button
                  v-if="aiIgnored.length"
                  size="small"
                  text
                  type="primary"
                  @click="excludeIgnored"
                >按 AI 建议剔除（{{ aiIgnored.length }} 条）</el-button>
                <!-- M10：生成待导入文件后必须能撤回 —— 否则只能刷新页面才能回到初始态 -->
                <el-button size="small" text @click="clearImportFile">撤回</el-button>
              </div>
              <div v-if="aiIgnored.length" class="prev-stale">
                AI 建议忽略：{{ aiIgnored.join('、') }} —— 未被自动剔除，需要排除请点上方「按 AI 建议剔除」
              </div>
              <!-- H5：粘贴内容改过之后，这份明细与待导入文件都已过期。
                   提示放在表格**上方**，避免用户把下面这份旧明细当成「当前要导入的内容」。 -->
              <div v-if="pastedStale" class="prev-stale">
                粘贴内容刚改过，正在重新解析…（若一直停在这里，点上方「立即解析」）
              </div>
              <!-- M8：把解析出的词条**逐条**摆出来。只给「条数 + 前 6 条示例」时，
                   而这一步之后是覆盖型导入（直写基线会整体替换共享词典），用户没有可核对的东西。
                   表体 max-height 内滚，不撑破「1600×900 一屏」的版式约束。 -->
              <el-table :data="preview.terms" size="small" border max-height="260" class="prev-table">
                <el-table-column prop="standardTerm" label="标准术语" min-width="140" />
                <el-table-column label="别名" min-width="160">
                  <template #default="{ row }">
                    <span v-if="row.aliases?.length">{{ row.aliases.join('、') }}</span>
                    <span v-else class="tip">—</span>
                  </template>
                </el-table-column>
              </el-table>
            </template>
            <span v-else-if="importFile" class="tip">未取得预览（格式不符），仍可继续，请自行确认内容</span>
          </div>

          <!-- M11：体检必须在**导入前**可见。
               它是解析接口在预览阶段就返回的，若被丢弃、只在「导入本地」成功后才显示，
               而「直接生效到小组基线」这条覆盖型路径更是永远看不到 —— 偏偏它最需要先看体检。
               与结果区那份体检是同一段结构：两处互斥（这里 !result、那里 result），
               刻意不抽组件 —— 两处的上下文文案不同，且本项目单文件页面惯例外置组件成本更高。 -->
          <div v-if="!result && lintIssues.length" class="lint swap-in">
            <div class="lint-hd">
              词表体检：{{ lintErrors }} 项需要修改，{{ lintWarnings }} 项建议确认
            </div>
            <div v-for="(it, i) in lintIssues" :key="i" class="lint-item" :class="it.level">
              <div class="lint-top">
                <el-tag size="small" :type="it.level === 'error' ? 'danger' : 'warning'" effect="plain">
                  {{ it.level === 'error' ? '需修改' : '建议确认' }}
                </el-tag>
                <span class="lint-msg">{{ it.message }}</span>
                <span v-if="it.count > 1" class="lint-count">（{{ it.count }} 条）</span>
              </div>
              <div v-if="it.terms" class="lint-terms">{{ it.terms }}</div>
              <div v-if="it.advice" class="lint-advice">{{ it.advice }}</div>
            </div>
          </div>

          <!-- 确认区：去向选择 + 主操作 + 状态提示收成一组，与上方的预览明细 / 词表体检
               用一条分隔线分开。这样这一步在版面上是**两个阶段** ——
               先「核对上面那份明细」，再「在下面选去向、点导入」；
               它们若竖着堆成一长串，主操作跟在一堆说明后面，找不到落脚点。 -->
          <div class="confirm-area">
            <!-- 组长/管理员可选写入口径；其余身份只有本地一条路，不给选择避免困惑。
                 融合：原「词典维护」页的「保存改动（整层覆盖）」挪到这里，
                 成为第三种去向「整层替换」—— 合并只增不删，替换以文件为准（可净删除）。 -->
            <div v-if="canDirect" class="target-row">
              <span class="tr-key">导入方式</span>
              <el-radio-group v-model="mode" size="small">
                <el-radio-button value="direct">合并进组内词典（只增不删）</el-radio-button>
                <el-radio-button value="replace">整层替换（以文件为准）</el-radio-button>
              </el-radio-group>
            </div>

            <!-- 写入层是「方式」之下的第二级选择：给前缀标签 + 轻一档的描边，
                 否则两组 radio 长得一样，像并排摆了四个按钮 -->
            <div v-if="isAdmin && mode !== 'local'" class="target-row target-row--layer">
              <span class="tr-key">写入层</span>
              <el-radio-group v-model="target" size="small">
                     <!-- 组内层只归本组组长：管理员不是本组组长时这一项置灰，
                     与后端 requireDictWrite 同口径，避免「选得了、点了 403」 -->
                <el-radio-button value="org" :disabled="!userStore.canWriteOrgDict">当前组织</el-radio-button>
                <el-radio-button value="base">基础层（影响所有组织）</el-radio-button>
              </el-radio-group>
              <span v-if="!userStore.canWriteOrgDict" class="tip">
                当前组你不是组长：组内词典只归组长维护，这里只能写基础层
              </span>
            </div>

            <el-button
              type="primary"
              class="do-btn"
              :loading="submitting"
              :disabled="!canImport"
              @click="handleSubmit"
            >{{ submitLabel }}</el-button>
            <!-- H5：粘贴内容变了就必须重新生成，不能拿着旧文件往下导 -->
            <span v-if="pastedStale" class="prev-stale">粘贴内容刚改过，正在重新解析…</span>
            <span v-else-if="!importFile" class="tip">{{ hasEntryInput ? '正在解析，稍后即可导入' : '请先上传文件，或在上方逐条填写 / 粘贴词条' }}</span>
            <!-- H2：导入失败要在页内可见、可重试，不能只靠一闪而过的 toast -->
            <div v-if="submitError" class="import-err swap-in" role="alert">
              <b>导入失败：</b>{{ submitError }}
            </div>
          </div>
        </div>
      </div>

<div v-if="result" class="import-result swap-in">
          <StatCard label="文件解析" :value="result.parsed" />
          <StatCard v-if="result.failed > 0" label="解析失败" :value="result.failed" tone="red" />
          <StatCard v-if="result.added != null" label="本地新增" :value="result.added" />
          <div class="what-next">
            <b>接下来会怎样：</b>{{ nextStepText }}
          </div>

 <!-- 词表体检：这些问题导入时不会报错，
               但会让词条悄悄变少或归一失效，所以在这里指出来 -->
          <div v-if="lintIssues.length" class="lint">
            <div class="lint-hd">
              词表体检：{{ lintErrors }} 项需要修改，{{ lintWarnings }} 项建议确认
            </div>
            <div v-for="(it, i) in lintIssues" :key="i" class="lint-item" :class="it.level">
              <div class="lint-top">
                <el-tag size="small" :type="it.level === 'error' ? 'danger' : 'warning'" effect="plain">
                  {{ it.level === 'error' ? '需修改' : '建议确认' }}
                </el-tag>
                <span class="lint-msg">{{ it.message }}</span>
                <span v-if="it.count > 1" class="lint-count">（{{ it.count }} 条）</span>
              </div>
              <div v-if="it.terms" class="lint-terms">{{ it.terms }}</div>
              <div v-if="it.advice" class="lint-advice">{{ it.advice }}</div>
            </div>
          </div>

          <div v-if="result.failures?.length" class="failures">
            <div class="ded-hd">解析失败的行（这些不会被导入）</div>
            <div v-for="(f, i) in result.failures" :key="i" class="ded-item">
              第 {{ f.row }} 行：{{ f.reason }}
            </div>
          </div>

          <!-- 导入完成后给出明确出口。
               这一页导入完若「断」在这里：没有任何按钮回到术语词典，
               用户只能自己去侧边栏找路（面包屑也不是链接）。 -->
          <div class="import-done-ops">
            <el-button type="primary" @click="goDictionary">{{ backLabel }}</el-button>
            <span class="tip">可在「术语词典」页核对刚导入的词条</span>
          </div>
        </div>
    </PanelCard>

    <PanelCard title="格式示例">
      <!-- 直接给可照抄的样子，比抽象描述省事 -->
      <div class="sample">
        <div class="sample-t">Excel / CSV（两列：标准术语、别名）</div>
        <table class="sample-tb">
          <thead><tr><th>标准术语</th><th>别名</th></tr></thead>
          <tbody>
            <tr><td>肝郁气滞</td><td>肝气郁结、肝郁</td></tr>
            <tr><td>柴胡</td><td>北柴胡、醋柴胡</td></tr>
          </tbody>
        </table>
        <div class="json-sec">
        <div class="sample-t">JSON（等价写法）</div>
        <!-- 一行一个字段：这张卡只有 320~420px 宽，整条对象写成一行会被右边缘截断
             （"aliases": ["北柴胡", "醋… 后面看不全）—— 示例卡是给人照抄的，
             看不全就等于没给。 -->
        <pre class="code">[
  {
    "standardTerm": "肝郁气滞",
    "aliases": ["肝气郁结", "肝郁"]
  },
  {
    "standardTerm": "柴胡",
    "aliases": ["北柴胡", "醋柴胡"]
  }
]</pre>
        </div>
      </div>
    </PanelCard>
  </div>
</template>

<script setup>

/**
 * 页面：词典批量导入（路由 /dictionary/import）
 * 区域：三步卡（选类型 → 粘贴 / 上传 → 解析预览）、右栏预览与统计、确认导入 / 草稿归档、AI 补词。
 * 接口：POST /api/dictionary/parse、POST /api/dictionary/import、
 *       POST /api/dictionary/archives/from-draft、POST /api/ai/async/termsuggest。
 * 流程：选类型 → 粘贴或选文件 → 解析出词条与统计 → 人工检查 → 确认导入 → 提示新版本与索引状态。
 * 边界：导入必须带 expectedVersion（整层乐观锁）；解析失败不写任何数据；重复标准词按合并处理并在预览标出。
 */

// 批量导入词典。
import { ref, computed, onMounted, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, genFileId } from 'element-plus'
import PanelCard from '@/components/PanelCard.vue'
import StatCard from '@/components/StatCard.vue'
import { importDict, parseDictFile, getTerms, saveTerms } from '@/api/dictionary'
import { runTermSuggest } from '@/api/ai'
import { getLlmConfig } from '@/api/llm'
import { submitNlpNormalizeBatch } from '@/api/nlp'
import { recomputeQc } from '@/api/qc'
import { confirmBox } from '@/utils/confirm'
import { apiErrorMessage } from '@/utils/errorMessage'
import { useUserStore } from '@/stores/user'
import { splitAliases } from '@/utils/terms'
import { vAutoheight } from '@/utils/autoheight'

const TYPES = [
  { value: 'disease', label: '疾病' },
  { value: 'pattern', label: '证候' },
  { value: 'symptom', label: '症状' },
  { value: 'herb', label: '中药' },
  { value: 'formula', label: '方剂' },
  { value: 'tongue', label: '舌象' },
  { value: 'pulse', label: '脉象' },
  { value: 'cause', label: '病因' }
]
const typeLabel = (v) => (TYPES.find((t) => t.value === v) || {}).label || v

const userStore = useUserStore()
const isAdmin = computed(() => userStore.role === '管理员')
/**
 * 「直接写入目标层」的资格 = 当前选中层可写。
 *
 * 按身份算（管理员 || 组长）时，管理员在不是组长的组织里选「当前组织」也会有
 * 整层替换按钮，点下去后端 403。所以按**目标层**判断：
 * base 层只认系统管理员，org 层只认本组组长 —— 与后端 requireDictWrite 完全一致。
 */
const canDirect = computed(() => canWriteTarget.value)

// 导入完成后回术语词典。用 router.push 而不是 <router-link>：
// 结果区里它要呈现为**主按钮**（这一步的出口），而 rh-link 那套链接样式是给提示条用的。
const router = useRouter()
// 来源页（「术语词典」）会把当前选中的类型放进 query.type，下面用它决定默认值
const route = useRoute()
/** 返回去向：一律回术语词典并带上当前类型（融合后「词典维护」中间页已撤，
 *  旧链接的 from=manage / from=mine 也收口到这里，不再 404） */
const backPath = computed(() => ({ path: '/dictionary', query: { type: type.value } }))
const backLabel = computed(() => '返回术语词典')
const goDictionary = () => router.push(backPath.value)

const uploadRef = ref(null)
const dictFileList = ref([])
// dry-run 预览结果 { count, terms } 与加载态
const preview = ref(null)
const previewLoading = ref(false)
const importFile = ref(null)
/** M9：本次待导入文件解析出的完整词条 —— AI 建议的入参，上传与粘贴共用 */
const importTerms = ref([])
const submitting = ref(false)
/** H2：导入失败要在页内可见、可走，不能只靠一闪而过的 toast */
const submitError = ref('')
const result = ref(null)
/** 词表体检结果，来自 /parse 响应的 lint 段 */
const lint = ref(null)
/** 导入完成后置位：提示需要重跑解析，mode=direct 时才提示（本地词典不影响基线） */
const rerunHint = ref(null)
const rerunning = ref(false)
/** 「稍后再说」把本次提示收起来了；下一次导入会重新放出来 */
const rerunDismissed = ref(false)
// 类型默认跟随来源：从「术语词典」页某类型点「批量导入」进来时，路由 query 带该类型，
// 这里按 TYPES 白名单校验后采用；缺失或非法（侧边栏入口 / 直接敲 URL）回落 'herb'。
// 页内下拉仍可自由改 —— 只是默认值跟着来源走。
const qType = String(route.query.type || '')
const type = ref(TYPES.some((t) => t.value === qType) ? qType : 'herb')
// 本机个人词典已整体下线（个人词典不参与归一，留着只会造成两套词表）。
// 默认落到更安全的「合并进组内词典」——整层替换会删词，不该成为默认。
const mode = ref('direct')
const target = ref('org')
// 组内层只归本组组长：
// 管理员在自己不是组长的组织里进本页时，组内层写不进去，默认落到他确实能写的基础层，
// 免得一进来就是「选好了层、点提交才 403」。
if (!userStore.canWriteOrgDict && userStore.canWriteBaseDict) target.value = 'base'

/** 当前选中的写入层能不能写：base 看管理员，org 看本组组长 */
const canWriteTarget = computed(() =>
  target.value === 'base' ? userStore.canWriteBaseDict : userStore.canWriteOrgDict)

const modeTip = computed(() => {
  if (canDirect.value && mode.value === 'replace') {
    return '以文件为准整份替换：文件里没有的词条会被删除（确认框会报净删除条数），替换前自动归档可回滚。'
  }
  return '写入所选层：同一标准词合并别名，已有词条不会删除，确认后立即生效。'
})

const submitLabel = computed(() =>
  canDirect.value && mode.value === 'replace' ? '整层替换' : '合并导入')

const nextStepText = computed(() =>
  '可在「术语词典」页的「归档版本」查看这次快照（整层替换可回滚）。')

// 词表体检：优先取后端已排好序的 topIssues，没有就退回 errors+warnings。
// 用 topIssues 是因为它按「影响条数」降序 —— 界面上第一条永远是覆盖面最大、
// 改一处能消掉一大片的那条，而不是按检查顺序流水账。
const lintIssues = computed(() => {
  if (!lint.value) return []
  if (Array.isArray(lint.value.topIssues) && lint.value.topIssues.length) {
    return lint.value.topIssues
  }
  return [...(lint.value.errors || []), ...(lint.value.warnings || [])]
})
const lintErrors = computed(() => lint.value?.errors?.length || 0)
const lintWarnings = computed(() => lint.value?.warnings?.length || 0)

// 本机个人词典（localStorage 副本 + 合并确认弹窗）整体下线。
// 理由：个人词典不参与归一，留着等于维护第二套词表；需要留痕的旧草稿可在
// 「术语词典」页的「归档版本」里一键迁移成快照。

/**
 * dry-run 预览 —— 调「只解析、不落库」的解析接口（后端 javadoc 明确如此），
 * 算出条目数与前几条样例。覆盖型导入（组织 / 基础层）会把共享词典整体换掉，
 * 用户点确认前必须看到影响面，而不是只看到文件名。
 */
const loadPreview = async (file) => {
  previewLoading.value = true
  try {
    const form = new FormData()
    // H1 成因二：ES upload 组件回调给的是包裹对象，真正的原生文件在 .raw 上 ——
    // 直接塞 FormData 会被转成字符串 "[object Object]"（后端先报「缺少文件参数：file」）
    form.append('file', file?.raw ?? file)
    // H1 成因一：type 只放 query（parseDictFile 的 params 已带），表单里**不得再放一份** ——
    // 两处同时放会被后端判成「术语类型非法」（4001）
    const res = await parseDictFile(form, type.value)
    // 兼容两种返回：直接是数组，或包在 terms 里
    const terms = Array.isArray(res.data) ? res.data : (res.data?.terms || [])
    // M8：把**完整**词条留在 preview 里，第三步据此渲染明细表。
    // 只留 { count, sample: 前 6 条 } 时，用户拿不到可核对的东西。
    preview.value = {
      count: terms.length,
      terms
    }
    // M9：AI 建议改吃「本次待导入文件解析出的词条」——
    // 只吃粘贴框时，上传文件的路径完全够不着 AI 建议。
    importTerms.value = terms
    // M11：体检结果在预览阶段就拿到了，必须在导入**之前**摆出来 ——
    // 它正是决定「要不要现在导入」的依据。被丢弃时只在「导入本地」成功后才显示，
    // 而「直接生效到小组基线」这条覆盖型路径更是永远看不到。
    lint.value = res.data?.lint ?? null
  } catch {
    // 预览失败不阻断导入，但绝不假装「0 条」—— 置 null，界面按「未预览」呈现
    preview.value = null
    importTerms.value = []
    lint.value = null
  } finally {
    previewLoading.value = false
  }
}

const onFileChange = (file) => {
    importFile.value = file
    result.value = null
    submitError.value = ''
    // 换文件就清掉上一份的体检结果，否则会误以为是新文件的问题
    lint.value = null
 // 换文件即重算预览，避免「看着 A 的预览导入了 B」
    preview.value = null
    importTerms.value = []
    // 换文件后上一份建议已不适用：开关归位、面板收起
    uploadSuggestOn.value = false
    suggestions.value = []
    loadPreview(file)
  }
  // 移除文件与「撤回」同一语义（M10）：一并清掉预览与体检，避免残留上一个文件的明细
  const onFileRemove = () => clearImportFile()
const onFileExceed = (files) => {
  uploadRef.value?.clearFiles()
  const f = files[0]
  if (!f) return
  f.uid = genFileId()
  uploadRef.value?.handleStart(f)
  importFile.value = f
  // L5：静默替换会让用户以为两个文件都在队列里 —— 给一句提示
  ElMessage.warning('每次只能上传 1 个文件，已替换为最新选择')
}

// ---- 粘贴文本导入 ----
// 与文件导入共用同一条链路：把粘贴内容包装成 JSON File，后续的 dry-run 预览、
// 词表体检、直写基线 / 并入本地、重跑引导全部复用，不另写一套。
const pastedText = ref('')
const pasteTextRef = ref(null)

/**
 * 粘贴框内 Tab = 写一个制表符。
 *
 * 为什么必须拦：textarea 里 Tab 不是字符输入，浏览器默认行为是移动焦点；
 * 提示里又要求「标准词 Tab 别名」，于是手敲的用户永远敲不出合法格式，只能去 Excel 里绕。
 * 这里拦下默认行为，按光标/选区插入 \t，再交给 v-model 走同一套 700ms 自动预览。
 * Shift+Tab 不拦：那是通用的「回上一个控件」，抢了反而出不去。
 */
const onPasteTab = (e) => {
  if (e.shiftKey || e.isComposing) return
  const el = e.target
  if (!el || typeof el.selectionStart !== 'number') return
  e.preventDefault()
  const start = el.selectionStart
  const end = el.selectionEnd
  pastedText.value = el.value.slice(0, start) + '\t' + el.value.slice(end)
  nextTick(() => {
    const t = pasteTextRef.value?.textarea || el
    if (t && t.setSelectionRange) t.setSelectionRange(start + 1, start + 1)
  })
}

/**
 * 解析粘贴的文本为词条数组。
 *
 * 三种约定，按内容自动区分：
 *   · 多行            → 每行一条，行内分列出「标准词」与「别名」；
 *   · 单行含 Tab/竖线 → 按「标准词 + 别名」单条处理；
 *   · 单行不含分列符  → 按顿号 / 逗号拆成多个标准词（别名留空）。
 *     最后这条便于直接粘贴「神疲乏力、食少纳呆、…」这种顿号分隔的一串词。
 *
 * ⚠️ 单行必须靠 Tab/竖线来判「这是要分列」，不能靠逗号：单行里的逗号
 * 既可能是「多个词的分隔」也可能是「标准词与别名的分隔」，无法两全；
 * 而 Tab 只可能来自表格粘贴，语义唯一。
 */
const parsePastedTerms = (text) => {
  // 去掉开头空行与首尾空白，但**保留行首 Tab** —— 它是「首列为空」的信号，见下方注释
  const raw = String(text || '').replace(/^\n+/, '').replace(/\s+$/, '')
  if (!raw) return []
  // 只去行尾空白、保留行首 —— 行首的 Tab 是「首列为空」的信号（从表格复制到一列空值就会这样），
  // 若连行首一起 trim 掉，那行会被误当成一个标准词写进词典，正是要防的那类脏数据。
  const lines = raw.split(/\r?\n/).map((l) => l.replace(/\s+$/, '')).filter(Boolean)
  // 行内分列：Tab 是表格粘贴的主通道（从 Excel 复制就是 Tab），竖线与逗号一并认，
  // 让从 CSV 复制来的两列也能直接落进来。
  const splitCells = (line) => line.split(/[\t|,，;；]/).map((c) => c.trim())
  const out = []
  if (lines.length > 1) {
    for (const line of lines) {
      const cells = splitCells(line)
      const std = cells[0]
      if (!std) continue
      out.push({ standardTerm: std, aliases: splitAliases(cells.slice(1).join('、'), std) })
    }
    return out
  }
  if (/[\t|]/.test(lines[0])) {
    const cells = splitCells(lines[0])
    const std = cells[0]
    if (!std) return []
    return [{ standardTerm: std, aliases: splitAliases(cells.slice(1).join('、'), std) }]
  }
  for (const w of lines[0].split(/[、,，;；\s]+/)) {
    const std = w.trim()
    if (std) out.push({ standardTerm: std, aliases: [] })
  }
  return out
}

const parsedPasted = computed(() => parsePastedTerms(pastedText.value))

// 当前待导入文件是否来自粘贴（L2：措辞区分「内容 / 文件」、确认框源名判断）
const isPastedFile = computed(() => String(importFile.value?.name || '').startsWith('pasted-'))

// ---- H5：粘贴框与待导入文件必须同源 ----
// 「生成待导入文件」做出的是一份**独立快照**；此后改粘贴框并不会让它更新，
// 于是出现「屏幕上写 A、点下去导入 B」。这里给生成那一刻的内容记一个指纹，
// 粘贴框一旦对不上就让导入按钮失效。
// 用 computed 而不是 watch：内容改回原样时自动恢复可用，不白丢用户已生成的那份文件。
const pastedFingerprint = ref('')
/** 指纹 = 标准词 + 别名，顺序敏感（改一个别名也算变了） */
const fingerprintOf = (terms) => JSON.stringify(terms.map((t) => [t.standardTerm, t.aliases || []]))
/** 粘贴生成的待导入文件是否已因内容被改动而失效。
 * 两个入口（逐条填写 / 批量粘贴）共用一份指纹，比较对象必须跟着当前入口走，
 *  否则在「逐条填写」下拿空粘贴框去比，会永远判成「已失效」、把导入按钮按死。 */
const pastedStale = computed(() => !!pastedFingerprint.value
  && fingerprintOf(entryMode.value === 'rows' ? manualTerms.value : parsedPasted.value) !== pastedFingerprint.value)
/** 能否提交导入（H5：粘贴内容变了就不能再导旧文件；目标层不可写时按钮直接禁用） */
const canImport = computed(() => !!importFile.value && !pastedStale.value && canWriteTarget.value)

/** 撤回待导入文件（M10）：预览 / 体检 / 结果一并回到「未选择」态 */
const clearImportFile = () => {
  importFile.value = null
  preview.value = null
  importTerms.value = []
  lint.value = null
  result.value = null
  // 待导入内容撤掉了，挂在它上面的 AI 建议也一并收起（含上传区开关归位）
  uploadSuggestOn.value = false
  suggestions.value = []
  // 撤回后不再与粘贴框联动，否则会立刻又被判成「已失效」
  pastedFingerprint.value = ''
  uploadRef.value?.clearFiles()
}

/** 把「词条数组」交给与上传完全相同的链路（预览 / 体检 / 提交），并记指纹。
 *  粘贴与逐条填写两个入口共用这一个出口，不各写一套。
 *  预览在本地直接算：词条就是用户刚敲/刚粘进来的，再发一次解析请求既慢又没有新信息。 */
const applyTerms = (terms, silent = true) => {
  if (!terms.length) return
  const blob = new Blob([JSON.stringify(terms)], { type: 'application/json' })
  // 文件名带条数，便于和真实上传文件区分；确认框里会改写成「粘贴的 N 条」
  const file = new File([blob], `pasted-${terms.length}-terms.json`, {
    type: 'application/json'
  })
  importFile.value = file
  result.value = null
  submitError.value = ''
  lint.value = null
  uploadSuggestOn.value = false
  suggestions.value = []
  previewLoading.value = false
  preview.value = { count: terms.length, terms }
  importTerms.value = terms
  // H5：记下这一刻的内容指纹，之后内容对不上即判失效
  pastedFingerprint.value = fingerprintOf(terms)
  if (silent !== true) ElMessage.success(`已准备 ${terms.length} 条，确认无误后点下方导入`)
}

const usePastedText = (silent = false) => applyTerms(parsedPasted.value, silent)

// ---- 逐条填写----
// 粘贴框里「标准词 Tab 别名」全靠不可见的 Tab 分隔，肉眼分不清哪列是哪列，
// 粘进来空格与 Tab 混用还会串列。所以把主路径改成**两列输入框**：
// 左框只收标准词、右框只收别名，列头写死标签，格式不再靠约定。
// 多条仍可用「批量粘贴」（那是 Excel 整列复制的场景），两个方式共用下面这条出口。
const entryMode = ref('rows')
const manualRows = ref([{ std: '', alias: '' }])
const addRow = () => manualRows.value.push({ std: '', alias: '' })
const removeRow = (i) => {
  manualRows.value.splice(i, 1)
  if (!manualRows.value.length) manualRows.value.push({ std: '', alias: '' })
}
/** 行式输入 → 词条数组（空行自动忽略，别名按与词典页同一套规则拆分） */
const manualTerms = computed(() => manualRows.value
  .map((r) => {
    const std = String(r.std || '').trim()
    return { standardTerm: std, aliases: splitAliases(r.alias, std) }
  })
  .filter((t) => t.standardTerm))

/** 两个入口任一有内容即视为「手动录入了东西」（用于提示已上传文件时不被顶掉） */
const hasEntryInput = computed(() => (entryMode.value === 'rows'
  ? manualRows.value.some((r) => String(r.std || '').trim() || String(r.alias || '').trim())
  : !!pastedText.value.trim()))

/** 两个入口的内容都走同一次防抖同步：改完 700ms 自动生成预览，不用再点按钮 */
let syncTimer = null
const syncTermsNow = () => {
  const terms = entryMode.value === 'rows' ? manualTerms.value : parsedPasted.value
  if (!terms.length) {
    // 内容清空：若当前这份文件正是本地生成的，一并撤回，别留着旧内容还能导
    if (isPastedFile.value) clearImportFile()
    return
  }
  syncTimer = setTimeout(() => {
    // 已有真实上传文件时不拿输入顶掉它
    if (importFile.value && !isPastedFile.value) return
    const now = entryMode.value === 'rows' ? manualTerms.value : parsedPasted.value
    if (fingerprintOf(now) === pastedFingerprint.value) return
    applyTerms(now, true)
  }, 700)
}
watch([entryMode, pastedText, manualTerms], () => {
  if (syncTimer) clearTimeout(syncTimer)
  // 换录入方式时，把上一种方式生成的文件撤掉，避免「看着 A 填的、导的是 B」
  if (isPastedFile.value) {
    clearImportFile()
  }
  syncTermsNow()
})

// ---- AI 补词建议 ----
// 只出候选、不落库：LLM 判定不进归一链路，用户逐条确认后才生成词条。
//
// M3①：AI 不可用要**提前**说 —— 不能等用户点了按钮、等一次模型往返、
// 拿到一张全是「待判断」的空表才知道。配置接口只回「参数是否齐备」、不发起任何模型请求，代价很低。
// 三态：null = 还没问到（不问就不提示）/ true / false。
const llmAvailable = ref(null)
onMounted(async () => {
  try {
    const res = await getLlmConfig()
    llmAvailable.value = !!res.data?.available
  } catch {
    // 拿不到配置就不下结论（可能是没权限），不打扰用户
    llmAvailable.value = null
  }
})

/** 上传区的「开启 AI 建议」开关：打开即对上传文件解析出的词条跑一次建议，关闭收起结果。
 *  只借 el-switch 的外观，与「我的 LLM」里的「启用 LLM」没有状态关联。 */
const uploadSuggestOn = ref(false)
const suggestions = ref([])
const suggestLoading = ref(false)
const suggestNote = ref('')

/** 可采用的条目：动作是挂别名或新建，且标准词非空 */
const confirmable = computed(() =>
  suggestions.value.filter(
    (s) => (s.action === 'alias' || s.action === 'new') && String(s.standardTerm || '').trim()
  )
)

/**
 * AI 判「应忽略」的标准词。
 *
 * 建议只是建议，不会自动改写入集合；但不给出口时，预览里的「将写入 N 条」
 * 与建议面板里的「忽略」会一直互相矛盾。这里收集它们，由用户点按钮显式剔除。
 */
const aiIgnored = computed(() => suggestions.value
  .filter((s) => s.action === 'ignore' && String(s.standardTerm || '').trim())
  .map((s) => String(s.standardTerm).trim()))

/** 按建议剔除：重建待导入文件与预览，条数跟着一起减（不是只改界面上那个数字） */
const excludeIgnored = () => {
  const drop = new Set(aiIgnored.value)
  const kept = (importTerms.value || []).filter((t) => !drop.has(String(t.standardTerm || '').trim()))
  if (!kept.length) {
    ElMessage.warning('剔除后没有剩余词条；如需全部放弃请点「撤回」')
    return
  }
  const removed = (importTerms.value || []).length - kept.length
  applyTerms(kept, false)
  ElMessage.success(`已按建议剔除 ${removed} 条，剩余 ${kept.length} 条待导入`)
}

/**
 * 单次建议请求的词条上限，与后端 `AiQueryDTO.terms` 的 `@Size(max = 50)` 对齐。
 *
 * 超过这个数必须切批：后端在进入 Controller 前就被 Bean Validation 拦下（400），
 * 而用户看到的是「AI 建议生成失败」，完全指不到「词条太多」这个真正原因。
 * 词条数 ≤ 50 时只会有一批，请求体与单批一致。
 */
const SUGGEST_BATCH_SIZE = 50

/**
 * AI 建议的入参由**调用方显式给出**（两个手动录入方式都接了按钮）：
 *   · 上传区的「开启 AI 建议」→ 该文件解析出的词条（importTerms）
 *   · 逐条填写的「AI 建议怎么补」→ 左侧那几张标准词表（manualTerms）
 *   · 粘贴行的「AI 建议怎么补」→ 粘贴框当前的词条（parsedPasted）
 * 两条路径各有各的入口，不再靠一个「自动挑来源」的 computed 去猜 ——
 * 猜错会让用户对着上传的文件拿到一份基于粘贴框的建议。
 */
/** 向 AI 要建议；失败或不可用都不影响手动路径 */
const askSuggest = async (source) => {
  const words = (source || []).map((t) => t.standardTerm).filter(Boolean)
  if (!words.length) return
  suggestLoading.value = true
  suggestions.value = []
  try {
    // 1. 按后端上限切批、串行调用、按顺序合并（顺序影响不大，但保持稳定更好排查）
    const merged = []
    // 2. 只要有一批报告模型不可用，整份建议就按「词表候选」提示 —— 宁可保守
    let llmAvailable = true
    for (let off = 0; off < words.length; off += SUGGEST_BATCH_SIZE) {
      const reply = await runTermSuggest({
        terms: words.slice(off, off + SUGGEST_BATCH_SIZE),
        termType: type.value,
      })
      const list = reply?.termSuggestions || []
      for (const s of list) merged.push({ ...s, aliases: s.aliases || [] })
      llmAvailable = llmAvailable && !!reply?.llmAvailable
    }
    if (!merged.length) {
      ElMessage.warning('AI 没有返回建议，请稍后重试')
      return
    }
    suggestions.value = merged
    // 把「当前类型可能不对」这件事说出来：粘贴来源可能跨类，需确认
    const typeHint = type.value === 'symptom'
      ? ''
      : `当前类型是「${typeLabel(type.value)}」，请确认录入的词条属于该类，避免混类。`
    suggestNote.value = llmAvailable
      ? `AI 建议仅供参考，标「AI 生成」的条目未经权威词表校验。${typeHint}`
      : `AI 不可用，以下是词表中字面相近的候选，需人工判断。${typeHint}`
  } catch (e) {
    ElMessage.warning(e?.message || 'AI 建议生成失败')
  } finally {
    suggestLoading.value = false
  }
}

/** 上传区开关：打开就对上传文件解析出的词条跑一次建议；关闭把建议面板收起 */
const onUploadSuggestToggle = (on) => {
  if (!on) {
    suggestions.value = []
    return
  }
  askSuggest(importTerms.value)
}

/** 把确认过的建议回填到当前录入方式，并**立即生成待导入文件**（H3 / 4.3.2）：
 *  只回填粘贴框、预览还是旧的「N 条」时，屏幕上写 A、实际导入 B；
 *  所以采纳即调 applyTerms()，预览 / 待导入文件 / 导入内容三者同时同步，且省一次点击。
 *
 *  **按标准词归并**：同一个标准词常被多行命中（一行判「新建」、其余判「挂别名」），
 *  逐行输出会写出「柴胡」和「柴胡\t柴胡」两行 —— 待导入文件里同一个标准词出现两次，
 *  词表体检立刻报「需修改」。归并后一个标准词只出一行，别名合并去重。 */
const applySuggestions = () => {
  const byStd = new Map()
  for (const s of confirmable.value) {
    const std = String(s.standardTerm || '').trim()
    if (!std) continue
    if (!byStd.has(std)) byStd.set(std, new Set())
    const bag = byStd.get(std)
    // 挂别名：原文本身就是那个别名；新建：原文即标准词（等于 std 的会在下面被滤掉）
    if (s.action === 'alias') bag.add(String(s.original || '').trim())
    for (const a of s.aliases || []) bag.add(String(a || '').trim())
  }
  if (!byStd.size) return
  const terms = [...byStd].map(([standardTerm, bag]) => ({
    standardTerm,
    aliases: [...bag].filter((a) => a && a !== standardTerm)
  }))
  // 回填到**当前正在用的那个入口**：逐条填写回填两列表格，
  // 批量粘贴回填文本框；否则在逐条填写里点「采用」，改动会落在看不见的粘贴框里。
  if (entryMode.value === 'rows') {
    manualRows.value = terms.map((t) => ({
      std: t.standardTerm,
      alias: t.aliases.join('、')
    }))
  } else {
    pastedText.value = terms
      .map((t) => (t.aliases.length ? `${t.standardTerm}\t${t.aliases.join('、')}` : t.standardTerm))
      .join('\n')
  }
  // 采纳即生成待导入文件：预览 / 待导入文件 / 导入内容三者同时同步，且省一次点击
  applyTerms(terms)
  suggestions.value = []
  ElMessage.success(`已采纳 ${terms.length} 条并生成待导入文件，确认后点下方面板导入`)
}

const handleSubmit = async () => {
  if (!importFile.value) return
  // 整层替换走独立分支：确认框要在**解析之后**弹（得先知道文件里有多少条、净删几条）
  if (canDirect.value && mode.value === 'replace') return doReplace()
  const direct = canDirect.value && mode.value === 'direct'
  const where = target.value === 'base' ? '基础层（影响所有组织）' : '当前组织'
  // 粘贴导入没有真实文件名，别让确认框显示「pasted-8-terms.json」这种内部产物名
  // 条数取「待导入文件里实际有几条」，不能只看粘贴框的解析结果：
  // 逐条填写建出的文件 parsedPasted 为空，确认框会写「粘贴的 0 条」而实际导入 1 条。
  const isPasted = importFile.value.name.startsWith('pasted-')
  const willImport = importTerms.value.length || parsedPasted.value.length
  const src = isPasted ? `粘贴的 ${willImport} 条` : `「${importFile.value.name}」`
  const ok = await confirmBox(
    `将把${src}并入【${where}】的${typeLabel(type.value)}词典（同标准词合并别名，不删除已有词条），立即生效。`,
    '确认合并导入',
    { type: 'warning', confirmButtonText: '合并导入', cancelButtonText: '取消' }
  )
  if (!ok) return

  submitting.value = true
  submitError.value = ''
  try {
    const form = new FormData()
    // H1 成因二：同一处理，取原生文件（upload 组件包裹对象的 .raw）
    form.append('file', importFile.value?.raw ?? importFile.value)
    {
      const res = await importDict(form, type.value, target.value)
      result.value = {
        parsed: res.data?.imported ?? 0,
        failed: res.data?.failed ?? 0,
        failures: res.data?.failures ?? []
      }
      ElMessage.success(res.msg || '已导入并生效')
 // 导入成功但「归档版本生成失败」时，后端会回 archiveWarning（含真实原因）——
      // 但界面不显示它（全仓搜不到该字段），用户以为一切正常：后端已如实报出，价值却没到达用户。
      // 用警告消息（固定位置、可关闭、停留久一点）确保可见，而不是塞进下方可能不在视野内的结果区。
      if (res.data?.archiveWarning) {
        ElMessage.warning({ message: res.data.archiveWarning, duration: 8000, showClose: true })
      }
      // 导入完成了，但要提醒「词表变了不等于归一结果变了」——
      // structured_data 是抽取时写下的快照，不重跑解析，新词条不会生效。
      rerunHint.value = { mode: 'direct', at: new Date().toLocaleString() }
      // 上一次导入被「稍后再说」收起来的提示，这一轮重新放出来
      rerunDismissed.value = false
      uploadRef.value?.clearFiles()
      importFile.value = null
    }
    } catch (e) {
      // H2 / M6：失败留在页面里给「哪一步、怎么办」，拦截器那条通用 toast 之外再补上下文
      submitError.value = apiErrorMessage(e, '导入失败')
    } finally {
      submitting.value = false
    }
  }

  /**
 * 整层替换。
   *
   * 与「合并导入」的区别：合并不删词，替换以文件为准 —— 文件里没有的词条会被删掉。
   * 所以确认框必须在解析之后弹，把「由 X 条变为 Y 条（净删除 Z 条）」摆给用户看。
   * 写入走 POST /dictionary/terms/batch（整层覆盖 + 写前归档 + 版本对账 4091）。
   */
  const doReplace = async () => {
    submitting.value = true
    submitError.value = ''
    try {
      const form = new FormData()
      form.append('file', importFile.value?.raw ?? importFile.value)
      // 1. 只解析不落库：拿到完整词条与体检结果，替换前先看体检
      const parsed = await parseDictFile(form, type.value)
      lint.value = parsed.data?.lint ?? null
      const entries = (parsed.data?.terms ?? []).map((t) => ({
        standardTerm: t.standardTerm,
        aliases: t.aliases || []
      }))
      if (!entries.length) {
        ElMessage.warning('文件里没有解析出任何术语，整层替换至少需要 1 条')
        return
      }
      // 2. 取目标层当前条数与版本：条数用来算净删除，版本用来对账（被别人改过会 4091）
      const layer = target.value === 'base' ? 'base' : 'org'
      let serverTotal = null
      let ver = ''
      try {
        const r = await getTerms({ type: type.value, page: 1, size: 1, scope: layer })
        serverTotal = r.data?.total ?? null
        ver = r.data?.version || ''
      } catch {
        // 取不到就不硬算：确认框退化成只报本次条数，版本交由后端兜底校验
      }
      const shrink = serverTotal == null ? 0 : serverTotal - entries.length
      const where = layer === 'base' ? '基础层（影响所有组织）' : '组内词典'
      const head = serverTotal == null
        ? `将把 ${entries.length} 条词条整份写入【${where}】的${typeLabel(type.value)}词典。`
        : `【${where}】${typeLabel(type.value)}词典将由 ${serverTotal} 条变为 ${entries.length} 条`
          + (shrink > 0 ? `（净删除 ${shrink} 条）` : '') + '。'
      if (!(await confirmBox(
        head + '文件里没有的词条会被删除；替换后立即生效并生成一份归档（可在「术语词典」页回滚）。',
        '整层替换',
        { type: 'warning', confirmButtonText: '确认替换', cancelButtonText: '取消' }
      ))) {
        return
      }
      // 3. 整层覆盖写入（后端写前自动归档为正式快照）
      const res = await saveTerms({ type: type.value, layer, entries, expectedVersion: ver })
      result.value = {
        parsed: entries.length,
        failed: (parsed.data?.failures ?? []).length,
        failures: parsed.data?.failures ?? []
      }
      ElMessage.success(res.msg || `已整层替换为 ${entries.length} 条并立即生效`)
      // 词表变了 ≠ 归一结果变了：与合并导入同口径，放出重跑引导
      rerunHint.value = { mode: 'direct', at: new Date().toLocaleString() }
      rerunDismissed.value = false
      uploadRef.value?.clearFiles()
      importFile.value = null
    } catch (e) {
      submitError.value = apiErrorMessage(e, '整层替换失败')
    } finally {
      submitting.value = false
    }
  }

  // ---- 导入后的重跑引导 ----
  // 「本机个人词典」只影响这台浏览器上的个人用词，不影响小组基线，
  // 因此不需要（也不应该）在这里提示重跑；只有落到小组基线的那条路径才需要。
  const rerunNeeded = computed(() => rerunHint.value?.mode === 'direct' && !rerunDismissed.value)

  /** 「稍后再说」：收起这条提示。重跑入口在首页看板的「标准化质量」区，随时能回去重跑 */
  const dismissRerun = () => {
    rerunDismissed.value = true
  }

  const rerunAll = async () => {
    if (!(await confirmBox(
      '将对本组织全部病历重跑「归一 + 质控」。新词表要生效必须重跑：'
      + '归一结果存在病历的结构化字段里，不重跑就还是旧的。'
      + '（只跑归一，不重跑解析 —— 解析与词典无关，重跑它更慢且没有必要。）',
      '确认重跑归一与质控',
      { type: 'warning', confirmButtonText: '开始重跑', cancelButtonText: '取消' }
    ))) return
    rerunning.value = true
    try {
      // 只重跑归一（不重跑解析）：解析与词典无关，补词表只需让新词参与映射
      await submitNlpNormalizeBatch()
      await recomputeQc()
      ElMessage.success('已提交重跑任务，完成后到首页看板查看新结果')
      rerunHint.value = null
    } catch {
      // 拦截器已提示
    } finally {
      rerunning.value = false
    }
  }
  </script>

<style scoped>
/* 粘贴文本导入：没有现成文件时的第二条入口 */
/* 第二条入口的分隔线用**浅一档**的 --line-soft，步骤之间的分隔线才用 --line。
   两级线的深浅拉开，版面上一眼能分出「这是同一步里的另一条路」
   和「这是下一步」—— 两处都用 --line 时，看起来像并列的四个步骤。
   与项目既有的两级用法一致（--line 边框线 / --line-soft 更轻的分隔）。 */
.paste-block {
  margin-top: var(--sp-3);
  padding-top: var(--sp-3);
  border-top: 1px dashed var(--line-soft);
}
/* 手动录入：标题与「逐条填写 / 批量粘贴」切换同一行（左标题、右切换），
   一眼看出这是同一件事的两种填法，而不是两个独立入口 */
.entry-block { margin-top: var(--sp-3); }
.entry-head {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-bottom: var(--sp-2);
}
.entry-head .paste-t { margin-bottom: 0; }
/* 逐条填写：两列固定比例，标准词窄一点、别名宽一点；
   列头与输入框同一条网格，标签才真的对得上下面那一列 */
.rows-editor {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
.row-line {
  display: grid;
  grid-template-columns: minmax(160px, 1fr) minmax(220px, 1.5fr) 44px;
  align-items: center;
  gap: var(--sp-2);
}
.row-head {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.row-head .req { color: var(--danger); margin-left: 2px; }
.row-del { justify-self: end; color: var(--text-sub-strong); }
.row-del:hover { color: var(--danger); }
.row-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}
/* 两条入口的标题与说明：与「步骤标题 + 步骤说明」同一套层级
   （标题 15px 墨色，说明 13px 次级灰）—— 同一页里同级的文字用同一种排版 */
.paste-t {
  font-size: var(--fs-base);
  color: var(--ink);
  margin-bottom: 2px;
}
.paste-d {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  line-height: 1.7;
  margin-bottom: var(--sp-2);
}
.paste-foot {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
}
/* 上传路径的 AI 入口：与上传组件同区，别让 AI 按钮只长在下面的粘贴块里 */
.upload-foot {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
  margin-top: var(--sp-2);
}
/* 开关左侧的说明文字：与「我的 LLM」里「启用 LLM」的排布一致（文字在左、开关在右） */
.uf-label {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.paste-warn {
  font-size: var(--fs-xs);
  color: var(--danger);
}
/* 已识别条数：粘完立刻给正反馈，让用户知道不用再点按钮 */
.paste-ok {
  font-size: var(--fs-xs);
  color: var(--accent);
}
/* M3①：AI 不可用的前置提示。整行块，不挤在按钮那一行里 */
.ai-off {
  margin-top: var(--sp-2);
  padding: var(--sp-1) var(--sp-2);
  border-left: 3px solid var(--ochre);
  background: var(--ochre-surface);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  line-height: 1.6;
}

/* AI 补词建议：候选表 + 逐条确认 */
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

/* 导入后的重跑引导：说清「为什么要重跑」，否则用户会以为导入没生效而反复重传 */
.rerun-hint {
  padding: var(--sp-3) var(--sp-4);
  margin-bottom: var(--sp-3);
  border-left: 3px solid var(--ochre);
  background: var(--ochre-surface);
  border-radius: var(--radius-sm);
}
.rh-title {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--ink);
  margin-bottom: 2px;
}
.rh-desc {
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--text-sub-strong);
}
.rh-ops {
  display: flex;
  gap: var(--sp-3);
  align-items: center;
  flex-wrap: wrap;
  margin-top: var(--sp-2);
}
.rh-link {
  font-size: var(--fs-xs);
  color: var(--link);
}
/* 「稍后再说」：这一行唯一的「什么都不做」出口。靠右放、配色压到最弱 ——
   它若是个不可点的 span，夹在两个蓝色链接后面，看起来像「第三个失效的链接」。
   el-button link 自带 padding:2px 且行高比 13px 的链接高，用 height:auto 抹平，别把这一行撑高。 */
.rh-skip {
  margin-left: auto;
  height: auto;
  padding: 0 var(--sp-1);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
/* 不加这条，el-button link 悬停会变主题蓝 —— 那又变回「链接」了 */
.rh-skip:hover,
.rh-skip:focus {
  color: var(--text);
}
/* 步骤条：序号圆点 + 标题 + 说明，降低「不知道下一步做什么」的成本 */
.step {
  display: flex;
  gap: var(--sp-3);
  padding-bottom: var(--sp-4);
  margin-bottom: var(--sp-4);
  border-bottom: 1px dashed var(--line);
}
.step:last-of-type {
  border-bottom: none;
  margin-bottom: 0;
}
.step-no {
  flex: 0 0 22px;
  height: 22px;
  line-height: 22px;
  text-align: center;
  border-radius: 50%;
  background: var(--ink-mid);
  color: var(--surface);
  font-size: var(--fs-xs);
  font-weight: 600;
}
.step-body {
  flex: 1 1 auto;
  min-width: 0;
}
.step-t {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--ink);
  margin-bottom: 2px;
}
.step-d {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  line-height: 1.7;
  margin-bottom: var(--sp-2);
}
/* 确认区：与上方的「核对」内容（预览明细 / 词表体检）用一条分隔线分开，
   让「核对」与「确认导入」在版面上成为两个阶段，而不是混在一起的一长串。
   只加分隔与留白，不动任何控件尺寸。 */
.confirm-area {
  margin-top: var(--sp-4);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--line-soft);
}
.target-row {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
  margin-bottom: var(--sp-2);
}
/* 每组选择器前的固定列标签：两组 radio 都靠左对齐到同一条线，
   用户才看得出「导入方式」与「写入层」是上下两级，而不是四个并列按钮 */
.target-row .tr-key {
  flex: 0 0 auto;
  min-width: 56px;
  font-size: var(--fs-xs);
  color: var(--text-sub);
}
/* 第二级（写入层）比第一级轻一档：描边淡、字色沉，不跟「导入方式」抢同一层分量 */
.target-row--layer :deep(.el-radio-button__inner) {
  border-color: var(--line-soft);
  color: var(--text-sub-strong);
  background: transparent;
}
.target-row--layer :deep(.el-radio-button.is-active .el-radio-button__inner) {
  border-color: var(--ink-mid);
  color: var(--surface);
  background: var(--ink-mid);
}
/* 预览明细槽：与上方的「步骤说明」留一口呼吸，替代写死的行内 margin */
.prev-slot {
  margin-top: 6px;
}
.do-btn {
  margin-top: 2px;
  margin-right: var(--sp-2);
}
/* M8：预览明细表 —— 「将写入 N 条术语」与「撤回」同排，表体在 max-height 内滚 */
.prev-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  margin-bottom: var(--sp-1);
}
.prev-table {
  margin-top: var(--sp-1);
}
/* H5：粘贴内容变化后的失效提示（预览区上方与导入按钮旁两处复用同一套样式） */
.prev-stale {
  display: block;
  margin: var(--sp-1) 0;
  font-size: var(--fs-xs);
  color: var(--danger);
  line-height: 1.6;
}
/* H2：导入失败页内提示——与成功结果区共用同一块位置语义，失败不静默 */
.import-err {
  margin-top: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  border-left: 3px solid var(--danger);
  background: var(--danger-surface);
  color: var(--text);
  font-size: var(--fs-xs);
  line-height: 1.6;
}
/* V7：「格式示例」卡若独占整行 —— 1384px 宽只填 31%、右侧空 932px。
   改为与导入面板**左右并排**：示例卡收敛到 320~420px 的右列（内容正好铺满），
   导入面板占左列；顶部的重跑引导横跨两列。窄屏回退为上下堆叠。 */
.dict-import {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(320px, 420px);
  gap: 0 var(--sp-3);
 /* 日志审计那个长度不错，相似的都用它：整页撑到与其它列表页
     同一条下沿；grid 单行 auto，多出来的高度按默认 align-content 分给行，两栏一起长高。
     回到 min-height —— 高度只保证一屏，
     卡片按各自内容高，不把余量塞进任何卡片内部。 */
  min-height: calc(100vh - 130px);
  /* 等高对称：行内两栏默认 stretch，矮栏（格式示例）被拉到与左栏同高。
     写 align-items:start 会让矮栏缩回内容高，卡底与左栏之间留一条不对称空白。 */
}
/* 等高链（照 Qc.vue .grid-2 范本）：卡片纵列弹性容器、正文吃满剩余高度并自滚，
   间距交给 grid gap（PanelCard 默认 12px 下边距在此置 0，避免双重留白） */
.dict-import :deep(.panel) {
  margin-bottom: 0;
  display: flex;
  flex-direction: column;
}
.dict-import :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
 /* 三次不要用多余滑动条滚动：去掉卡内 overflow:auto ——
     卡片高度由内容决定，内容不装就用页面滚动，不再在卡里造一条细滚动条。 */
  overflow: visible;
 /* 下面留空太多：左列三步只到 831，卡片被等高拉到 951，
     底部空 120px。三步之间把余量均分（space-between），步骤间隔自然变宽，
     而不是在最后一步下面堆一块白。内容超高时本条自动失效，照旧在卡内滚动。 */
  justify-content: flex-start;
}
.dict-import > .rerun-hint {
  grid-column: 1 / -1;
}
/* 只读账号多一行提示条：行按内容排、多出来的高度落在卡片下方，
   不把余量塞进提示条与卡片之间（否则两者中间空出一条 150px 的带子）。 */
.dict-import:has(> .readonly-bar) {
  align-content: start;
}
/* 只读提示条：跨两列，语气是「告诉你规则」而不是「报错」 */
.readonly-bar {
  grid-column: 1 / -1;
  /* 网格行默认 stretch：整页 min-height 撑高后，这一行多出来的高度会全灌进本条，
     一句话的提示被拉成一块大方块。self-start 让它只占文字本身的高度，
     余量留在行与行之间。 */
  align-self: start;
  margin-bottom: var(--sp-2);
  padding: 8px 12px;
  border: 1px solid var(--warn-border, #e6d2a8);
  background: var(--warn-bg, #fdf7e7);
  color: var(--text-sub-strong);
  font-size: var(--fs-xs);
  border-radius: 4px;
  line-height: 1.6;
}
@media (max-width: 1100px) {
  .dict-import {
    grid-template-columns: 1fr;
  }
}
.import-result {
  margin-top: var(--sp-4);
  /* V1 同款：结果统计卡横排吃掉宽度，不再竖着堆成三条满宽窄卡；
     文本块（下一步说明 / 体检 / 失败行 / 出口行）整行占满。 */
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-3);
}
.import-result .stat {
  flex: 1 1 200px;
  min-width: 0;
}
.import-result > .what-next,
.import-result > .lint,
.import-result > .failures,
.import-result > .import-done-ops {
  flex: 0 0 100%;
}
/* 词表体检：问题清单。错误与警告用左侧色条区分，不用整块红黄底 ——
   整块底色会让人以为「导入失败了」，其实多数条目仍会正常导入 */
.lint {
  margin-top: var(--sp-3);
}
.lint-hd {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--ink);
  margin-bottom: var(--sp-2);
}
.lint-item {
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: var(--sp-2);
  border-left: 3px solid var(--line);
  background: var(--surface-sub);
  border-radius: 0 4px 4px 0;
}
.lint-item.error {
  border-left-color: var(--danger);
}
.lint-item.warning {
  border-left-color: var(--ochre);
}
.lint-top {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
}
.lint-msg {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--ink);
}
.lint-count {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.lint-terms {
  margin-top: 4px;
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--text);
  word-break: break-all;
}
.lint-advice {
  margin-top: 4px;
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--text-sub-strong);
}
/* 「接下来会怎样」：把结果落到下一步动作上，而不是只报数字 */
.what-next {
  margin-top: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  background: var(--ink-light);
  border-radius: var(--radius-sm);
  font-size: var(--fs-base);
}
/* 格式示例：给可照抄的表 */
/* 右栏被拉平等高后，.sample 是卡内唯一子块，flex:1 吃满；
   多余空间由末尾 JSON 代码块（.code margin-top:auto）沉底吸收，
   而不是在卡底堆一块空白。单列窄屏时高度由内容决定，auto 边距归零、无副作用 */
.sample {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
/* JSON 段（标题 + 代码块）作为整体沉底：空白只落在 Excel 段与 JSON 段之间，
   标题不再孤悬在中腹、与下方代码块脱节 */
.json-sec {
  margin-top: auto;
  display: flex;
  flex-direction: column;
}
.json-sec .sample-t {
  margin-top: var(--sp-3);
}
.sample-t {
  font-size: var(--fs-base);
  font-weight: 600;
  margin-bottom: var(--sp-2);
}
.sample-tb {
  border-collapse: collapse;
  font-size: var(--fs-xs);
}
.sample-tb th,
.sample-tb td {
  border: 1px solid var(--line);
  padding: var(--sp-1) var(--sp-3);
  text-align: left;
}
.sample-tb th {
  background: var(--surface-sub);
  font-weight: 600;
}
.code {
  margin: 0;
  padding: var(--sp-3);
  background: var(--surface-sub);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  line-height: 1.7;
  overflow-x: auto;
}
/* 导入完成后的出口行：与上方统计卡留出间距，按钮与说明同一行对齐 */
.import-done-ops {
  margin-top: var(--sp-4);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--line-soft);
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  flex-wrap: wrap;
}

/* ===== 视觉整理（ui-ux-pro-max · visual-system：编辑式规格表 + 编号栏步骤） =====
   只做观感与节奏，不改任何流程、控件尺寸语义与交互；覆盖层放最后，靠同特异性后置生效。 */

/* 1. 三步流程改「编号栏」：左侧 26px 等宽编号 + 一列细竖线把三步串起来。
      深色圆点加虚线混在一起时，扫读找不到「从哪开始」。 */
.step {
  position: relative;
  gap: var(--sp-3);
}
.step-no {
  flex: 0 0 26px;
  height: 26px;
  line-height: 24px;
  border-radius: 6px;
  background: var(--surface);
  border: 1px solid var(--line);
  color: var(--ink-mid);
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: .06em;
}
/* 1→01：两位数编号宽度一致，三步的竖线才不会随数字宽度左右偏 */
.step-no::before { content: "0"; }
/* 连接线对齐编号块中线（26px / 2 ≈ 13px），从编号下方 30px 起，到本步骤底 */
.step::after {
  content: "";
  position: absolute;
  left: 13px;
  top: 32px;
  /* 连到下一步编号上方：跨过 14px 的步骤间隙，三步读起来是一条流程线而不是三段断点 */
  bottom: calc(-1 * var(--sp-4));
  width: 1px;
  background: rgba(43, 61, 50, 0.22);
}
.step:last-of-type::after { display: none; }
.step-t {
  font-size: var(--fs-base);
  letter-spacing: -.01em;
  margin-bottom: 4px;
}
.step-d { margin-bottom: var(--sp-3); }

/* 2. 拖拽区：从 190px 的「大白框」收到内容高度，虚线只包住一行提示；上传后由文件列表接管 */
.dict-import :deep(.el-upload-dragger) {
  padding: var(--sp-4) var(--sp-3);
  background: var(--surface-sub);
  border-color: var(--line-strong, var(--line));
}
.dict-import :deep(.el-upload-dragger:hover) { border-color: var(--ink-mid); }
.upload-tip { font-size: var(--fs-base); color: var(--ink); }

/* 3. 手动录入行：列头当表头（12px + 字距），行与行之间靠 1px 线，不再靠空隙 */
.row-head {
  font-size: 11px;
  letter-spacing: .06em;
  color: var(--text-sub);
  text-transform: none;
}
.row-foot { margin-top: var(--sp-2); }

/* 4. 两栏与「日志审计」同高（.page-fill 的 130px 推算）

   前面让两栏按内容高（align-items: start）时，卡底只到 805 / 579，下面是
   一条 174px 的整片空白 —— 页面看着比审计页短一截。所以改成等高：
   两栏一起被拉到 min-height 的一屏，余量交给**有内容的两处**吸收，
   而不是在卡里堆一块白 ——
     · 左栏：三步之间由 .panel-bd 的 space-between 匀开（步骤间隔变宽）；
     · 右栏：JSON 示例的代码区吃满卡内剩余高度（max-height 放开）。
   卡内仍不设 overflow，页面不出第二条滚动条。 */
.dict-import { align-items: stretch; }
.dict-import :deep(.panel-bd) { justify-content: space-between; }
.step:last-of-type { margin-top: 0; }
.sample {
  display: flex;
  flex-direction: column;
  flex: 0 0 auto;
}
.json-sec {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  margin-top: var(--sp-3);
}
.json-sec .code {
  flex: 1 1 auto;
  min-height: 120px;
  max-height: none;
  overflow: auto;
}
/* 规格表按「编辑式」处理：表头 11px 大写分量、行高 32、只留横向 1px 线 */
.sample-tb th,
.sample-tb td { height: 32px; }
.sample-tb th {
  font-size: 11px;
  letter-spacing: .08em;
  color: var(--text-sub);
  background: var(--surface-sub);
}

/* 7. 右栏：JSON 面板吃完卡内余量（见上方第 4 条）—— 不再限高 420px，
      代码区随卡高变长，超出仍在其内部滚动，页面不额外出滚动条。
      注意层级：.json-sec 在 .sample 里面，所以两者都要放开 flex，
      否则 .sample 只按内容高（404），代码区照样缩在上半截。 */
.sample {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* 6. 编辑式细节（visual-system §三-1）：规格表标签小写字号 + 大写字距、值用正文色；
      JSON 示例按「代码块」立起来 —— 等宽字、浅底、左侧 3px 刻度线，
      上方的虚线分层一起，让右卡从上到下是「表 → 代码」两层，不是一块空白。 */
.step-t { font-size: 16px; line-height: 1.35; }
.step { border-bottom: 1px solid var(--line-soft); }
.json-sec .code {
  font-family: ui-monospace, SFMono-Regular, Consolas, "Courier New", monospace;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ink);
  background: var(--surface-sub);
  border: 1px solid var(--line-soft);
  border-left: 3px solid var(--line-strong);
  border-radius: var(--radius-sm);
  padding: var(--sp-3) var(--sp-3) var(--sp-3) var(--sp-4);
}
/* 确认区：与清洗导出页的「浅底操作带」同一套语言 —— 两页在同一族里 */
.confirm-area {
  background: var(--surface-sub);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  padding: var(--sp-3);
  margin-top: var(--sp-3);
}

/* 5. 动效：拖拽区只换描边与底色（160ms，不动尺寸）；组件切换 / 结果展开统一走
      「4px 上浮 + 淡入 200ms」（用户：批量导入的组件切换与展开没有动效）。
      覆盖 theme.css 的 swap-in 140ms —— 本页块件多、140ms 读不出来。 */
.dict-import .swap-in {
  animation: dv-prev-in 200ms var(--ease-out) both;
}
.dict-import :deep(.el-upload-dragger) {
  transition: border-color var(--t-tap) var(--ease-out),
    background-color var(--t-tap) var(--ease-out);
}
@keyframes dv-prev-in {
  from { opacity: 0; transform: translateY(4px); }
  to { opacity: 1; transform: none; }
}
.prev-head,
.prev-table { animation: dv-prev-in 200ms var(--ease-out) both; }
@media (prefers-reduced-motion: reduce) {
  .dict-import :deep(.el-upload-dragger) { transition: none; }
  .prev-head,
  .prev-table,
  .dict-import .swap-in { animation: none; }
}
/* 矮屏（≈768 高的窗口）把三步与代码块的上下节奏各收 4px：
   这套「贴页底」的拉伸只在有富余高度时成立，矮屏要先把内容压进页框 */
@media (max-height: 1000px) {
  .step { padding-bottom: var(--sp-3); margin-bottom: var(--sp-3); }
  .json-sec .code { padding: var(--sp-2) var(--sp-3); }
  .confirm-area { padding: var(--sp-2); margin-top: var(--sp-2); }
}

</style>
