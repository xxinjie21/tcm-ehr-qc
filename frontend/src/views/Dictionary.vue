<template>
  <!-- 词典管理页：按术语类型（疾病 / 证候 / 症状 / 中药 / 方剂 / 舌象 / 脉象 / 病因）查看与维护。
       页签：词典查询（组内 / 系统默认两档，组员只读）/ 归档版本（组长可回滚）。
       精简方案：提案域整体下线 —— 组员只读，组长与管理员在本页
       单条增删改（含 AI 补词建议），批量写入走侧栏「批量导入」页；原「词典维护」
       中间页已融合进本页与导入页，每次写入都会留一份归档快照。 -->
  <div class="dict-page flow-fill-tabs">
    <!-- 页头：一句话交代两个页签各自管什么，避免新用户对着名词猜。
         页签划分依据是「谁能改」：词典查询=浏览 + 单条维护；归档版本=历史与回滚。 -->
    <div class="dict-guide">
           <!-- 只写「切成单层后可增删改」会误导：能不能改跟切不切层无关、
           而跟这一层归谁管有关 —— 补上归属说明，免得组员以为切过去就能改 -->
      <span class="dg-item" title="系统默认层归管理员，组内层归本组组长"><b>词典查询</b>按归一层显示，切单层可增删改</span>
      <span class="dg-item" title="历史快照，可回滚到任一版本"><b>归档版本</b>可回滚</span>
      <!-- 归一词典层是全站唯一入口，就在这一行末尾：点开可对 8 类术语词典各选一层，
           保存进组织规则集（normalization.dictScopes），刷新后保持。
           按钮文字带当前层名，所以它同时是状态显示，页面上不再另摆一排 radio。 -->
           <!-- 术语类型筛选器：
           原为引导条下方独占一行（约 40px），把「范围」与「类型」拆成两层读。
           类型是**全局过滤**（切类型后三个页签的数据都跟着换）、不是页面导航，
           因此仍用 radio-group 而不是页签，只把这一行并回引导条内、与右侧按钮组一起靠右。 -->
      <div class="dg-types">
        <span class="dh-label">术语类型</span>
        <el-radio-group v-model="typeKey" class="mo-seg" aria-label="术语类型">
          <el-radio-button v-for="t in TYPE_OPTIONS" :key="t.value" :value="t.value">
            {{ t.label }}
          </el-radio-button>
        </el-radio-group>
      </div>
           <!-- 批量导入：是侧栏独立页面（与「词典查询 / 归档版本」同级），
           本页不再放入口，避免同一功能两个按钮。 -->
           <!-- 恢复出厂：管理员用仓库里的 dictionaries/*.json 整层覆盖系统词典。
           走接口而不是让管理员改文件 —— 覆盖前会先归档当前系统词典，否则重置完就回不去了。 -->
      <el-button v-if="userStore.isAdmin" class="dg-action" size="small" plain
        :loading="resetting" @click="resetFromFile">
        从词典文件重置
      </el-button>
      <!-- 并集视图是只读的（一行可能来自系统层也可能来自组内层，说不清删的是哪份），
           但「有写权限的人进来找不到编辑入口」是真问题：按钮只写
           「归一词典层：全部显示（系统＋组内）」，读不出「点它能解决我不能编辑」这层因果。
           只读时把文案改成直说状态的版本，点击仍走层设置弹窗。 -->
 <!-- 切术语类型有抖动：按钮文字是「归一词典层：{各类型各自的层名}」，
           层名长短不同（「仅系统默认」/「全部显示（系统＋组内）」），切类型时按钮宽 168 ↔ 128，
           整条引导行的类型筛选与右侧按钮跟着左右跳 40px。宽屏下按最长文案定宽，字变宽不变。
           窄档（≤1140）本身已挤，不设下限，避免溢出。 -->
      <el-button class="dg-action dg-scope" size="small" plain
        :title="showScopeHint ? '当前是全部显示（只读）并集视图；切到单层后可编辑（系统默认层归管理员，组内层归本组组长）' : ''"
        @click="openLayerDialog">
        {{ scopeBtnLabel }}
      </el-button>
    </div>

    <!-- 术语查询：按当前类型 + 关键字模糊匹配（标准词与别名都参与匹配） -->
    <el-tabs v-model="tab" class="dict-tabs">

    <el-tab-pane label="词典查询" name="baseline">
    <!-- 卡头并入搜索行 —— 页签已写「词典查询」，标题只补类型 -->
    <PanelCard class="q-card">
      <div class="search-row">
        <span class="q-title">词典查询（{{ typeLabel(typeKey) }}）</span>
        <!-- 只给 placeholder 的搜索框没有无障碍名称，补 aria-label
             （Chrome 的「No label associated with a form field」检查不认 placeholder） -->
        <el-input
          v-model="keyword"
          aria-label="术语查询"
          placeholder="输入术语或别名关键字，模糊匹配"
          clearable
          class="search-input"
          @keyup.enter="loadTerms()"
        />
        <el-button type="primary" circle :loading="loadingTerms" title="查 询" aria-label="查 询" @click="loadTerms()">
          <AppIcon name="search" />
        </el-button>
 <!-- 版本显示可读性不高：内容指纹末 8 位不适合当版本号印在页头
             （「版本 079f8492」）—— 一串十六进制对人没有任何信息量，也没法和「归档版本」
             页签里的 vN 对上。改成人类版本：本层最新归档的版本号 v12，与归档列表同源；
             悬停给出「第几次归档 / 什么时候 / 谁写的」，点击直接跳到归档版本。
             从未归档的层如实写「未归档」（那也确实没有可回滚的点），不再显示指纹。 -->
        <span class="tip">
          共 {{ total }} 条<el-tooltip placement="top" :content="archiveTip" :show-after="150">
            <button
              v-if="archiveInfo.no"
              type="button"
              class="ver"
              :aria-label="archiveTip"
              @click="openArchives"
            >&nbsp;· {{ archiveLayerName }} v{{ archiveInfo.no }}</button>
            <span v-else class="ver is-empty" tabindex="0" :aria-label="archiveTip">&nbsp;· 未归档</span>
          </el-tooltip>
        </span>
        <!-- 导出只在"组内"档给：导系统默认层等于把全站的初始词典带走，没必要开放 -->
        <el-button v-if="canWrite && viewScope === 'org'" size="small" plain
          :loading="exporting" @click="doExport">导出本组</el-button>
      </div>
      <!-- 高度随分页大小联动（表头 40 + 每行 40 × 当前页大小 + 余量 8）：
           固定高度的目的是「选了多少条/页就能看到多少行」——当前页整页铺开，不再有隐藏行。
           公式按 32px 估算会少算，而本表未加 size="small"（表头与行高均为 40px），
           于是 20 条/页只放得下 16 行、表格内部仍滚 160px（复测未过）。
           每页条数可调（20~200），行数多时由页面自身滚动 -->
 <!-- 去掉 v-loading 遮罩（它把表头与上一页术语一起盖住了）。
             加载中由下方 #empty 的 EmptyState 渲染骨架屏，表头保持可见 -->
      <!-- 等高链：术语表吃满卡内剩余高度（原 :max-height 随每页条数硬算，
           选少了卡底仍空一块）。height="100%"，当前页整铺开、行多时表体内滚 -->
      <div class="fill-table">
        <el-table ref="termsTable" :data="terms" border stripe height="100%">
          <!-- 空态解释「为什么空、怎么才有内容」：走下方 #empty 插槽；:empty-text 是死代码已删 -->
               <!-- 术语列与别名列比例调整。术语列只给 min-width 240、别名列不设宽度时，
               el-table 把多余宽度全给了术语列（术语 670 / 别名 230），一条标准词占半屏，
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
           <!-- 单条新增与 AI 补词建议不在这里做：
           新增词条 / AI 判「挂别名还是新建」统一走侧栏「批量导入」——
           那一页能粘贴一条、也能整份导入，AI 建议面板也在那里，不必两处各留一套。
           本页只保留围绕已有词条的「编辑 / 删除」。 -->
    </PanelCard>

    <!-- 术语库导入：Excel / CSV / JSON 覆盖入库（导入前自动备份） -->

 <!-- 提案 + 归档 -->
    <!-- 原「版本回滚」面板已移除：dictionary_backups 表废弃，回滚改为
         「基于归档版本生成提案 → 组长审核」，历史列表改为「归档版本」。 -->
    </el-tab-pane>

    <el-tab-pane label="归档版本" name="archives">
    <!-- 卡头去掉、标题并入工具行（页签已写着「归档版本」） -->
    <PanelCard class="arch-card">
      <div class="rv-row">
        <span class="arch-title">归档版本</span>
        <el-button class="rv-refresh" size="small" :loading="archivesLoading" @click="loadArchives">刷新归档</el-button>
             <!-- 归档的层不跟「归一取词层」绑死：归一取词层改的是全站归一口径，
             拿它当浏览开关等于「想看系统层历史，先改掉所有病历的归一规则」。
             这里给一个纯浏览用的层切换：管理员两层都能看、都能回滚；组长只看本组。 -->
        <el-radio-group v-if="userStore.canWriteBaseDict" v-model="archiveViewLayer"
          size="small" style="margin-right: 4px" @change="onArchiveLayerChange">
          <el-radio-button value="org">本组词典</el-radio-button>
          <el-radio-button value="base">系统默认词典</el-radio-button>
        </el-radio-group>
        <!-- 本地草稿迁移（原「词典维护」页功能，融合进本页）：dict.local.* 草稿
             只写归档快照留痕，不覆盖当前词典。没有草稿时不显示这颗按钮。 -->
        <el-button v-if="canWrite && draftCount" size="small" :loading="migrating"
          @click="migrateDrafts">迁移本地草稿（{{ draftCount }}）</el-button>
 <!-- 文字太多，要方便答辩读：这段若是一整段 5 句说明，
             答辩时要边讲边让人读，读不完。压成一句半，剩下的规则收进右侧 ⓘ：
               留下 = 每次写入留快照 / 带「当前」的就是生效版 / 回滚前先备份 / 可用 N 份
               收走 = 各层保留份数、元信息永久保留、「相对当前」的算法（列头已有同名提示） -->
        <span class="tip arch-tip">
          <el-tag size="small" :type="archiveViewLayer === 'base' ? 'info' : 'success'" effect="plain"
            style="margin-right: 6px">当前显示：{{ archiveViewLayer === 'base' ? '系统默认词典' : '本组词典' }}</el-tag>
          每次写入自动留快照，带「当前」的就是此刻生效的那一版；回滚前会先备份当前内容，切错还能切回。
 <!-- 切术语类型有抖动：这段若带 v-if="archives.length"，
               有的类型有归档、有的没有，切一下就多/少「可用快照 2/5 份。」这一截（宽 893 ↔ 787），
               后面的 ⓘ 与整行跟着跳。改为始终渲染，数字变、宽度不变。 -->
          可用快照 <b>{{ snapshotCount }}</b>/{{ MAX_SNAPSHOTS }} 份<template
            v-if="archiveFull">（已满）</template>。
          <el-tooltip placement="bottom-end">
            <template #content>
              <div class="arch-tip-pop">
                <p>正式快照保留最近 {{ MAX_SNAPSHOTS }} 份；单条编辑、草稿迁移各保留 10 份，分开计数、互不挤占。</p>
                <p>版本元信息永久保留 —— 快照被清理的版本仍列在表里，只是不能再回滚。</p>
                <p>「相对当前」= 回滚到这一版会新增 / 删除多少条，与上一版无关。</p>
              </div>
            </template>
            <span class="arch-info" tabindex="0" aria-label="归档保留规则"><AppIcon name="info" :size="13" /></span>
          </el-tooltip>
        </span>
      </div>
      <div class="fill-table">
        <el-table :data="archives" border size="small" height="100%"
          :empty-text="archivesEmptyText">
        <el-table-column label="版本" width="130">
          <template #default="{ row }">
            <span>v{{ row.versionNo }}</span>
                 <!-- 内容与该层此刻完全一致＝「现在用的就是这一版」，
                 回滚到它等于空操作。只有版本号时用户分不清哪个是当前版 -->
            <el-tag v-if="row.current" size="small" type="success" effect="dark"
              style="margin-left: 6px">当前</el-tag>
          </template>
        </el-table-column>
        <!-- 来源列（原「词典维护」页有、本页缺）：proposal_id 列在精简后承载来源标记 -->
        <el-table-column label="来源" width="110">
          <template #default="{ row }">{{ sourceLabel(row.proposalId) }}</template>
        </el-table-column>
        <el-table-column label="词条数" width="90">
          <template #default="{ row }">{{ row.termCount ?? '—' }}</template>
        </el-table-column>
        <!-- 相对当前：回滚到这一版会新增 / 删除多少条（不是和上一版比） -->
        <el-table-column width="120">
          <template #header>
            <el-tooltip content="把这一版回滚上去会新增 / 删除多少条；与上一版无关" placement="top">
              <span>相对当前</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">
            <template v-if="row.addedCount !== null && row.addedCount !== undefined">
              <span v-if="row.addedCount" class="delta-add">+{{ row.addedCount }}</span>
              <span v-if="row.removedCount" class="delta-del">−{{ row.removedCount }}</span>
              <span v-if="!row.addedCount && !row.removedCount" class="muted">与当前一致</span>
            </template>
            <span v-else class="muted">—</span>
          </template>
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
            <!-- 0 词有两种：归档时就是空（合法，可回滚成空）与被限额清理（不可回滚）。
                 后端用 archivedCount 分开后这里也分开显示，不再一律喊「已清理」 -->
            <el-tooltip v-else-if="row.termCount === 0 && row.snapshotPresent"
              content="这一版归档时词典就是空的（新建组的常态）。回滚到它会把本层清空。">
              <el-tag size="small" type="info" effect="plain">空词典</el-tag>
            </el-tooltip>
            <el-tag v-else-if="row.snapshotPresent" size="small" type="success" effect="plain">可用</el-tag>
            <el-tooltip v-else content="快照已被分组限额清理，仅保留版本元信息，无法用于回滚">
              <el-tag size="small" type="info" effect="plain">已清理</el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <!-- 回滚写的也是「这一屏对应的层」（base / org），所以按层判权限：
             管理员在不是组长的组织里看组内层归档时，不该出现回滚按钮（点了只会 403） -->
        <el-table-column v-if="canRollbackHere" label="操作" width="110" fixed="right">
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
        <b>三档口径</b>：全部显示（系统＋组内，默认）/ 仅系统默认 / 仅组内。改动会留旧版。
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
                 <!-- 这里就是「归一用哪份词典」的唯一入口，radio 直接改草稿，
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
      class="term-dialog"
      :title="editing.oldTerm ? '编辑词条' : '新增词条'"
      width="min(560px, 94vw)"
    >
      <el-form class="term-form" label-width="76px" @submit.prevent>
        <!-- 与「单条新增病历」用同一套文字自适应：v-autoheight + textarea + rows=1，
             一行起步、内容多了按 scrollHeight 撑高（Element 自带 autosize 在本项目不撑高，
             见 utils/autoheight.js 的注释）。
             标准词拦住回车：它是单个术语，换行就是脏数据；别名的换行是合法分隔符。 -->
        <el-form-item label="标准词" required>
          <el-input
            v-autoheight
            v-model="editing.standardTerm"
            type="textarea"
            :rows="1"
            maxlength="40"
            show-word-limit
            placeholder="如：消渴"
            @keydown.enter.prevent
          />
        </el-form-item>
        <el-form-item label="别名">
          <el-input
            v-autoheight
            v-model="editing.aliasText"
            type="textarea"
            :rows="1"
            placeholder="多个别名用逗号或换行分隔，如：消渴病，三消"
          />
        </el-form-item>
        <!-- 写入层提示与 label 左对齐（缩进 = label-width），做成一行轻标签：
             这行若是裸文字贴在表单最左下，既不对齐输入框，也说不清写去哪儿 -->
        <div class="term-layer">
          <span class="tl-key">写入层</span>
          <span class="tl-val">{{ writeLayerLabel }}</span>
          <span v-if="renameNote" class="tl-note">{{ renameNote }}</span>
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

/**
 * 页面：术语词典（路由 /dictionary）
 * 区域：分层切换（基础层 / 组织层）、类型页签、搜索、词条表、增删改表单、历史版本、重建索引。
 * 接口：GET/POST/PUT/DELETE /api/dictionary/terms*、POST /api/dictionary/terms/batch、
 *       GET /api/dictionary/archives、POST /api/dictionary/archives/{no}/rollback、POST /api/dictionary/reindex。
 * 流程：选层与类型 → 查询列表 → 单条编辑（返回新版本号）→ 历史版本可整层回滚。
 * 边界：写接口带整层乐观锁 expectedVersion，冲突返回 4091 时提示刷新重试；组员只读。
 */

