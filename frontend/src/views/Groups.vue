<template>
  <div class="page-fill">
    <!-- 卡头去掉 —— 面包屑已写「组织管理」，标题重复占一行高度 -->
    <PanelCard>
 <!-- 组织列表（仅管理员）：组织由用户自助创建、无审核，
           管理员只做治理 —— 停用 / 恢复 / 归档 / 改派所有者 -->
 <!-- 去掉 v-loading 遮罩（它把表头与上一批组织一起盖住了）。
           加载中由 #empty 的 EmptyState 渲染骨架屏，表头保持可见 -->
      <div class="fill-table">
      <el-table :data="orgs" border stripe height="100%">
        <el-table-column prop="code" label="组织编码" width="130" />
        <el-table-column prop="name" label="组织名称" min-width="140" />
        <el-table-column label="所有者" width="120">
          <template #default="{ row }">{{ row.ownerName || '—' }}</template>
        </el-table-column>
        <el-table-column prop="memberCount" label="成员数" width="80" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.status === 'stopped' ? 'danger' : row.status === 'archived' ? 'info' : 'success'"
              effect="plain"
            >{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <!-- 复用共享空态组件：区分「接口失败」与「确实还没有组织」。
             这个表没有 #empty 插槽时，失败时显示 Element 默认的「暂无数据」，
             管理员会以为系统里真的一个组织都没有。 -->
        <template #empty>
          <EmptyState :failed="listFailed" :loading="loading"
                      text="还没有任何组织" @retry="load" />
        </template>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="250">
          <template #default="{ row }">
            <el-button v-if="row.status === 'active'" link type="warning" size="small" @click="doStop(row)">停用</el-button>
            <el-button v-else-if="row.status === 'stopped'" link type="primary" size="small" @click="doActivate(row)">恢复</el-button>
            <!-- 归档：除所有者外还有成员时点不动（否则那些人会「查不到 active 组织」）。
                 只剩所有者本人时允许，归档会把他从组织移出、释放一个建组额度 -->
            <el-tooltip v-if="row.status !== 'archived'"
              :disabled="(row.memberCount ?? 0) <= 1"
              content="还有成员：先移出或转让，才能归档" placement="top">
              <span>
                <el-button
                  link
                  type="info"
                  size="small"
                  :disabled="(row.memberCount ?? 0) > 1"
                  @click="archiveRow = row; archiveVisible = true"
                >归档</el-button>
              </span>
            </el-tooltip>
            <!-- 改派：继任者只能是本组织其它成员。已归档或只剩所有者一人时没有候选人，
                 按钮留着就是死胡同入口（点开必报「该用户不在此组织」/候选为空），直接不渲染。 -->
            <el-button
              v-if="row.status !== 'archived' && (row.memberCount ?? 0) > 1"
              link type="primary" size="small" @click="openReassign(row)"
            >改派所有者</el-button>
          </template>
        </el-table-column>
      </el-table>
      </div>
    </PanelCard>

    <!-- 归档：除所有者外没有成员时才允许；只剩所有者一人时，归档会把他移出该组织 -->
    <el-dialog v-if="archiveVisible" v-model="archiveVisible" title="归档组织" width="min(480px, 94vw)" top="6vh" :close-on-click-modal="false">
      <p class="tip">
        归档后该组织不再出现在生效列表。除所有者外还有成员时不允许归档；
        只剩所有者一人时，归档会把所有者从该组织移出，并释放一个建组额度（每人最多 3 个未归档组织）。
      </p>
      <el-input v-model="archiveReason" v-autoheight type="textarea" :rows="1" placeholder="归档原因（必填）" />
      <template #footer>
        <el-button @click="archiveVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!archiveReason.trim()" @click="doArchive">确认归档</el-button>
      </template>
    </el-dialog>

    <!-- 改派所有者（owner 账号丢失时的兜底） -->
    <el-dialog v-if="reassignVisible" v-model="reassignVisible" title="改派所有者" width="min(480px, 94vw)" top="6vh" :close-on-click-modal="false">
      <p class="tip">把「{{ reassignRow?.name }}」的所有者改为下面选中的成员；原所有者降为成员。</p>
      <!-- 继任者只能来自「当前组成员」：裸的用户 ID 输入框时，
           既看不到用户名、又允许填组织外的人（后端会报「该用户不在此组织」）。 -->
      <el-select
        v-model="newOwnerUserId"
        placeholder="选择本组织内的成员"
        style="width: 100%"
        filterable
        :loading="reassignLoading"
      >
        <el-option
          v-for="m in reassignCandidates"
          :key="m.userId"
          :label="m.username"
          :value="m.userId"
        />
      </el-select>
      <p v-if="reassignCandidatesFailed" class="tip tip--err">
        成员名单读取失败，请稍后重试
      </p>
      <p v-else-if="!reassignLoading && !reassignCandidates.length" class="tip">
        该组织除所有者外没有其他成员，没有可改派的人
      </p>
      <template #footer>
        <el-button @click="reassignVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!newOwnerUserId || !reassignCandidates.length" @click="doReassign">确认改派</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>

/**
 * 页面：组织管理（路由 /orgs，管理员）
 * 区域：状态筛选、组织列表、建组表单、行操作（停用 / 恢复 / 归档 / 改派所有者）。
 * 接口：GET /api/orgs、POST /api/orgs、POST /api/orgs/{id}/stop、/activate、/archive、
 *       /reassign-owner、GET /api/orgs/{id}/member-candidates。
 * 流程：进页拉列表 → 建组提交后刷新 → 行操作成功后原地更新状态。
 * 边界：建组有配额限制，超限提示先归档；归档前校验成员数；改派在同一事务内同步组织表与成员表。
 */

// 组织管理（仅管理员）：组织由用户自助创建、无审核，
// 管理员只做治理 —— 停用 / 恢复 / 归档 / 改派所有者。
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '@/utils/confirm'
import PanelCard from '@/components/PanelCard.vue'
import EmptyState from '@/components/EmptyState.vue'
import { listOrgs, stopGroup, activateGroup, archiveOrg, reassignOwner, listMemberCandidates } from '@/api/org'
import { fmtDateTime } from '@/utils/format'
import { vAutoheight } from '@/utils/autoheight'

const loading = ref(false)
const orgs = ref([])
// 加载失败标志：给 EmptyState 判断该显示「重试」还是「确实没有组织」
const listFailed = ref(false)

const archiveVisible = ref(false)
const archiveReason = ref('')
const archiveRow = ref(null)
const reassignVisible = ref(false)
const reassignRow = ref(null)
const newOwnerUserId = ref('')
// 改派候选：该组织的当前成员（不提供全站用户搜索 —— 继任者必须本来就在组织里）
const reassignCandidates = ref([])
// 名单读取失败（不是「没有其他成员」）：403/网络错误时如实说加载失败，别谎报空
const reassignCandidatesFailed = ref(false)
const reassignLoading = ref(false)

const statusText = (s) => ({ active: '生效', stopped: '已停用', archived: '已归档' }[s] || s)

const load = async () => {
  loading.value = true
  listFailed.value = false
  try {
    const res = await listOrgs()
    orgs.value = res.data || []
  } catch {
    // 拦截器已提示
    listFailed.value = true
  } finally {
    loading.value = false
  }
}

const doStop = async (row) => {
  // 停用会让该组织全部成员立刻无法访问业务数据，属于影响面最大的行操作，
  // 与删病历 / 删词条 / 恢复默认规则同一口径：先二次确认再发请求
  const ok = await confirmBox(
    `停用「${row.name}」后，该组织成员将无法访问业务数据（数据保留，可恢复）。确认停用？`,
    '停用组织',
    { confirmButtonText: '确认停用', cancelButtonText: '取消' }
  )
  if (!ok) return
  try {
    await stopGroup(row.id)
    ElMessage.warning(`「${row.name}」已停用：成员将无法登录，数据保留`)
    load()
  } catch {
    // 拦截器已提示
  }
}

const doActivate = async (row) => {
  // 恢复是放行动作，但同样是一次状态变更（会写审计留痕），确认一次成本很低
  const ok = await confirmBox(
    `确认恢复「${row.name}」？恢复后该组织成员可继续访问业务数据。`,
    '恢复组织',
    { confirmButtonText: '确认恢复', cancelButtonText: '取消' }
  )
  if (!ok) return
  try {
    await activateGroup(row.id)
    ElMessage.success(`「${row.name}」已恢复`)
    load()
  } catch {
    // 拦截器已提示
  }
}

const doArchive = async () => {
  if (!archiveReason.value.trim() || !archiveRow.value) return
  try {
    await archiveOrg(archiveRow.value.id, archiveReason.value.trim())
    ElMessage.success('已归档')
    archiveVisible.value = false
    archiveReason.value = ''
    archiveRow.value = null
    load()
  } catch {
    // 拦截器已提示（成员数不为 0 时后端会拒绝并给出原因）
  }
}

/** 打开改派弹窗：先载入该组织成员作为候选人
 *  用管理员专用接口：members 要求「本组织成员」，管理员读不到 → 候选人恒空、改派不可用 */
const openReassign = async (row) => {
  reassignRow.value = row
  newOwnerUserId.value = ''
  reassignCandidates.value = []
  reassignCandidatesFailed.value = false
  reassignVisible.value = true
  reassignLoading.value = true
  try {
    const res = await listMemberCandidates(row.id)
    reassignCandidates.value = (res.data || []).filter((m) => m.role !== 'owner')
  } catch {
    // 拦截器已提示；单独标记，避免把「读不到」说成「没有人」
    reassignCandidatesFailed.value = true
  } finally {
    reassignLoading.value = false
  }
}

const doReassign = async () => {
  if (!newOwnerUserId.value || !reassignRow.value) return
  try {
    await reassignOwner(reassignRow.value.id, newOwnerUserId.value)
    ElMessage.success('已改派所有者')
    reassignVisible.value = false
    newOwnerUserId.value = ''
    reassignRow.value = null
    load()
  } catch {
    // 拦截器已提示
  }
}

onMounted(load)
</script>

<style scoped>
/* 字号/颜色取自全局 .tip；这里只加组间距 */
.tip { margin: 0 0 var(--sp-2); }
.tip--err { color: var(--el-color-danger); }

/* ===== 留白·对称专项（范本 Qc.vue .grid-2 等高链）=====
   单卡被 .page-fill> :first-child 拉满整屏高，但卡内表格是内容高，
   矮表下方空一大块。把 .panel 改成纵列弹性容器、.panel-bd 拿到确定高度后
   传给唯一的 .fill-table，表格 height="100%" 吃满剩余高度：
   行少空白落在表体内（无滚动条），行多表体内滚 —— 不裁内容、不收缩矮栏。 */
:deep(.panel) {
  display: flex;
  flex-direction: column;
  margin-bottom: 0;
}
:deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: auto;
}
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
}
</style>
