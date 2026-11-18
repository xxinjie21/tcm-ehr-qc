<template>
  <div class="app-shell">
    <!-- 跳转链接：键盘用户可跳过侧栏直达主内容-->
    <a class="skip-link" href="#main-content">跳到主内容</a>

    <header class="topbar">
      <div class="brand">
        中医电子病历智能结构化与数据质量控制系统<em>TCM EHR Intelligent Structuring &amp; Data Quality Control</em>
      </div>
      <div class="user">
        <!-- 28.18 全局通知中心：顶栏铃铛，把「待复核 / 待清洗 / 无效数据」三类待办聚到一处。
             数据取自各页已有的概览接口，不做轮询（进主框架取一次；进详情页由各页自己刷新）。
             已读状态按 id（key:数量）存 localStorage —— 数量变化就是一条新通知，徽标会重新亮起。 -->
        <el-popover
          v-model:visible="noticeVisible"
          placement="bottom-end"
          :width="320"
          trigger="click"
          @show="markNoticesRead"
        >
          <template #reference>
            <el-badge :value="unreadNotices.length" :hidden="!unreadNotices.length" :max="9">
              <button
                type="button"
                class="notice-btn"
                :aria-label="unreadNotices.length ? `通知，${unreadNotices.length} 条未读` : '通知，无未读'"
              >
                <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
                  <path
                    d="M12 3.5a4.5 4.5 0 0 0-4.5 4.5v3.1l-1.3 2.4a.6.6 0 0 0 .5.9h10.6a.6.6 0 0 0 .5-.9l-1.3-2.4V8A4.5 4.5 0 0 0 12 3.5Z"
                    fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round"
                  />
                  <path
                    d="M9.7 16.9a2.3 2.3 0 0 0 4.6 0"
                    fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"
                  />
                </svg>
                <!-- 2026-11-18（用户：需有状态红点常驻提示）：没有未读时右上角的数字角标是隐藏的，
                     铃铛看上去和「无任何状态」一样。这里补一个常驻状态点 —— 无未读时是空心小圆点，
                     有未读时由外层 el-badge 的数字接管（点随之隐藏，避免两个标记叠在同一个位置）。 -->
                <i v-show="!unreadNotices.length" class="notice-state-dot" aria-hidden="true"></i>
              </button>
            </el-badge>
          </template>
          <div class="notice-list">
            <div class="nt-hd">待办通知</div>
            <template v-if="notices.length">
              <button
                v-for="n in notices"
                :key="n.id"
                type="button"
                class="nt-item"
                @click="goNotice(n)"
              >
                <span class="nt-dot" :class="n.key" aria-hidden="true"></span>
                <span class="nt-body">
                  <span class="nt-title">{{ n.title }}</span>
                  <span class="nt-desc">{{ n.desc }}</span>
                </span>
                <span class="nt-go" aria-hidden="true">›</span>
              </button>
            </template>
            <div v-else class="nt-empty">暂无待办通知</div>
          </div>
        </el-popover>
        <!-- 导入 LLM（菜单项「我的 LLM」）：**对所有登录用户开放，不按角色隐藏** ——
     配置已改为「每个用户一份」（后端写 user_llm_config 自己那一行，管理员也只改自己的），
     若按管理员隐藏，普通用户就没有入口配自己的模型。校正于 2026-10-05（原注释写「仅管理员可见」已过期）。 -->
        <el-button link class="llm-entry" @click="llmVisible = true">
          导入 LLM
        </el-button>
        <!-- 多组织：右上角切换组织（仅非管理员；管理员「看全部数据」，切换对其数据无意义）。
             菜单含所属组织列表（点选切换，当前项禁用并标注）+ 创建组织 + 我的组织。 -->
        <el-dropdown
          v-if="!isAdmin && userStore.orgs.length"
          trigger="click"
          placement="bottom-end"
          @command="onSwitchOrg"
        >
          <button type="button" class="org-switch" :title="`当前组织：${currentOrgName}`">
            <svg viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">
              <path d="M3 21V8l7-5 7 5v13h-5v-6H8v6H3z" fill="none" stroke="currentColor"
                    stroke-width="1.6" stroke-linejoin="round" />
            </svg>
            <span class="org-switch__name">{{ currentOrgName }}</span>
            <span class="org-switch__caret" aria-hidden="true">▾</span>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item
                v-for="o in userStore.orgs"
                :key="o.id"
                :command="o.id"
                :disabled="o.current"
              >
                {{ o.name }}<span v-if="o.current" class="org-cur">（当前）</span>
              </el-dropdown-item>
              <el-dropdown-item divided command="__create">创建组织</el-dropdown-item>
              <el-dropdown-item command="__mine">我的组织</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <!-- 右上角显示「这是谁」：用户名为主、角色为辅。
             原来只有角色标签 —— 两个管理员在页面上长得一模一样，
             操作出了问题分不清是谁做的（roleLabel 现降级为徽标）。 -->
        <span class="user-name" :title="userStore.username || ''">{{ displayName }}</span>
        <span class="user-role">{{ roleLabel }}</span>
        <el-button link class="logout" @click="handleLogout">退出</el-button>
      </div>
    </header>

    <div class="layout">
      <aside>
        <nav aria-label="主导航">
          <ul class="menu">
            <template v-for="group in menuGroups" :key="group.title">
              <li class="sec">{{ group.title }}</li>
              <template v-for="item in group.items" :key="item.path">
                <li>
                  <!-- 用 router-link 而非 javascript: 伪链接，保留真实 href 与浏览器导航语义-->
                  <router-link
                    :to="item.path"
                    :class="{ on: isActive(item) }"
                    :aria-current="isActive(item) ? 'page' : undefined"
                  >{{ item.title }}</router-link>
                </li>
                <!-- 子项（如「术语词典 > 术语批量导入」）：父项本身也可点，
                     故不做展开/收起，子项常驻显示 —— 省掉展开状态持久化这一摊复杂度。 -->
                <li v-for="child in item.children" :key="child.path" class="sub">
                  <router-link
                    :to="child.path"
                    :class="{ on: isActive(child) }"
                    :aria-current="isActive(child) ? 'page' : undefined"
                  >{{ child.title }}</router-link>
                </li>
              </template>
            </template>
          </ul>
        </nav>
      </aside>

      <main id="main-content" ref="mainRef" @scroll="onMainScroll">
        <!-- 面包屑：承载分组与当前位置。
             随路由一起淡入 —— 与主内容同一套 .page-enter 动画、同一触发时机，
             否则主内容在淡入、面包屑却「啪」地换成新文字，两个节奏对不上。 -->
        <nav v-if="breadcrumb.length" :key="route.path" class="crumb page-enter" aria-label="面包屑">
          <template v-for="(c, i) in breadcrumb" :key="c">
            <span class="crumb-item">{{ c }}</span>
            <span v-if="i < breadcrumb.length - 1" class="crumb-sep">/</span>
          </template>
        </nav>
        <!-- 每页一个 h1（视觉隐藏），与面板标题 h2 构成层级-->
        <h1 class="visually-hidden">{{ route.meta?.title || '首页看板' }}</h1>
        <!-- 内层路由切换：应用内子页面切换的主战场（顶层 App.vue 只管登录/注册 ↔ 外壳）。
             用 <KeepAlive> 缓存每个页面组件实例 —— 切走再切回时，筛选/范围、分页、已加载列表、
             滚动位置、勾选、半填表单、打开中的弹窗全部保持离开时原样，且不重新请求。
             `:key="r.path"` 保留但含义已变：从「强制重挂载」变成**缓存键**（每页一份实例）。
             `:key="cacheVersion"` 用于「跨页且带 query 的跳转」时整份清空（见 script 里的守卫）。
             刻意**不用** <Transition mode="out-in">（Vue 3.5 下对不同组件类型的分支会卡死，
             详见 theme.css ①b）；也刻意不加 include（本 router-view 的子路由即全部业务页）。
             滚动复原见下方 watch(route.path)。 -->
        <router-view v-slot="{ Component, route: r }">
          <KeepAlive :key="cacheVersion">
            <component :is="Component" :key="r.path" class="page-enter" />
          </KeepAlive>
        </router-view>
      </main>
    </div>

    <!-- LLM 运行时配置；属「短平快的一次性配置」，按「短平快的一次性配置」的既有口径用弹窗 -->
    <LlmConfigDialog v-model="llmVisible" />
  </div>