// 词典管理页：类型切换会同时刷新「词典查询」与「归档版本」两块数据。
import { ref, reactive, computed, watch, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import EmptyState from '@/components/EmptyState.vue'
import PanelCard from '@/components/PanelCard.vue'
import {
  getTerms, listArchives, rollbackArchive, createTerm, updateTerm, deleteTerm, exportTerms,
  archiveDraft, resetBaseFromFile
} from '@/api/dictionary'
import { getQcRules, updateQcRules } from '@/api/qc'
import { listOrgs } from '@/api/org'
import { confirmBox } from '@/utils/confirm'
import { fmtDateTime } from '@/utils/format'
import { vAutoheight } from '@/utils/autoheight'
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
 * 这就是「TDZ 调序」要防的那类问题。</p>
 */
// 术语类型的显示名；键名必须与后端 type 参数一致（EntityTypes 的 key）。
// 舌象 / 脉象 / 病因都有词典，此处同步暴露入口。
// 治法已移除：NLP 无该标签，永远抽不到，词典入口一并下线。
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

// 术语词典写入分两层：
//   base（系统默认词典）→ 只认系统管理员；
//   org （组内词典）    → 只认本组组长，管理员在本组不是组长时同样不能改。
// 组员两层都只读。前端只负责不展示无效入口，真正的边界在后端。
const TYPE_OPTIONS = Object.keys(TYPE_LABELS).map((v) => ({ value: v, label: TYPE_LABELS[v] }))
const canWrite = computed(() => userStore.canWriteBaseDict || userStore.canWriteOrgDict)

/**
 * 当前视图能不能直接改词条 —— 按「这一屏要写的层」判断，不再按身份合并判断。
 *
 * <p>归一取词层把「并集」也开放给页面后，并集视图里的一行可能来自系统默认层、
 * 也可能来自组内层 —— 在这种视图上删改，删的是哪一份说不清，所以并集一律只读。
 * 要改先到「归一词典层」里把该类切成「仅组内」（本组组长）或「仅系统默认」（管理员）。</p>
 */
const canEditHere = computed(() => {
  if (viewScope.value === 'base') return userStore.canWriteBaseDict
  if (viewScope.value === 'org') return userStore.canWriteOrgDict
  return false
})

/**
 * 「归档版本」页签的回滚按钮能不能出。
 *
 * <p>回滚的目标层跟词条编辑不完全一样：并集（effective）视图下回滚写的是组内层
 * （见 doRollback 的 layer 取值），所以这里按「实际写的层」判：base 看管理员，
 * 其余一律看本组组长。</p>
 */
const canRollbackHere = computed(() =>
  archiveViewLayer.value === 'base' ? userStore.canWriteBaseDict : userStore.canWriteOrgDict)

/**
 * 层按钮的文案。
 *
 * <p>并集视图只读这件事本身是对的，但按钮只写「归一词典层：全部显示（系统＋组内）」时，
 * 用户读不出「我为什么不能编辑」和「点这个能解决」之间的因果，表现就是
 * 「有权限也找不到编辑入口」。只读且有任一层写权限时，把按钮直接写成状态＋出路；
 * 其余情况维持「归一词典层：xx」。</p>
 *
 * <p>这里刻意<b>不做</b>「点一下自动切层」：切层写的是组织规则集里的
 * normalization.dictScopes —— 那是归一取词口径，不是页面视图开关，
 * 悄悄替用户改口径会让归一结果跟着变（且需要重跑归一），副作用远超一个按钮该有的分量。</p>
 */
const showScopeHint = computed(
  () => viewScope.value === 'effective' && (userStore.canWriteBaseDict || userStore.canWriteOrgDict))
const scopeBtnLabel = computed(() =>
  (showScopeHint.value ? '全部显示（只读）' : `归一词典层：${scopeLabel.value}`))

// ===== 归一词典层（三档，持久化在组织规则集 normalization.dictScopes）=====
// 三档对应三种召回口径（不是同一份数据的三种视图）：
//   effective（默认）= 系统默认 ∪ 组内，同标准词以组内为准 —— 出厂口径
//   base            = 只用系统默认词典
//   org             = 只用本组词典
// 页面查询与后端归一**读同一份配置**：改完保存即持久（刷新不回退），
// 归一取词层立刻按新值执行，但已抽取的 structured_data 要重跑归一才更新。
const SCOPE_OPTIONS = [
  { value: 'effective', label: '全部显示（系统＋组内）' },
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
 * 规则集并持久化。radio 直接绑本地状态时，弹窗一关页面口径已经变了，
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

/**
 * 词条写入的实际层。
 *
 * <p>查看层有「全部显示（并集）」这一档，它不属于任何一个写入层 —— 在并集视图里做增删改，
 * 落的是组织层（系统默认层只有管理员在「仅系统默认」档下才可写）。
 * 弹窗里的「写入层」提示必须和 createTerm / updateTerm / deleteTerm 传的 layer
 * <b>同源</b>，否则会出现「界面写着系统默认词典、实际写进组内」的自相矛盾。</p>
 */
const writeLayer = computed(() => (viewScope.value === 'base' ? 'base' : 'org'))
/** 写入层的中文名（弹窗底部提示用） */
const writeLayerLabel = computed(() => (writeLayer.value === 'base' ? '系统默认词典' : '组内词典'))

/**
 * 系统层改动的影响面。
 *
 * <p>基础层是所有组织共用的一份（{@code org_id=''}），管理员一次编辑会立刻改变
 * 所有「系统默认 / 全部显示」口径组织的归一结果。页面只说「写入层 系统默认词典」时，
 * 读不出这是全平台动作，所以在写前确认里把组织数点出来。</p>
 */
const orgCount = ref(0)
const loadOrgCount = async () => {
  if (!userStore.isAdmin || orgCount.value) return
  try {
    const res = await listOrgs('active')
    orgCount.value = (res.data || []).length
  } catch {
    // 拿不到就退回不带数字的文案，不阻断写入
  }
}
const baseImpactNote = computed(() => (orgCount.value
  ? `\n注意：系统默认词典由全部 ${orgCount.value} 个启用中的组织共用，改完立即对所有组织生效；`
  : '\n注意：系统默认词典由所有组织共用，改完立即对所有组织生效；')
  + '已抽取的病历不会自动重归一，需要重跑抽取/质控才会按新词更新。')
/** 改名的额外说明：只有真的改了标准词才提示「先删后写」 */
const renameNote = computed(
  () =>
    editing.oldTerm && editing.oldTerm !== editing.standardTerm.trim()
      ? '改名会先删掉索引里的旧词条再写新词条'
      : ''
)

// 词典类型 → 界面文案；键名与后端 type 参数一致（disease / pattern / symptom / herb / formula）

// ===== 布局：与其它页一致，不做整页缩放（表格内部滚动）=====
/** 当前术语类型（页头 radio-group 的值，全局过滤）
 *  默认跟随来源 query.type（批量导入页返回时带上），缺失或非法回落列表首项。 */
const route = useRoute()
const qType = String(route.query.type || '')
const typeKey = ref(TYPE_OPTIONS.some((t) => t.value === qType) ? qType : TYPE_OPTIONS[0].value)
/** 当前任务页签：baseline 词典查询（只读并集视图，切换单层后才有编辑入口）/ archives 归档版本
 *  （界面只有这两个页签；原「提案审核」页签与对应接口均已下线，后端也没有实现，见第十五节）
 * （侧栏改文件树）：这两个页签收到左侧树下面（/dictionary?tab=baseline|archives），
 *  URL 是唯一真源，页内页签栏不再画。 */
const tab = ref('baseline')
const DICT_TABS = ['baseline', 'archives']
const tabOfDict = (v) => (DICT_TABS.includes(v) ? v : 'baseline')
tab.value = tabOfDict(route.query.tab)
watch(() => route.query.tab, (v) => {
  const t = tabOfDict(v)
  if (tab.value !== t) tab.value = t
})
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
/**
 * 刚保存完取词层，正在重查列表 —— 这一趟不要执行「组内为空自动落到系统默认」。
 * 用户刚刚明确选了「仅组内」，紧接着被自动改回「仅系统默认」，看起来就像「保存没生效」。
 */
let suppressScopeFallback = false

// ===== 单条维护 + 版本对账=====
/** 当前层的内容版本；写接口必须带它，过期后端回 4091 */
const termVersion = ref('')
/**
 * 页头「版本 vN」用的归档信息。
 *
 * <p>为什么不显示 termVersion：它是 SHA-256 内容指纹，末 8 位（曾作「版本 079f8492」）
 * 既不可读，也和归档版本号不是一套编号 —— 用户看到 v2 才知道「这是第 2 版、能回滚到 v2」。
 * 两者都来自同一次 /dictionary/terms 响应，这里只留归档那几项。</p>
 */
const archiveInfo = ref({ no: null, at: '', by: '', layer: '' })
/** 版本号前面的层名：页头只写 v2 会被问「哪个层的 v2」—— 归档页签本来就是分层列表 */
const archiveLayerName = computed(() => (archiveInfo.value.layer === 'base' ? '系统词典' : '本组词典'))
const archiveTip = computed(() => {
  const a = archiveInfo.value
  if (a.no) {
    const when = a.at ? ` · ${fmtDateTime(a.at, 'minute')}` : ''
    const who = a.by ? ` 由 ${a.by} 写入` : ''
    return `${archiveLayerName.value}第 ${a.no} 次归档${when}${who}；点击查看这一层的全部归档版本`
  }
  // 空层（或从未走过归档入口的类型）如实说明：没有归档 = 没有可回滚的点
  return '本层还没有归档版本：导入、编辑或回滚一次就会生成 v1；没有归档＝没有可回滚的点'
})
/** 页头版本号点进「归档版本」页签（页签状态由 URL 唯一驱动） */
const router = useRouter()
const openArchives = () => {
  // 先把这个版本所在的层对齐到归档页签的浏览层，否则点进去看到的是另一层的列表
  if (archiveInfo.value.layer && archiveViewLayer.value !== archiveInfo.value.layer) {
    archiveViewLayer.value = archiveInfo.value.layer
    archiveLayerPinned.value = true
    loadArchives()
  }
  router.push({ path: '/dictionary', query: { ...route.query, tab: 'archives' } })
}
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

// ---- 本地草稿迁移（原「词典维护」页功能，融合进本页归档页签）----
// 个人词典曾存在 localStorage（dict.local.{org}.{type}），精简后不参与归一；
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
  if (pid === 'FILE-RESET') return '文件重置前'
  return '历史提案'
}

const submitTerm = async () => {
  const std = editing.standardTerm.trim()
  if (!std) {
    ElMessage.warning('标准词不能为空')
    return
  }
  // 系统层是全平台共用的一份：写前必须让管理员看见影响面（组内层不打扰）
  if (writeLayer.value === 'base') {
    const verb = editing.oldTerm ? '保存修改' : '新增'
    const ok = await confirmBox(
      `${verb}「${std}」到「系统默认词典」？${baseImpactNote.value}`
      + (renameNote.value ? `\n${renameNote.value}` : '')
      + '\n该改动会留一份归档快照，可在「归档版本 → 系统默认词典」回滚。',
      '修改系统词典', { type: 'warning' }
    )
    if (!ok) return
  }
  saving.value = true
  try {
    const payload = {
      type: typeKey.value,
      layer: writeLayer.value,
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
    // 2. 词写进去了但归档没留成：必须说出来，否则用户以为「以后能回滚」而实际没有历史
    if (res.data?.archiveWarning) {
      ElMessage.warning(res.data.archiveWarning)
    }
    loadTerms(false)
    // 3. 归档列表跟着刷新：后端每次都留了快照，不重拉列表时
    //    用户切到「归档版本」看到的还是旧表，会误以为「改了词典却没有产生归档」
    loadArchives()
  } catch {
    // 拦截器已提示（含 4091 冲突文案、4092/4093 冲突原因）
  } finally {
    saving.value = false
  }
}

const removeTerm = async (row) => {
  const base = writeLayer.value === 'base'
  if (!(await confirmBox(
    `删除「${row.standardTerm}」及其 ${(row.aliases || []).length} 个别名？删除后归一不再命中该词，可通过归档版本回滚。`
    + (base ? baseImpactNote.value : ''),
    base ? '删除系统词典词条' : '删除词条', { type: 'warning' }
  ))) {
    return
  }
  try {
    const res = await deleteTerm(row.standardTerm, {
      type: typeKey.value,
      layer: writeLayer.value,
      expectedVersion: termVersion.value
    })
    termVersion.value = res.data?.version || termVersion.value
    if (res.data?.archiveWarning) {
      ElMessage.warning(res.data.archiveWarning)
    }
    ElMessage.success('已删除')
    loadTerms(false)
    // 删除同样会留归档，列表一并刷新（理由见 submitTerm）
    loadArchives()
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

const termsTable = ref(null)
let fadeTimer = 0
/**
 * 表格数据换代时 180ms 淡入一次（样式见 motion.css .mo-fade-in）。
 * 起因：点「术语类型」是一整页词条瞬间换掉，同一块区域里 20 行内容硬切，
 * 眼睛会读成「表格抖了一下」。淡入只动 opacity，不动高度与列宽。
 */
const fadeTermsIn = () => {
  const el = termsTable.value?.$el
  if (!el) return
  el.classList.remove('mo-fade-in')
  void el.offsetWidth // 强制回流，否则同名动画不会重播
  el.classList.add('mo-fade-in')
  clearTimeout(fadeTimer)
  fadeTimer = setTimeout(() => el.classList.remove('mo-fade-in'), 240)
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
    // 4b. 页头版本：同一次响应带回的「本层最新归档」（没归档过就是 null → 显示未归档）。
    //     与 termVersion 相互独立：前者给人看（vN + 时间），后者是写接口的并发令牌。
    archiveInfo.value = {
      no: res.data.archiveVersionNo ?? null,
      at: res.data.archiveMergeTime || '',
      by: res.data.archiveMergeUser || '',
      layer: res.data.archiveLayer || ''
    }
    // 4c. 让归档页签的浏览层跟页头版本对齐（理由见 archiveLayerPinned）。
    //     只在「全部显示」下做：单层视图本来就等于页头那一层，不需要猜。
    const wantLayer = archiveInfo.value.layer
    if (viewScope.value === 'effective' && !archiveLayerPinned.value && wantLayer
        && archiveViewLayer.value !== wantLayer) {
      archiveViewLayer.value = wantLayer
      loadArchives()
    }
    // 5. 组内这一层空着就自动落到系统默认：一进来看到空表格，用户会以为"词典没数据"，
    //    而系统默认层其实有几千条。每个类型只回落一次，组长切回组内新增时不再被弹走。
    if (viewScope.value === 'org' && total.value === 0 && !keyword.value
        && !autoFellBack[typeKey.value] && !suppressScopeFallback) {
      autoFellBack[typeKey.value] = true
      scopeByType[typeKey.value] = 'base'
      ElMessage.info('本组还没有该类词条，已先显示系统默认（补词请到侧栏「批量导入」）')
    }
  } catch {
    // 只有 try/finally 时，接口挂了列表还停在上一次的结果，用户会把旧数据当最新
    // 失败置失败态并清空列表，避免旧结果被当成最新
    termsFailed.value = true
    terms.value = []
    total.value = 0
  } finally {
    loadingTerms.value = false
    // 6. 数据换代时淡入一次：切术语类型是一整页换内容，硬切看着像「表格抖了一下」
    fadeTermsIn()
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
      ? '组内词典为空：在侧栏「批量导入」新增词条（可粘贴一条，也可整份导入）'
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
// 归档列表也得跟着换：两层的快照是分开存的，不换就会出现「系统默认层里列着组内版本」
watch(viewScope, () => {
  keyword.value = ''
  loadTerms()
  loadArchives()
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
    // 2. 落库成功才改页面状态：否则会出现"页面已变、后端没存"的假象。
    //    以**后端回读**为准（不是把草稿直接抄进来）：万一后端对档位做了归一/拒绝，
    //    页面按钮要和真正生效的口径一致，否则又是「按钮说一套、库里另一套」。
    let savedScopes = null
    try {
      const back = await getQcRules()
      savedScopes = (back.data?.rules || back.data || {}).normalization?.dictScopes || null
    } catch {
      // 回读失败就退回草稿：写入已经成功，界面不该停在旧档
    }
    for (const k of Object.keys(scopeDraft)) {
      const v = savedScopes ? savedScopes[k] : scopeDraft[k]
      scopeByType[k] = (v === 'base' || v === 'org') ? v : 'effective'
    }
    layerDialog.value = false
    ElMessage.success('已保存：归一按新口径取词（已抽取的病历需重跑归一才更新）')
    // 3. 当前类型口径变了，重查一次列表（并按住「组内为空自动回落」，别把刚选的档位改掉）
    keyword.value = ''
    suppressScopeFallback = true
    try {
      await loadTerms()
    } finally {
      suppressScopeFallback = false
    }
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
/**
 * 归档列表看哪一层。
 *
 * <p>层不能跟着「归一取词层」算：只有把该类型的归一口径切成「仅系统默认」，
 * 归档页签才会去列基础层快照 —— 想看一眼系统词典的历史，得先改掉全站归一规则，
 * 管理员因此找不到「回滚系统词典」的入口。所以归档页签自带 org/base 切换：
 * 管理员两层都能看、都能回滚；组长没有基础层写权限，只看本组。</p>
 */
const archiveViewLayer = ref('org')
/**
 * 用户手动切过浏览层没有。
 *
 * <p>「全部显示」口径下，本组层为空时页面内容整份来自系统层，页头版本也就指向系统层；
 * 归档页签却默认停在「本组词典」，于是两边看着像两个版本（页头 v2、归档列表 v3）。
 * 规则：没手动切过 → 浏览层跟着页头版本的层走；手动切过 → 尊重用户，不自动改。</p>
 */
const archiveLayerPinned = ref(false)
const archiveLayer = computed(() => archiveViewLayer.value)
const onArchiveLayerChange = () => {
  archiveLayerPinned.value = true
  loadArchives()
}

/**
 * 空态必须回答「为什么空、怎么才有内容」——只写一句「基线第一次变更后会自动生成」
 * 等于让人自己猜，而版本号是按层+类型各自递增的，很多层天然就是空的。
 */
const archivesEmptyText = computed(() => {
  const who = archiveLayer.value === 'base' ? '系统默认词典' : '本组词典'
  return `「${typeLabel(typeKey.value)}」的${who}还没有归档版本：`
    + '每次导入合并、单条编辑或回滚都会在本层自动留一份（版本号按「层 + 类型」各自递增）'
})
const loadArchives = async () => {
  archivesLoading.value = true
  try {
    const res = await listArchives({ type: typeKey.value, layer: archiveLayer.value })
    archives.value = res.data || []
  } catch {
    archives.value = []
  } finally {
    archivesLoading.value = false
  }
}

/** 回滚：直接把该快照覆盖回它自己的层（回滚前的状态会先自动归档一份） */
const doRollback = async (row) => {
  // 层跟着「这一条快照属于谁」走，不再按当前视图猜：并集视图下也可能列着基础层之外的混列，
  // 猜错就是拿 A 层的版本号去 B 层找，后端只能回 4001
  const layer = row.layer || archiveLayer.value
  const layerName = layer === 'base' ? '系统默认词典' : '本组词典'
  // 空词典版本要额外说一句：回滚它等于把这一层清空，不是「恢复成有词的某一版」
  const empty = row.snapshotPresent && row.termCount === 0
  // 内容与此刻一致的版本，回滚是空操作 —— 先说清楚，免得以为「点了没反应」
  const same = row.current
  const delta = (row.addedCount === null || row.addedCount === undefined)
    ? ''
    : (row.addedCount || row.removedCount
      ? `\n相对当前：回滚会新增 ${row.addedCount} 条${row.removedCount ? `、删除 ${row.removedCount} 条` : ''}。`
      : '')
  if (!(await confirmBox(
    `把「${typeLabel(typeKey.value)}」（${layerName}）直接回滚到归档 v${row.versionNo}？`
    + (same
      ? '\n这一版与当前内容完全一致，回滚等于空操作。'
      : empty
        ? '注意：这一版归档时就是空词典，回滚会清空本层全部词条。'
        : '回滚前会先把当前内容自动归档一份，之后仍可切回来。')
    + (layer === 'base' ? baseImpactNote.value : '')
    + delta,
    '版本回滚', { type: 'warning' }))) {
    return
  }
  try {
    const res = await rollbackArchive(row.versionNo, {
      type: typeKey.value,
      layer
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

/**
 * 从词典文件重置系统词典（仅管理员）。
 *
 * <p>这是「换整套词表 / 恢复出厂」的正规入口：覆盖前由后端先把当前系统词典归档一份，
 * 所以点错了还能在归档版本里回滚。直接改仓库里的 JSON 没有这层保护，也会被库内内容挡住。</p>
 */
const resetting = ref(false)
const resetFromFile = async () => {
  const label = typeLabel(typeKey.value)
  if (!(await confirmBox(
    `用词典文件重置「${label}」的系统默认词典？\n`
    + '重置前会自动把当前系统词典归档一份（可在「归档版本」里回滚）。'
    + baseImpactNote.value,
    '从词典文件重置', { type: 'warning' }
  ))) {
    return
  }
  resetting.value = true
  try {
    const res = await resetBaseFromFile({ type: typeKey.value })
    const row = (res.data?.reset || [])[0]
    if (row) {
      ElMessage.success(`已重置「${label}」：${row.before} → ${row.after} 条，重置前已归档 v${row.archiveVersion}`)
      // 重置的是基础层，把归档页签也切到基础层，能直接看到这份新快照
      archiveViewLayer.value = 'base'
    } else {
      ElMessage.warning((res.data?.skipped || [])[0]?.reason || '词典文件为空，未做改动')
    }
    loadTerms()
    loadArchives()
  } catch {
    // 拦截器已提示
  } finally {
    resetting.value = false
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
  // 归档页签的初始层：跟着归一口径走一次（之后由页签里的切换器独立控制）
  archiveViewLayer.value = viewScope.value === 'base' ? 'base' : 'org'
  // 系统层写入的确认框要报「影响几个组织」，管理员进页面时取一次
  loadOrgCount()
  loadArchives()
  loadTerms()
})
</script>

<style scoped>
/* ===== 单条词条弹窗（编辑 / 新增）=====
   写入层提示与输入框左缘对齐（缩进 = el-form 的 label-width 76px），
   做成「写入层 组内词典」一枚轻标签，替代贴在最左下的裸文字。 */
.term-layer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin: 2px 0 0 76px;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  line-height: 1.6;
}
.term-layer .tl-key {
  color: var(--text-sub);
}
.term-layer .tl-val {
  padding: 1px 8px;
  border: 1px solid var(--line-soft);
  border-radius: 999px;
  background: var(--surface-soft, #f6f4ef);
  color: var(--ink-mid);
  font-weight: 600;
}
.term-layer .tl-note {
  color: var(--text-sub);
}
/* 标准词的字数计数：EP 默认贴在输入区右下角，与正文字号同档太抢眼，收小一号、
   压低对比；**保留 EP 的白底**，否则长词的最后一行会被数字压住 */
.term-form :deep(.el-input__count) {
  font-size: 11px;
  color: var(--text-sub);
}
/* 单行输入（改名前是 input）右侧给计数让位；textarea 由 EP 自己留了底部余量，不参与 */
.term-form :deep(.el-input__wrapper) {
  padding-right: 56px;
}

/* ===== 等高链（照 Qc.vue .grid-2 写法）=====
   页头引导条/类型行/tab 头固定高度，剩下的垂直高度交给当前激活页签的卡片：
   dict-page → dict-tabs → el-tabs__content → 激活 tab-pane → PanelCard(纵列弹性)
   → panel-bd(纵列弹性) → .fill-table(flex:1) → el-table height="100%"。
   链上任一环高度不定，百分比就退化为 auto、表格缩回内容高、卡底又空一块。 */
.dict-page {
 /* 与全站 page-fill / flow-fill 统一到 130px（旧 186 是过期常数，
     会让卡底比日志审计等页高出一截） */
  height: calc(100vh - 130px);
  display: flex;
  flex-direction: column;
}
.dict-tabs {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  /* 4px 默认下边距会让面板底比其它页高 4px，这里抹平 */
  margin-bottom: 0;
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
/* 术语词典下的页面切换动效没有了：解法上移到 theme.css 的
   .el-tabs__content > .el-tab-pane（纯淡入 → 8px 上浮 + 淡入），全站页签共用一条，
   本页不再单独覆盖 —— 两处各写一层会叠成 400ms 双淡入。 */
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
/* 切换术语类型时有抖动——只定宽四处时，抖的是表体本身，两条：
   ① Element Plus 的 el-tag 内层挂着 <Transition name="el-zoom-in-center" appear>，
      每颗标签挂载都从 scaleX(0) 涨到 1（300ms，transform 矩阵 0.017 → 1）。
      切类型时 20 行的别名标签全部重挂，整列一起「缩进去再长出来」；表格本身已有
      180ms 整块淡入，这层逐颗缩放是同一件事做两遍，直接关掉 —— 数据换到位就是到位。
   ② 带标签的行比纯文字行高 0.7px（标签行盒 21.5 vs 文字 20），切类型时行高参差，
      表体总高 700 ↔ 673，下面的行整片上下挪。行高统一按 34px（内容更高的行照旧撑开）。 */
.q-card :deep(.el-zoom-in-center-enter-active),
.q-card :deep(.el-zoom-in-center-leave-active) {
  transition: none !important;
}
/* ⚠️ EP 的缩放态写在 enter-from 与 **leave-active** 上（不是 leave-to）：
   `.el-zoom-in-center-enter-from, .el-zoom-in-center-leave-active { opacity:0; transform:scaleX(0) }`，
   少盖 leave-active 的话旧标签仍会在被移除前缩成 0 宽闪一帧 */
.q-card :deep(.el-zoom-in-center-enter-from),
.q-card :deep(.el-zoom-in-center-leave-active),
.q-card :deep(.el-zoom-in-center-leave-to) {
  transform: none !important;
  opacity: 1 !important;
}
.q-card :deep(.el-table__body td.el-table__cell) {
  height: 34px;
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

/* 类型 tab：激活态与下划线改用主题墨色，替换 Element Plus 默认蓝。
   「词典查询 / 归档版本」两个页签标题已收到左侧树下面，
   页内页签栏不再画 —— 省 40px，也避免同一件事两个入口。 */
.dict-tabs {
  /* 页签栏已隐藏，这条 4px 只会让卡底比其它页高 4px（21 vs 17），整页撑满后归零 */
  margin-bottom: 0;
}
.dict-tabs :deep(.el-tabs__header) {
  display: none;
}
.dict-tabs :deep(.el-tabs__item.is-active) {
  color: var(--ink);
}
.dict-tabs :deep(.el-tabs__active-bar) {
  background-color: var(--ink-mid);
}
/* 查询行：单行水平排布，窄屏自动换行（修：原 `.search-row,` 后面直接跟了
   注释与 `.dl-up`，逗号把两者并成了一条规则 —— .search-row 实际只拿到一个颜色，
   布局全靠默认，输入框还写死 320px。这里补回真正的布局与弹性宽度。 */
.search-row {
  display: flex;
  gap: var(--sp-3);
  align-items: center;
  flex-wrap: wrap;
}
/* 卡头去掉后，标题并入搜索行首（页签已写「词典查询」，这里只补类型） */
.q-title {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--ink);
  white-space: nowrap;
}
.search-row .search-input {
  flex: 1 1 320px;
  min-width: 200px;
  max-width: 460px;
}
/* 页头版本号：从「一串指纹」改成可点的 vN。
   按钮形态只为可点 + 可聚焦，视觉上仍是行内文字：无边框、无底色、继承字号，
   悬停才出现下划线（不用渐变，也不抢「共 N 条」那半句的分量） */
.tip .ver {
  border: 0;
  background: none;
  padding: 0;
  font: inherit;
  color: var(--text-sub-strong);
  cursor: pointer;
  text-underline-offset: 3px;
}
.tip .ver:hover,
.tip .ver:focus-visible {
  color: var(--ink);
  text-decoration: underline;
}
.tip .ver.is-empty { cursor: help; }
.tip .ver.is-empty:hover { color: var(--text-sub-strong); text-decoration: none; }
/* 归档页签的说明行：一行读完；细则收进右侧 ⓘ 的悬停气泡 */
.arch-tip { line-height: 1.6; }
/* （切术语类型有抖动）：不同类型的归档层不同，标签在「系统默认词典」(131px)
   与「本组词典」(94px) 之间切换，整行说明跟着左右挪 37px。按长的那个定宽，字变宽不变。 */
.arch-tip .el-tag { min-width: 132px; justify-content: center; }
.arch-info {
  display: inline-flex;
  align-items: center;
  margin-left: 4px;
  vertical-align: -1px;
  color: var(--text-sub-strong);
  cursor: help;
}
.arch-info:hover { color: var(--ink); }
.arch-tip-pop { max-width: 360px; line-height: 1.6; }
.arch-tip-pop p { margin: 0 0 4px; }
.arch-tip-pop p:last-child { margin-bottom: 0; }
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
/* 折叠三角改矢量：content:'▸' 这类字体字形粗细与基线随字体漂，
   在 13px 辅助字号下还会糊。改成内联 SVG（描边色走主色 #3d5a4c），尺寸 10px 内联对齐。 */
.fmt-detail summary::before {
  content: '';
  display: inline-block;
  width: 10px;
  height: 10px;
  margin-right: 5px;
  vertical-align: -1px;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='%233d5a4c' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='m9 5.5 6.5 6.5-6.5 6.5'/%3E%3C/svg%3E");
  background-repeat: no-repeat;
  background-size: 100% 100%;
}
.fmt-detail[open] summary::before {
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='%233d5a4c' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='m5.5 9 6.5 6.5 6.5-6.5'/%3E%3C/svg%3E");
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

/* 个人词典 / 提案 / 归档 ===== */
.rv-row {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
}
/* （切术语类型有抖动）：刷新按钮在 :loading 时会多出一颗转圈图标，
   宽 76 → 93，把右边的层切换和整行说明推过去 17px、加载完再弹回。
   按加载态定宽，转圈时不再撑开。 */
.rv-refresh { min-width: 93px; }
/* 刷新归档「有抖动」：外宽定住后，抖的是按钮里的字 ——
   转圈图标是文字流里的兄弟节点，出现就把「刷新归档」推右 8.5px
   （文字 x 324.93 → 333.43），接口回来再弹回原位，30ms 内闪一下。
   把转圈提出来绝对定位，塞进左侧 20px 的空隙里，两个字状态文字都居中不动。 */
.rv-refresh { position: relative; }
.rv-refresh :deep(.el-icon.is-loading) {
  position: absolute;
  left: 5px;
  top: 50%;
  margin: -6px 0 0;
  font-size: 12px;
  /* 不能再写 translateY(-50%)：EP 的转圈就是 transform: rotate() 动画，
     会把位移整条覆盖掉，图标于是贴着 top:50% 往下掉半个字高（中心 181.97 vs 176.48），
     这里用 margin-top 把它提回按钮中线。 */
}
/* EP 自带 `.el-button [class*=el-icon] + span { margin-left: 6px }` —— 转圈虽然脱流了，
   这条外边距还在，文字会被推右 2px（324.93 → 326.93），一并清掉 */
.rv-refresh :deep(.el-icon.is-loading) + span { margin-left: 0; }
/* 归档卡标题：卡头去掉后并入工具行首 */
.arch-title {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--ink);
  margin-right: var(--sp-1);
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
/* 归档列表「比上一版」列 */
.delta-add {
  color: var(--ok-text, #3f7a4f);
  font-weight: 600;
}
.delta-del {
  color: var(--danger-text, #b03a2e);
  font-weight: 600;
  margin-left: var(--sp-1);
}
.muted {
  color: var(--text-sub);
}
.rv-pager {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
 /* 与 .el-pagination 同口径，表格到分页统一留 --sp-3 */
  margin-top: var(--sp-3);
}
/* 单条新增与 AI 补词建议已移到「批量导入」页，本页不再需要 .rv-add / .ai-suggest 样式 */

/* ===== 页头：术语类型筛选器 ===== */
/* 一句话交代四个页签管什么：对���名词页签，新用户只能靠猜 */
.dict-guide {
  display: flex;
  flex-wrap: nowrap;
  gap: var(--sp-2) var(--sp-3);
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
/* 一行放不下时宁可让说明文字收窄，也不把按钮折到第二行。
   批 5：只给 min-width: 0 不够，flex-basis 还是 auto，
   收的是「可收缩的富余」而不是文本本身；补 flex: 1 1 auto 才真的会窄。
   max-width: max-content 是给宽屏用的：有余量时不把说明撑开（撑开会把右侧按钮组顶左）。 */
.dict-guide > .dg-item {
  flex: 1 1 auto;
  max-width: max-content;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 类型筛选与按钮不参与收缩：按钮文案不许截断 */
.dict-guide > .dg-types,
.dict-guide > .dg-action,
button.el-button--small.dg-action {
  flex: 0 0 auto;
}
/* 词典范围按钮：推到引导条行末，与引导项同一行；窄屏换行时也自成一个块 */
.dg-action {
  margin-left: auto;
  align-self: center;
}
/* 层名长短随类型变，按最长文案（「全部显示（系统＋组内）」168px）定宽，
   切类型时按钮不再伸缩，右侧整簇不跟着左右跳。窄档不设下限，见模板注释。 */
@media (min-width: 1141px) {
  .dg-scope { min-width: 168px; }
}
/* ===== 词典范围：页面上只有一颗按钮（就在页头引导条那一行） ===== */
/* 术语类型：已并入引导条同一行，margin-left:auto 与右侧两颗按钮一起靠右；
   前者吃掉全部剩余空间，后面 .dg-action 的 auto 便不再产生空隙。
   窄屏 wrap 时它自成一个块，仍按行内顺序排。 */
.dg-types {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-left: auto;
}
/* 1024 档引导条只有 760 宽，类型筛选 + 三颗按钮的固定部分要 855，
   说明项即使收到 0 仍溢出 51px。这里只在窄档收类型筛选的内边距（字号不动、不折行、
   按钮文案不截），8 颗 × 各收 6px 共让出 96px。1536/1280 不进这段，观感不变。 */
@media (max-width: 1140px) {
  .dict-guide .mo-seg :deep(.el-radio-button__inner) {
    padding-left: 5px;
    padding-right: 5px;
  }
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