</template>

<script setup>
import { logout as logoutApi } from '@/api/auth'
import { getOverview } from '@/api/stats'
import { governanceStats } from '@/api/governance'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import LlmConfigDialog from '@/components/LlmConfigDialog.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

// 主区滚动容器（<main> 自身）。主区是 main 内部滚动（.layout 定高 + main overflow-y:auto），
// document 不滚，所以 router 的 scrollBehavior 对它无效，必须直接操作这个元素。
// 按 path 记住每个页面的滚动位置，切回缓存页时写回（旧行为是「切页无条件归零」，
// 那会把缓存页的滚动也一起清掉，与「完全复原」相悖）。滚动过程中持续记录（@scroll），
// 离开时 map 里已是该页最后一次滚动位置。
const mainRef = ref(null)
const scrollPos = new Map()
const onMainScroll = () => {
  if (mainRef.value) scrollPos.set(route.path, mainRef.value.scrollTop)
}
// flush:'post' —— 等新页挂上、DOM 到位再写回：缓存页已是完整高度，写回有效；新页取 0。
watch(
  () => route.path,
  (to) => {
    if (mainRef.value) mainRef.value.scrollTop = scrollPos.get(to) ?? 0
  },
  { flush: 'post' }
)

// 跨页且带 query 的跳转 = 显式指令（如通知跳 /records?grade=无效、带 recordId 的跨页查看）：
// 清空整份缓存，让目标页按 query 重新挂载 —— 否则 KeepAlive 会复用旧实例、无视 query。
// ⚠️ 必须限定 to.path !== from.path：useUrlFilters 用 router.replace 把筛选写进当前页 URL，
//    这也会走守卫；若按「带 query 就清」处理，每改一次筛选就把当前页卸掉重挂 —— 灾难。
const cacheVersion = ref(0)
const removeQueryGuard = router.beforeEach((to, from) => {
  if (to.path !== from.path && Object.keys(to.query || {}).length) {
    cacheVersion.value++
    scrollPos.clear()
  }
})
onBeforeUnmount(removeQueryGuard)

// 28.20：登录时的权限快照会过期（owner 改权限 / 移除成员后），进主框架时重取一次
onMounted(() => {
  userStore.refreshOrg()
  userStore.loadOrgs()
  loadNotices()
})

// 菜单项全量定义；实际渲染项由登录返回的 menus 过滤，
// 未开发页面显示占位页
// 「术语词典」带子项「术语批量导入」（仅管理员），故支持 children
const ALL_MENUS = [
  { group: '数据处理', title: '首页看板', path: '/dashboard' },
  { group: '数据处理', title: '病历数据', path: '/records' },
  { group: '数据处理', title: '结构化解析', path: '/nlp-extract' },
  { group: '数据处理', title: '质控校验', path: '/qc-check' },
  { group: '数据处理', title: '人工复核', path: '/review' },
  { group: '数据处理', title: '清洗与导出', path: '/governance' },
  { group: '系统配置', title: '术语词典', path: '/dictionary', children: [
    { group: '系统配置', title: '术语批量导入', path: '/dictionary/import' }
  ] },
  // 标准化质量报告（批次 24）：归一与词典质量的可视化，只读
  { group: '系统配置', title: '日志审计', path: '/audit-log' },
  { group: '系统配置', title: '组织管理', path: '/orgs' },
  { group: '系统配置', title: '我的组织', path: '/my-org' }
]

const GROUP_ORDER = ['数据处理', '系统配置']

/**
 * 侧栏高亮：当前路径落在该菜单项的范围里。
 *
 * <p>原先只做 `route.path === node.path` 精确匹配：侧栏只有 10 个菜单项，而部分页面
 * 是某个菜单的**子孙路径**却不在菜单里 —— 例如「我的词典」/dictionary/mine 明明属于
 * 「术语词典」，进去之后侧栏一条都不亮，用户看不出自己在哪个模块（2026-11-17 用户反馈）。
 * 现在改成「精确命中，或命中其子孙路径」。</p>
 *
 * <p>父子不双亮：子孙路径如果恰好是某个子菜单项（如 /dictionary/import），只亮子项、
 * 不再亮父项 —— 否则同一时刻两处高亮，反而分不清当前页。</p>
 */
const isActive = (node) => {
  if (route.path === node.path) return true
  if (!route.path.startsWith(node.path + '/')) return false
  const kids = node.children || []
  return kids.length === 0 || !kids.some((k) => route.path === k.path)
}

/**
 * 菜单由登录响应的 menus 决定（与 AuthServiceImpl.menusOf 一致）；空分组不渲染。
 *
 * <p>批次 17 起 menus 是**树**（带 children）。过滤要分别看父项与子项：
 * 后端给组长/成员的是「父项 + 空 children」，给管理员的是「父项 + 导入子项」，
 * 这里按各自的 title 列表分别过滤，父项没被授权时其子项也不该出现。</p>
 */
const menuGroups = computed(() => {
  const allowed = userStore.menus || []
  const titles = (list) => (Array.isArray(list) ? list : []).map((m) => (typeof m === 'string' ? m : m?.title))
  const allowSet = new Set(titles(allowed))
  return GROUP_ORDER
    .map((title) => ({
      title,
      items: ALL_MENUS
        .filter((m) => m.group === title && allowSet.has(m.title))
        .map((m) => ({
          title: m.title,
          path: m.path,
          // 子项也要在后端授权范围内：父项有、子项没有的（组长）就不显示子项
          children: (m.children || []).filter((c) => allowSet.has(c.title))
        }))
    }))
    .filter((group) => group.items.length > 0)
})

// 面包屑：所属分组 + 当前页标题；子项额外带上父项（「术语词典 / 术语批量导入」）
const breadcrumb = computed(() => {
  const title = route.meta?.title
  if (!title) return []
  const all = ALL_MENUS.flatMap((m) => [m, ...(m.children || [])])
  const hit = all.find((m) => m.title === title)
  if (!hit) return [title]
  // 命中的是子项：返回 [分组, 父项, 子项]
  const isChild = ALL_MENUS.some((m) => (m.children || []).some((c) => c.title === title))
  if (isChild) {
    const parent = ALL_MENUS.find((m) => (m.children || []).some((c) => c.title === title))
    return [hit.group, parent.title, title]
  }
  return [hit.group, title]
})

/**
 * 「我的 LLM」入口对所有登录用户开放。
 *
 * <p>配置已改为<b>每个用户一份</b>（后端写 user_llm_config 自己那一行），管理员也只改自己的 ——
 * 所以这里不能再按管理员隐藏，否则普通用户没有入口去配自己的模型。</p>
 */
const isAdmin = computed(() => userStore.role === '管理员')
// 右上角主标识：优先用户名；旧数据（未重登录、localStorage 里没有 username）
// 回退到角色标签，避免出现空白 —— 直接改版上线时老会话不会崩。
const displayName = computed(() => userStore.username || roleLabel.value)

// 身份下标：管理员 / 所有者 / 成员 / 未加入组织（现降级为徽标）
const roleLabel = computed(() => {
  if (userStore.role === '管理员') return '管理员'
  if (userStore.orgRole === 'owner') return '所有者'
  if (userStore.hasOrg) return '成员'
  return '未加入组织'
})
const llmVisible = ref(false)

// 多组织：右上角切换下拉的当前组织名
const currentOrgName = computed(() => {
  const cur = userStore.orgs.find((o) => o.current)
  return cur ? cur.name : userStore.hasOrg ? '未加载' : '未加入组织'
})

// 多组织：切换下拉命令。__create / __mine 走页面跳转，其余为组织 id → 切换并整页刷新
const onSwitchOrg = async (command) => {
  if (command === '__create') {
    router.push('/my-org?create=1')
    return
  }
  if (command === '__mine') {
    router.push('/my-org')
    return
  }
  await userStore.switchOrg(command)
}

// ===== 28.18 全局通知中心 =====
// 通知条目由概览接口实时推导，id 带上数量：数量一变就是新通知，徽标自动重新亮起。
// 只列真有待办的三类；数量为 0 不制造噪音。
const noticeVisible = ref(false)
const notices = ref([])
const NOTICE_READ_KEY = 'tcm:noticeRead'
const readNoticeIds = ref([])
const unreadNotices = computed(() => notices.value.filter((n) => !readNoticeIds.value.includes(n.id)))

const loadReadNoticeIds = () => {
  try {
    const raw = JSON.parse(localStorage.getItem(NOTICE_READ_KEY) || '[]')
    readNoticeIds.value = Array.isArray(raw) ? raw : []
  } catch {
    readNoticeIds.value = []
  }
}

// 打开铃铛即视为已读（通知不做逐条已读交互，避免为三类聚合指标过度设计）
const markNoticesRead = () => {
  const ids = notices.value.map((n) => n.id)
  if (!ids.length) return
  readNoticeIds.value = [...new Set([...readNoticeIds.value, ...ids])].slice(-50)
  try {
    localStorage.setItem(NOTICE_READ_KEY, JSON.stringify(readNoticeIds.value))
  } catch {
    // 存不下（隐私模式/配额满）就只在本次会话内生效
  }
}

// 概览数据：待复核 / 无效数据对所有用户可见；待清洗仅管理员可读（后端限制）
const loadNotices = async () => {
  loadReadNoticeIds()
  const list = []
  try {
    const res = await getOverview()
    const pendingReview = res.data?.pendingReviewCount || 0
    const invalid = res.data?.invalidCount || 0
    if (pendingReview > 0) {
      list.push({
        key: 'review',
        count: pendingReview,
        title: `${pendingReview} 份病历待复核`,
        desc: '质控已判定需要人工确认，点击进入人工复核',
        path: '/review'
      })
    }
    if (invalid > 0) {
      list.push({
        key: 'invalid',
        count: invalid,
        title: `${invalid} 份病历判定无效`,
        desc: '质控判定无有效内容，点击在病历数据中筛选查看',
        path: '/records',
        query: { grade: '无效' }
      })
    }
  } catch {
    // 拦截器已提示；通知失败不该影响主框架使用
  }
  // 待清洗：非管理员后端会拒绝，用 try 兜住，静默跳过
  if (isAdmin.value) {
    try {
      const g = await governanceStats()
      const pendingGovern = g.data?.pendingGovern || 0
      if (pendingGovern > 0) {
        list.push({
          key: 'govern',
          count: pendingGovern,
          title: `${pendingGovern} 份病历待清洗`,
          desc: '点击进入清洗与导出，按步骤执行数据清洗',
          path: '/governance'
        })
      }
    } catch {
      // 后端限制或失败：不展示该类通知
    }
  }
  notices.value = list.map((n) => ({ ...n, id: `${n.key}:${n.count}` }))
}

const goNotice = (n) => {
  noticeVisible.value = false
  // 已经在目标页时 router.push 不会重新触发页面加载，这里补一次强制刷新
  const target = { path: n.path, query: n.query }
  if (route.path === n.path) {
    router.replace({ query: n.query || {} })
    window.location.reload()
    return
  }
  router.push(target)
}

// 退出登录：先让服务端作废令牌，再清本地状态并跳回登录页
// ⚠️ 顺序不能反：本地先清了就拿不到 token，服务端无法作废；
// 而服务端不通知的话，那张 JWT 在 24h 内仍有效，复制到别的浏览器照样能调接口。
const handleLogout = async () => {
  try {
    await logoutApi()
  } catch {
    // 登出接口失败不阻断登出：本地状态照清，否则用户会被困在已登录态
  } finally {
    userStore.logout()
    router.push('/login')
  }
}
</script>

<style scoped>
/* 低于该宽度侧栏与主区会互相挤压，改为横向滚动 */
.app-shell {
  min-width: 1024px;
}

/* 跳转链接：默认视觉隐藏，键盘聚焦时显现 */
.skip-link {
  position: absolute;
  left: -9999px;
  top: 0;
  z-index: 2000;
  padding: var(--sp-2) var(--sp-4);
  background: var(--ink);
  color: var(--surface);
  text-decoration: none;
  border-radius: 0 0 4px 0;
}
.skip-link:focus {
  left: 0;
}

/* ===== 顶部导航（原型 topbar） ===== */
.topbar {
  height: 52px;
  background: var(--ink);
  display: flex;
  align-items: center;
  padding: 0 20px;
  color: var(--surface);
}
.brand {
  font-size: var(--fs-title);
  letter-spacing: 1px;
}
.brand em {
  font-style: normal;
  color: var(--nav-accent-weak);
  margin-left: var(--sp-2);
  font-size: var(--fs-xs);
}
.topbar .user {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: var(--fs-base);
  color: var(--nav-text);
}
/* 导入 LLM 入口：与「退出」同为顶栏次级操作，样式保持一致。
   P1-2（第三轮）：文字链接实测 36×21 / 69×21（padding:2px），命中区只有 21px 高，
   而同排通知铃铛已修到 32×32 —— 三个操作只修了中间那个。这里补齐：
   只放大命中区、视觉不变（文字仍 15px）。el-button link 自带 padding:2px 会压低行高，
   用 min-height + 负 margin 抵消，避免把顶栏撑高。 */
.topbar .llm-entry,
.topbar .logout {
  display: inline-flex;
  align-items: center;
  min-height: 32px;
  padding: 0 var(--sp-2);
  margin: -4px 0 -4px 0;
}
.topbar .llm-entry {
  color: var(--nav-text);
  font-size: var(--fs-base);
}

/* 组织切换下拉触发器：与 llm-entry 同排，深色底浅色字 */
.org-switch {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 32px;
  padding: 0 var(--sp-2);
  margin: -4px 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--nav-text);
  font-size: var(--fs-base);
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out);
}
.org-switch:hover,
.org-switch:focus-visible {
  color: var(--surface);
  background: rgba(255, 255, 255, 0.14);
}
.org-switch__name {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.org-switch__caret {
  font-size: 10px;
  opacity: 0.7;
}
.org-cur {
  margin-left: 4px;
  font-size: var(--fs-xs);
  opacity: 0.75;
}
.topbar .llm-entry:hover {
  color: var(--surface);
}
/* 通知铃铛：顶栏深色底上的图标按钮，与 llm-entry 同一浅色处理。
   点击区 32×32（原 28×28 低于 32px 的最小点击目标，I4-1）：svg 仍 18px 居中，
   el-badge 徽标挂在按钮右上角外侧，不会被裁。 */
.notice-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--nav-text);
  cursor: pointer;
  position: relative;
  transition: background-color var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out);
}
.notice-btn:hover,
.notice-btn:focus-visible {
  color: var(--surface);
  background: rgba(255, 255, 255, 0.14);
}
/* 通知的常驻状态点：没有未读时显示的空心小红点，压住铃铛右上角（与 el-badge 同一位置）。
   有未读时隐藏，由数字角标接管，不重叠。 */
.notice-state-dot {
  position: absolute;
  top: 6px;
  right: 6px;
  width: 6px;
  height: 6px;
  box-sizing: border-box;
  border: 1px solid rgba(255, 255, 255, 0.55);
  border-radius: 50%;
  background: var(--danger);
  pointer-events: none;
}
/* 通知面板（el-popover 内容在 body 下，但 popover 内容随组件渲染，scoped 仍生效） */
.notice-list {
  max-height: 320px;
  overflow-y: auto;
}
.nt-hd {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  padding-bottom: var(--sp-1);
  border-bottom: 1px solid var(--line-soft);
  margin-bottom: var(--sp-1);
}
.nt-item {
  display: flex;
  align-items: flex-start;
  gap: var(--sp-2);
  width: 100%;
  padding: var(--sp-2);
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  text-align: left;
  cursor: pointer;
  font-family: inherit;
}
.nt-item:hover {
  background: var(--ink-light);
}
.nt-dot {
  flex: none;
  width: 8px;
  height: 8px;
  margin-top: 6px;
  border-radius: 50%;
  background: var(--ink-mid);
}
.nt-dot.review { background: var(--ochre); }
.nt-dot.invalid { background: var(--danger); }
.nt-body {
  flex: 1;
  min-width: 0;
}
.nt-title {
  display: block;
  font-size: var(--fs-base);
  color: var(--ink);
  line-height: 1.4;
}
.nt-desc {
  display: block;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  line-height: 1.4;
}
.nt-go {
  flex: none;
  color: var(--text-sub-strong);
  font-size: var(--fs-base);
}
.nt-empty {
  padding: var(--sp-3) 0;
  text-align: center;
  color: var(--text-sub-strong);
  font-size: var(--fs-base);
}
/* 顶栏是深色底（.topbar background: var(--ink)），所以这里必须用浅色 ——
   之前按浅底习惯写了 color: var(--ink)，等于深绿字压深绿底，用户完全看不清。 */
.user-name {
  font-weight: 600;
  color: var(--el-color-primary-light-9);          /* 近白：与 --ink 底对比度 ≈ 12:1 */
  max-width: 160px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.user-role {
  padding: var(--sp-1) var(--sp-2);
  border: 1px solid rgba(255, 255, 255, 0.28);
  border-radius: var(--radius-xs);
  font-size: var(--fs-xs);
  color: var(--nav-text-strong);          /* 徽标比用户名弱一档，与 --surface(var(--surface)) 区分 */
}
.logout {
  color: var(--nav-text);
}
.logout:hover {
  color: var(--surface);
}

/* ===== 布局（原型 layout） ===== */
/* 固定视口：顶栏 + 布局占满整屏高，长页只在 main 内部滚动 —— 文档层不再出现上下滚动条，
   页面不会被挤窄/左移 */
.layout {
  display: flex;
  height: calc(100vh - 52px);
  overflow: hidden;
}
aside {
  width: 176px;
  background: var(--el-table-header-bg-color);
  border-right: 1px solid var(--line);
  flex-shrink: 0;
  overflow-y: auto;
}
.menu {
  list-style: none;
  padding-top: var(--sp-2);
}
.menu a {
  display: block;
  padding: var(--sp-3) var(--sp-4);
  color: var(--el-text-color-regular);
  text-decoration: none;
  font-size: var(--fs-base);
  border-left: 3px solid transparent;
}
.menu a:hover {
  background: var(--ink-light);
  color: var(--ink);
}
.menu a.on {
  background: var(--ink-light);
  color: var(--ink);
  border-left-color: var(--ink);
  font-weight: bold;
}
.menu .sec {
  padding: var(--sp-4) var(--sp-4) var(--sp-1);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}

/* 子菜单（如「术语批量导入」）：缩进一级 + 稍小字号，视觉上从属于父项。
   父项本身也可点，故不做展开/收起，子项常驻。 */
.menu .sub a {
  padding-left: var(--sp-5);
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
}
.menu .sub a:hover {
  background: var(--ink-light);
  color: var(--ink);
}
.menu .sub a.on {
  background: var(--ink-light);
  color: var(--ink);
  border-left-color: var(--ink-mid);
  font-weight: bold;
}

main {
  flex: 1;
  min-width: 0;
  /* 长页内部滚动：main 铺满整宽，滚动条贴窗最右（不再因内容居中而偏左）；
     文档层不出现滚动条 → 通栏且切页不偏移 */
  overflow-y: auto;
  padding: var(--sp-4) 20px 84px;
  /* 底部留白：长页滚到底时与视口底边保持呼吸位 */
}
/* 内层内容仍限宽居中，但滚动容器保持通宽 */
main > * {
  /* P4.18：超出横向留白不拉伸数据区；改动此值需两档视口实测。
     V2（本次）：固定 1600px 在宽屏上留白过大 —— 审查报告实测 1920 档单侧空 72px、
     2560 档单侧空 392px（占视口 30.6%，两侧近 800px 全是空白）。
     改成 min(100% - 48px, 1760px)：中低视口恒留 24px 单侧呼吸位、上限抬到 1760，
     ≥2200px 再放开到 2000px（见下方媒体查询）——既吃掉宽屏空白，又不让数据区无限拉宽。 */
  max-width: min(100% - 48px, 1760px);
  margin: 0 auto;
}
/* 超宽屏（≥2200px）再放开一档：1760 在 2560/3440 上仍偏窄，2000 更贴内容密度 */
@media (min-width: 2200px) {
  main > * {
    max-width: 2000px;
  }
}

/* ===== 面包屑===== */
.crumb {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: var(--sp-3);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.crumb-item:last-child {
  color: var(--ink);
  font-weight: bold;
}
.crumb-sep {
  color: var(--nav-text-weak);
}
</style>
