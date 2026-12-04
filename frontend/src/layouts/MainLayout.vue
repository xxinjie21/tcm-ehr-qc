<template>
  <div class="app-shell">
    <!-- 跳转链接：键盘用户可跳过侧栏直达主内容-->
    <a class="skip-link" href="#main-content">跳到主内容</a>

    <header class="topbar rise-1">
      <!-- 窄屏（<1024）才出现：开合侧栏抽屉 -->
      <button
        type="button"
        class="nav-toggle"
        :aria-expanded="drawerOpen"
        aria-label="打开导航菜单"
        @click="drawerOpen = !drawerOpen"
      >
        <svg viewBox="0 0 20 20" width="18" height="18" aria-hidden="true">
          <path d="M3 5.5h14M3 10h14M3 14.5h14" fill="none" stroke="currentColor"
            stroke-width="1.6" stroke-linecap="round" />
        </svg>
      </button>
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
            <!-- 2026-11-18（用户：「红点要显示待办数量」）：红点里放数字 = 当前待办条数。
                 计数口径是 notices（全部待办），不是 unreadNotices —— 点开面板会把这批标成
                 已读，挂在未读上数字会直接清零、红点跟着灭，就失去了「有待办就常亮」的意义。
                 max=99 避免三位数把铃铛撑变形；超过 99 显示 99+。 -->
            <el-badge :value="notices.length" :hidden="!notices.length" :max="99">
              <button
                type="button"
                class="notice-btn"
                :aria-label="notices.length ? `通知，${notices.length} 条待办` : '通知，暂无待办'"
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
                <!-- 2026-11-18（用户：「有待办就要常亮」）：铃铛标记改成 dot 形态的常亮红点 ——
                     有未读/待办时红点亮着不放，无待办时整颗隐藏。原来那版是数字角标（显示 1~9），
                     用户要的是「有个红点一直亮」这个状态信号，不是条数；条数仍由 aria-label 播报，
                     点开面板也能逐条看到。 -->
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
                <AppIcon name="chevron-right" :size="14" class="nt-go" />
              </button>
            </template>
            <div v-else class="nt-empty">暂无待办通知</div>
          </div>
        </el-popover>
        <!-- 导入 LLM（菜单项「我的 LLM」）：**对所有登录用户开放，不按角色隐藏** ——
     配置已改为「每个用户一份」（后端写 user_llm_config 自己那一行，管理员也只改自己的），
     若按管理员隐藏，普通用户就没有入口配自己的模型。校正于 2026-10-05（原注释写「仅管理员可见」已过期）。 -->
        <el-button link class="llm-entry" @click="llmVisible = true">
          智能模型设置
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
            <AppIcon name="chevron-down" :size="13" class="org-switch__caret" />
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
        <!-- 管理员：同一位置只读展示所属组织。管理员「看全部数据」，切换无意义，所以不做下拉；
             但「别人有、管理员空着」会让人以为是加载失败，故保留同名标签。 -->
        <span
          v-else-if="isAdmin && userStore.orgs.length"
          class="org-switch org-switch--static"
          :title="`所属组织：${currentOrgName}（管理员看全部数据，无需切换）`"
        >
          <svg viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">
            <path d="M3 21V8l7-5 7 5v13h-5v-6H8v6H3z" fill="none" stroke="currentColor"
                  stroke-width="1.6" stroke-linejoin="round" />
          </svg>
          <span class="org-switch__name">{{ currentOrgName }}</span>
        </span>
        <!-- 账号按钮（2026-12-02）：原先是「用户名（纯文本）+ 角色徽标 + 退出」三个并列元素，
             退出要单独找一个 21px 高的文字链接，演示时来回切身份更麻烦。收成一个按钮：
             点开看当前身份、进「我的组织」、退出；本机开发模式下还能一键切演示账号。 -->
        <el-dropdown trigger="click" placement="bottom-end" @command="onAccountCommand">
          <button type="button" class="account-btn" :title="`${displayName} · ${roleLabel}`">
            <span class="account-btn__text">
              <span class="user-name">{{ displayName }}</span>
              <span class="user-role">{{ roleLabel }}</span>
            </span>
            <AppIcon name="chevron-down" :size="12" class="account-btn__caret" />
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>{{ displayName }} · {{ roleLabel }}</el-dropdown-item>
              <el-dropdown-item command="__mine" divided>我的组织</el-dropdown-item>
              <template v-if="isDev">
                <el-dropdown-item disabled divided>账号切换（仅本机开发）</el-dropdown-item>
                <el-dropdown-item v-for="a in quickAccounts" :key="a.username" :command="'acct:' + a.username">
                  {{ a.label || a.username }}<span v-if="a.username === userStore.username" class="acct-cur">（当前）</span>
                </el-dropdown-item>
                <el-dropdown-item command="__addAccount">＋ 添加账号…</el-dropdown-item>
              </template>
              <el-dropdown-item command="__logout" divided>退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </header>

    <div class="layout">
      <aside class="rise-1" :class="{ 'is-drawer-open': drawerOpen }">
        <!-- 2026-12-02 三版（用户：层级靠三重信号、间距有节奏、hover/选中要有反馈）+ 四改（用户：
             「数据处理 / 系统配置不要能收起和展开」）：分组标题回到静态标签，不是按钮、没有三角、
             没有折叠状态；层级全交给字号/字重/颜色/缩进/引导线。
             组内只摊开「当前模块」的子视图 —— 三个模块的子项同时摊开会把树拉成两屏。 -->
        <nav aria-label="主导航" @keydown="onNavKeydown">
          <ul class="menu">
            <li v-for="group in menuGroups" :key="group.title" class="nav-group">
              <div class="group-title">{{ group.title }}</div>

              <div class="sub-list">
                <template v-for="item in group.items" :key="item.path">
                  <div class="node" :class="{ 'is-open': moduleActive(item) }">
                    <router-link
                      :to="item.path"
                      class="nav-item"
                      :class="{ 'is-active': isActive(item) }"
                      :aria-current="isActive(item) ? 'page' : undefined"
                    >{{ item.title }}</router-link>
                    <!-- 二级：只跟路由走 —— 进了这个模块才摊开子视图，
                         不响应 hover（用户明确不要「悬停整行就展开、移开收起」）。 -->
                    <div v-if="item.children.length" class="nav-kids">
                      <div class="kids-inner">
                        <router-link
                          v-for="child in item.children"
                          :key="child.path + (child.tab || '')"
                          :to="linkOf(child)"
                          class="nav-sub"
                          :class="{ 'is-active': isActive(child) }"
                          :aria-current="isActive(child) ? 'page' : undefined"
                        >{{ child.label || child.title }}</router-link>
                      </div>
                    </div>
                  </div>
                </template>
              </div>
            </li>
          </ul>
        </nav>
      </aside>

      <!-- 窄屏抽屉的遮罩：点一下关掉（1024 以上不渲染） -->
      <div v-if="drawerOpen" class="nav-scrim" @click="drawerOpen = false" />

      <main id="main-content" ref="mainRef" @scroll="onMainScroll">
        <!-- 面包屑：承载分组与当前位置。
             ⚠️ 2026-12-02 批 3 返工：这里原来带 class="page-enter"（继承 theme.css 的 page-fade
             整体淡入）。逐帧实测：它和页根各有一条 page-fade，被 main.is-page-in 压住后
             又各自从头重播 —— 511ms 掉回 opacity 0.25 的第二次淡入就有它一份。
             现在 .page-enter 上已没有任何动画，这个类留着只会是下次踩坑的引子，故摘掉。 -->
        <nav v-if="breadcrumb.length" :key="route.path" class="crumb" aria-label="面包屑">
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
        <!-- ⚠️ 2026-12-02 批 3 返工（实测，别踩）：这个 class="page-enter" 落不落地**看路由**。
             Dashboard / Review 的页面根能拿到（实测 <DIV class="page-enter">），Records 的页面根
             拿不到（实测只有 data-v-*）—— router-view 的 slot 给的 Component 是 VNode，
             `<component :is="vnode">` 的 class 合并并不可靠。
             结论：这个类现在已经没有任何 CSS 规则（切页前它确实是 511ms 那次二次淡入的承载者之一），
             纯历史遗留，别再把动画挂上去。 -->
        <router-view v-slot="{ Component, route: r }">
          <KeepAlive :key="cacheVersion">
            <component :is="Component" :key="r.path" class="page-enter" />
          </KeepAlive>
        </router-view>
      </main>
    </div>

    <!-- LLM 运行时配置；属「短平快的一次性配置」，按「短平快的一次性配置」的既有口径用弹窗 -->
    <LlmConfigDialog v-model="llmVisible" />

    <!-- 添加账号（仅本机开发构建）：登录校验通过的账号存进本地清单，之后在账号菜单里一键切换 -->
    <el-dialog v-model="accountDialog" title="添加账号" width="400px" append-to-body>
      <el-form label-width="64px" @submit.prevent="addAccount">
        <el-form-item label="用户名">
          <el-input v-model="accountName" placeholder="如 zhangsan" autocomplete="off" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="accountPwd" type="password" show-password placeholder="登录密码"
            autocomplete="new-password" @keyup.enter="addAccount" />
        </el-form-item>
      </el-form>
      <div class="acct-note">
        账号与密码只保存在本机浏览器，用于免密切换账号（演示时不用反复登出）。公共电脑上请勿使用。
      </div>
      <template v-if="quickAccounts.length">
        <el-divider content-position="left">已保存账号</el-divider>
        <div class="acct-list">
          <div v-for="a in quickAccounts" :key="a.username" class="acct-row">
            <span class="acct-name">{{ a.label || a.username }}</span>
            <el-button link type="danger" size="small" @click="removeAccount(a.username)">移除</el-button>
          </div>
        </div>
      </template>
      <template #footer>
        <el-button @click="accountDialog = false">取消</el-button>
        <el-button type="primary" :loading="addingAccount" @click="addAccount">登录并保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { logout as logoutApi, login as loginApi } from '@/api/auth'
import { ElMessage } from 'element-plus'
import { getOverview } from '@/api/stats'
import { governanceStats } from '@/api/governance'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { staggerReveal } from '@/utils/reveal'
// 动效层（2026-12-02）：涟漪 / 磁吸 / 鼠标光斑 / 顶栏滚动进度，见 styles/motion.css 顶部说明。
// 装在外壳上而不是各页里 —— 这些反馈是全站的，页面只负责结构。
import { installMotion } from '@/utils/motion'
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
let lastPath = route.path

// 换页：**只有一套入场**（2026-12-02 批 3 返工：消掉「切页闪一下」）
//   · main：不做任何透明度动画。旧实现是 `main.is-page-in` 的 page-fade 从 0.25 起步，
//     实测 181ms 新页首帧被压到 0.25、343ms 才回到 1 —— 第一次淡入；
//   · 页根 `.page-enter`：不再带动画。旧实现靠 `main.is-page-in > .page-enter
//     { animation: none }` 压住，is-page-in 一摘选择器就失配，那条 page-fade 从头重播，
//     511ms 内容已完整却又掉回 0.25 —— 第二次淡入，就是用户看到的「闪一下」；
//   · 内容子块：按文档顺序挂 .rv-in（4px + 淡入，200ms，步进 24ms、最多 96ms），
//     由 reveal.js 统一编号，全仓唯一一条入场动画；
//   · 顶部不再有任何换页装饰线（顶栏 route-line、页根 page-line-open 均已删除），
//     换页信号只由内容子块的 .rv-in 承担。
// 必须在 nextTick 之后编号：flush:'post' 只保证 DOM 补丁完成，子块高度仍要等布局落定。
const playRouteIn = () => {
  nextTick(() => {
    staggerReveal(mainRef.value, { step: 24, maxDelay: 96 })
  })
}

watch(
  () => [route.path, route.query.tab],
  (to, from) => {
    const pathChanged = to[0] !== lastPath
    lastPath = to[0]
    // 2026-12-04（用户：术语词典 / 结构化解析的页面切换动效没了）：这两处的「换页」只是
    // query.tab 变（词典查询 ↔ 归档版本、单条解析 ↔ 批量解析），路径没变 —— 旧逻辑只在
    // pathChanged 时编号，于是切页签等于硬切。只认 tab，不认其它 query：筛选条件用
    // router.replace 写 URL，若按「query 变就演」处理，改一次筛选就整页淡一遍。
    const tabChanged = (to[1] || '') !== ((from && from[1]) || '')
    if (pathChanged || tabChanged) playRouteIn()
    if (mainRef.value) mainRef.value.scrollTop = scrollPos.get(to[0]) ?? 0
    // 抽屉里点了菜单就收起来，别让遮罩一直压在内容上
    closeDrawer()
  },
  { flush: 'post' }
)
// 三件事都不再做：幕布、View Transition、main 的整体透明度动画；
// 加上 2026-12-02 批 3 返工删掉的「顶栏进程线」和「页根展开线」——
// 顶部只要还有东西在换页时出现，就会被读成闪，一律不留。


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
let disposeMotion = null
onMounted(() => {
  userStore.refreshOrg()
  userStore.loadOrgs()
  loadNotices()
  // 首屏**不再**播块级 stagger（2026-12-03，用户：首页页面登录进来的时候会闪烁两次）
  // 逐帧实测（1695×897，admin 登录）：359ms 外壳 .app-shell 由 page-fade 从 0 淡到 1
  // （566ms 结束）；559ms 起 10 个内容块又被 .rv-in 压回 0、到 720ms 才淡完 ——
  // 同一片区域先后跑了两层透明度动画（整屏一次 + 内容再一次），就是「闪两次」。
  // 现在入口只留一条：进外壳 = 一次整屏淡入。块级 stagger 只归应用内切页（见 playRouteIn）。
  // 硬刷新同理：外壳也是「首帧空 → 组件挂上」触发一次 page-fade（实测 165ms 0 → 375ms 1），
  // 两条入口路径都只剩这一次淡入，不会再多一层。
  // 全站指针微反馈：装一次、随外壳卸载一起摘掉（退出登录时不留监听与光斑节点）
  disposeMotion = installMotion()
})
onBeforeUnmount(() => {
  disposeMotion?.()
  disposeMotion = null
})

// 菜单项全量定义；实际渲染项由登录返回的 menus 过滤，
// 未开发页面显示占位页
// 2026-12-02（用户：侧边栏改成文件树）：带 children 的模块在树里可展开。子项分两类：
//   ① view: true —— **页内子视图**（病历查询 / 批量导入 / 单条新增 …），不是独立权限节点，
//      用 tab 参数区分（/records?tab=import）；父项有权限就显示，不受后端 menus 约束。
//   ② 无 view —— 真实路由 + 独立权限（如「术语批量导入」），照旧按后端 menus 过滤。
const ALL_MENUS = [
  { group: '数据处理', title: '首页看板', path: '/dashboard' },
  { group: '数据处理', title: '病历数据', path: '/records', children: [
    { title: '病历查询', path: '/records', tab: 'query', view: true },
    { title: '病历批量导入', path: '/records', tab: 'import', view: true },
    { title: '单条新增病历', path: '/records', tab: 'create', view: true }
  ] },
  { group: '数据处理', title: '结构化解析', path: '/nlp-extract', children: [
    { title: '单条解析', path: '/nlp-extract', tab: 'single', view: true },
    { title: '批量解析', path: '/nlp-extract', tab: 'batch', view: true }
  ] },
  { group: '数据处理', title: '质控校验', path: '/qc-check' },
  { group: '数据处理', title: '人工复核', path: '/review' },
  { group: '数据处理', title: '清洗与导出', path: '/governance' },
  { group: '系统配置', title: '术语词典', path: '/dictionary', children: [
    { title: '词典查询', path: '/dictionary', tab: 'baseline', view: true },
    { title: '归档版本', path: '/dictionary', tab: 'archives', view: true },
    // 2026-12-04（用户：批量导入也写成和归档版本同级的页面）：侧栏与「词典查询 / 归档版本」
    // 同一缩进，标签收短成「批量导入」（父项已写「术语词典」）；权限仍按后端菜单的
    // 「术语批量导入」判定，label 只影响显示，title 继续给面包屑对齐 route.meta.title。
    { title: '术语批量导入', label: '批量导入', path: '/dictionary/import' }
  ] },
  { group: '系统配置', title: '日志审计', path: '/audit-log' },
  { group: '系统配置', title: '组织管理', path: '/orgs' },
  { group: '系统配置', title: '我的组织', path: '/my-org' }
]

const GROUP_ORDER = ['数据处理', '系统配置']

// ===== 文件树（2026-12-02 四改）=====
// 用户：分层级靠三重信号、组间间距大于组内、hover/选中要有反馈；
// 但「数据处理 / 系统配置不要能收起和展开」—— 分组标题是静态标签，没有折叠状态。

/** 子视图链接：带 tab 的走 query（同一路由、不同页内视图），其余就是普通路由 */
const linkOf = (node) => (node.tab ? { path: node.path, query: { tab: node.tab } } : node.path)

/** 该模块是否要摊开自己的子视图（自己在当前页，或它的某个子视图在当前页） */
const moduleActive = (item) =>
  isActive(item) || (item.children || []).some((c) => isActive(c))

// 窄屏（<1024）侧栏变抽屉，由顶栏的菜单键开合
const drawerOpen = ref(false)
const isNarrow = () => window.matchMedia('(max-width: 1023px)').matches
const closeDrawer = () => {
  if (isNarrow()) drawerOpen.value = false
}

/** 键盘：上下在菜单内移动、Esc 收抽屉。分组不再可折叠，所以没有左右开合 */
const onNavKeydown = (e) => {
  const key = e.key
  if (!['ArrowDown', 'ArrowUp', 'Escape'].includes(key)) return
  if (key === 'Escape') {
    if (drawerOpen.value) {
      drawerOpen.value = false
      e.stopPropagation()
    }
    return
  }
  // 只算看得见的行：收起的二级（grid 0fr）不参与上下移动，否则焦点会跳到看不见的链接上
  const rows = [...e.currentTarget.querySelectorAll('.nav-item, .nav-sub')].filter((el) => {
    const kids = el.closest('.nav-kids')
    return !kids || parseFloat(getComputedStyle(kids).gridTemplateRows) > 1
  })
  const cur = rows.indexOf(document.activeElement)
  if (cur < 0) return
  e.preventDefault()
  const step = key === 'ArrowDown' ? 1 : -1
  rows[(cur + step + rows.length) % rows.length]?.focus()
}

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
 *
 * <p>2026-12-02（侧栏改文件树）：子视图用 <b>同一路由 + tab 参数</b> 区分，路径都一样，
 * 所以命中判断必须带上 tab —— 否则「病历查询 / 批量导入 / 单条新增」会三条同时高亮。</p>
 */
const currentTab = computed(() => {
  // 默认页内视图 = 该路由下第一个带 tab 的子项（/records → query、/nlp-extract → single、
  // /dictionary → baseline）。URL 不带 tab 时按默认值高亮，否则「刚进页面一条都不亮」。
  const page = ALL_MENUS.find((m) => m.path === route.path && (m.children || []).some((c) => c.tab))
  const fallback = (page?.children || []).find((c) => c.tab)?.tab || ''
  return String(route.query.tab || fallback)
})
const isActive = (node) => {
  if (node.tab) return route.path === node.path && currentTab.value === node.tab
  if (route.path === node.path) {
    const kids = node.children || []
    // 页面有子视图时（/records），当前 tab 命中哪个子项就只亮那个子项，父项不重复亮
    if (!kids.length) return true
    return !kids.some((k) => k.tab && k.tab === currentTab.value)
  }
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
 *
 * <p>2026-12-02：页内子视图（view: true，如「病历查询」）不是权限节点，后端 menus 里没有它们，
 * 所以只校验父项是否授权 —— 否则整批子项会被过滤光。</p>
 */
const menuGroups = computed(() => {
  const allowed = userStore.menus || []
  // 2026-12-04：后端 menus 是树，子项标题（如「术语批量导入」）过去没进 allowSet，
  // 于是真实路由子项被自己的权限判定过滤掉 —— 侧栏里只剩两个页内视图。
  const titles = (list) => (Array.isArray(list) ? list.flatMap((m) => (typeof m === 'string'
    ? [m]
    : [m?.title, ...titles(m?.children)])) : []).filter(Boolean)
  const allowSet = new Set(titles(allowed))
  return GROUP_ORDER
    .map((title) => ({
      title,
      items: ALL_MENUS
        .filter((m) => m.group === title && allowSet.has(m.title))
        .map((m) => ({
          title: m.title,
          path: m.path,
          // 子项：页内子视图跟随父项权限；真实路由子项各自校验
          children: (m.children || []).filter((c) => allowSet.has(c.view ? m.title : c.title))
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
  // 页内子视图（/records?tab=import）：面包屑补上子视图名，与侧栏高亮一致
  if (!hit.tab) {
    const sub = (hit.children || []).find((c) => c.tab && c.tab === currentTab.value)
    if (sub) return [hit.group, hit.title, sub.title]
  }
  // 命中的是子项：返回 [分组, 父项, 子项]
  const isChild = ALL_MENUS.some((m) => (m.children || []).some((c) => c.title === title))
  if (isChild) {
    const parent = ALL_MENUS.find((m) => (m.children || []).some((c) => c.title === title))
    const child = parent.children.find((c) => c.title === title)
    // group 只挂在顶层模块上（子项没有），这里回到顶层取分组，否则面包屑第一段是空的
    const top = ALL_MENUS.find((m) => m.title === parent.title)
    return [top?.group, parent.title, child.label || title].filter(Boolean)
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

/**
 * 账号菜单（2026-12-02）：当前身份 / 我的组织 / 账号切换 / 退出。
 *
 * <p>账号切换只在本机 dev 构建里出现（`import.meta.env.DEV`）：允许添加任意账号并一键免密切换，
 * 演示时不用反复登出。清单存本机 localStorage（含密码，仅用于免密切换），
 * 生产包既不渲染这一组、也不读写这份清单。真正做多账号体系应走「切换需重新认证」，
 * 而不是在前端留口令。</p>
 */
const isDev = import.meta.env.DEV
const QUICK_ACCOUNTS_KEY = 'tcm:quickAccounts'
const DEFAULT_ACCOUNTS = [
  { username: 'admin', password: '123456', label: 'admin（管理员 · 默认组组长）' },
  /* 2026-12-03（用户：少了一个账号 auditor）：库里 audit-0001 一直是 active、默认组成员，
     演示「日志审计」要单独用它登录，默认清单里却漏了 */
  { username: 'auditor', password: '123456', label: 'auditor（组员）' },
  { username: 'zhangsan', password: '123456', label: 'zhangsan（组员）' },
  { username: 'lisi', password: '123456', label: 'lisi（组员）' }
]
const loadQuickAccounts = () => {
  if (!isDev) return []
  let saved = null
  try {
    const raw = JSON.parse(localStorage.getItem(QUICK_ACCOUNTS_KEY) || 'null')
    if (Array.isArray(raw) && raw.length) saved = raw
  } catch {
    // 存坏了就回默认清单，不影响登录
  }
  if (!saved) return DEFAULT_ACCOUNTS.map((a) => ({ ...a }))
  /* 2026-12-03：清单存在 localStorage 里，默认账号后加的这一条（auditor）不会自己出现 ——
     老浏览器一直停在旧的三条上。这里只「补缺」：已存的账号（含用户改过的密码）原样保留，
     缺的按默认顺序插进去，顺序与全新构建一致。 */
  const have = new Set(saved.map((a) => a.username))
  const missing = DEFAULT_ACCOUNTS.filter((a) => !have.has(a.username))
  if (!missing.length) return saved
  const order = new Map(DEFAULT_ACCOUNTS.map((a, i) => [a.username, i]))
  const merged = [...saved, ...missing].sort((a, b) => (order.get(a.username) ?? 99) - (order.get(b.username) ?? 99))
  try {
    localStorage.setItem(QUICK_ACCOUNTS_KEY, JSON.stringify(merged))
  } catch {
    // 写不进去也不影响本次会话使用
  }
  return merged
}
const quickAccounts = ref(loadQuickAccounts())
const persistQuickAccounts = () => {
  if (!isDev) return
  try {
    localStorage.setItem(QUICK_ACCOUNTS_KEY, JSON.stringify(quickAccounts.value))
  } catch {
    // 隐私模式写不进去：本次会话里仍可用，不阻断切换
  }
}

const accountDialog = ref(false)
const accountName = ref('')
const accountPwd = ref('')
const addingAccount = ref(false)

/** 用保存的账号登录并整页刷新（缓存里有上个账号的组织与数据，只换 token 会串） */
const switchAccount = async (account) => {
  try {
    const res = await loginApi({ username: account.username, password: account.password })
    userStore.setLogin(res.data)
    location.href = '/dashboard'
  } catch {
    ElMessage.error(`切换到「${account.username}」失败：密码可能已改，请在「添加账号」里重新保存`)
  }
}

const addAccount = async () => {
  const username = accountName.value.trim()
  const password = accountPwd.value
  if (!username || !password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  addingAccount.value = true
  try {
    const res = await loginApi({ username, password })
    const role = res.data?.role || '用户'
    const label = `${username}（${role}）`
    const idx = quickAccounts.value.findIndex((a) => a.username === username)
    if (idx >= 0) quickAccounts.value[idx] = { username, password, label }
    else quickAccounts.value.push({ username, password, label })
    persistQuickAccounts()
    ElMessage.success(`已添加 ${label}，正在切换`)
    userStore.setLogin(res.data)
    location.href = '/dashboard'
  } catch {
    ElMessage.error('登录失败，请检查用户名或密码')
  } finally {
    addingAccount.value = false
  }
}

const removeAccount = (username) => {
  quickAccounts.value = quickAccounts.value.filter((a) => a.username !== username)
  persistQuickAccounts()
}

const onAccountCommand = async (command) => {
  if (command === '__logout') {
    handleLogout()
    return
  }
  if (command === '__mine') {
    router.push('/my-org')
    return
  }
  if (command === '__addAccount') {
    accountName.value = ''
    accountPwd.value = ''
    accountDialog.value = true
    return
  }
  if (typeof command === 'string' && command.startsWith('acct:')) {
    const username = command.slice(5)
    const account = quickAccounts.value.find((a) => a.username === username)
    if (!account) {
      ElMessage.warning('账号已从清单移除，请重新添加')
      return
    }
    if (username === userStore.username) return
    await switchAccount(account)
  }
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
/* 同一条顶栏线上的文字必须同一基线：三处文字原先各用各的行盒（按钮内 span / 组织名 /
   账号名），实测底边差 1.4px。统一 20px 行高后，加上父级 align-items:center，
   文字底边严格对齐；而控件本身仍是 32px 高的命中区，不受影响。 */
.topbar .user :deep(.el-button) { font-family: inherit; }
.topbar .user :deep(.el-button span),
.topbar .user .org-switch__name,
.topbar .user .user-name,
.topbar .user .user-role {
  line-height: 32px;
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
/* 管理员：只读展示同一个组织标签，没有下拉、不可点，故不做悬停高亮 */
.org-switch--static,
.org-switch--static:hover {
  cursor: default;
  background: transparent;
  color: var(--nav-text);
}
.org-switch__caret {
  font-size: var(--fs-xs);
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
/* 通知的常驻状态点由 el-badge 的 is-dot 承担（有待办即常亮），这里不再自绘。 */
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
  padding: 0;
  border: 0;
  border-radius: 0;
  font-size: var(--fs-xs);
  color: var(--nav-text);                 /* 角色降成姓名后缀：比姓名弱一档，不再抢成一个徽标 */
  opacity: 0.72;
}
.user-role::before {
  content: '·';
  margin-right: 3px;
  opacity: 0.8;
}
/* 账号按钮：与组织切换同一触发器形态（32px 命中区、深色底浅色字、hover 浅底），
   内部仍用原来的 .user-name / .user-role 两个类，视觉与改造前一致，只是变成可点的 */
/* 2026-12-03（用户：不要这个圆圈）：账号按钮开头的「姓名首字圆片」整个去掉，
   姓名 + 角色直接起排。原先的 3px 左内边距是给圆片让位的，一并回到左右各 6px */
.account-btn {
  display: inline-flex;
  align-items: center;
  gap: var(--sp-2);
  min-height: 34px;
  padding: 0 var(--sp-2);
  margin: -4px 0;
  border: 1px solid transparent;
  border-radius: 999px;
  background: transparent;
  color: var(--nav-text);
  font: inherit;
  font-size: var(--fs-base);
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out),
              border-color var(--dur-fast) var(--ease-out);
}
.account-btn__text {
  display: flex;
  align-items: baseline;
  gap: 3px;
  min-width: 0;
  white-space: nowrap;                  /* 窄屏时宁可让姓名省略，也不许折成两行把顶栏顶高 */
}
.account-btn:hover {
  background: rgba(255, 255, 255, 0.1);
  border-color: rgba(255, 255, 255, 0.18);
}
/* el-dropdown 会给触发器挂 .el-tooltip__trigger，浏览器默认的蓝色 focus 描边落在深绿
   顶栏上很突兀。这里换成同色系浅描边 —— 键盘 Tab 过来仍然看得出焦点在哪 */
.account-btn:focus,
.account-btn:focus-visible {
  outline: none;
  background: rgba(255, 255, 255, 0.1);
  border-color: rgba(255, 255, 255, 0.18);
  box-shadow: 0 0 0 2px rgba(255, 255, 255, 0.28);
}
.account-btn:active {
  background: rgba(255, 255, 255, 0.16);
}
.account-btn__caret {
  opacity: 0.7;
  transition: transform var(--dur-fast) var(--ease-out);
}
.account-btn:hover .account-btn__caret {
  transform: rotate(180deg);
}
/* 首行「我是谁」用 el-dropdown-item 的 disabled 态即可（element-plus 自带弱化色）。
   不在这里叠自定义类：下拉菜单是 teleport 到 body 的，scoped 样式够不到它，
   写了也只是看着生效、实际不匹配 —— 上一版就这么踩过一次。 */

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
  /* 2026-12-02 三版（用户：三层信号、间距有节奏、折叠要动、长列表好扫）：
     176 宽是上一版实测值 —— 子项缩进 28 后 6 字标题仍有 40px 余量，不折行。 */
  width: 176px;
  background: var(--el-table-header-bg-color);
  border-right: 1px solid var(--line);
  flex-shrink: 0;
  overflow-y: auto;
  /* 滚到侧栏底部不把主内容一起带走 */
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: color-mix(in srgb, var(--ink) 18%, transparent) transparent;
}
aside::-webkit-scrollbar { width: 6px; }
aside::-webkit-scrollbar-thumb {
  background: color-mix(in srgb, var(--ink) 18%, transparent);
  border-radius: 3px;
}
aside::-webkit-scrollbar-track { background: transparent; }

.nav-toggle {
  display: none;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  margin-right: 2px;
  padding: 0;
  border: 0;
  border-radius: 6px;
  background: none;
  color: var(--ink);
  cursor: pointer;
}
.nav-toggle:hover { background: var(--ink-light); }

.menu {
  list-style: none;
  margin: 0;
  padding: 8px 0 24px;
}

/* ---------- 一、层级：字号 / 缩进 / 引导线三重信号 ---------- */
.nav-group + .nav-group { margin-top: 14px; }

/* 分组标题：静态标签（用户：「不要能收起和展开」），12px / 600 / .02em / 70% 墨色。
   不做 hover、不做焦点环 —— 它不是控件，点了不该有任何反应。 */
.group-title {
  display: flex;
  align-items: center;
  height: 34px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.02em;
  color: color-mix(in srgb, var(--ink) 70%, transparent);
  white-space: nowrap;
}

/* ---------- 引导线：子项被一根 1px 竖线串起来，归属一眼可见 ---------- */
.sub-list {
  margin-left: 10px;
  border-left: 1px solid color-mix(in srgb, var(--ink) 8%, transparent);
}

/* ---------- 二级：只跟路由走（2026-12-02 用户：删掉悬停展开/移开收起）----------
   进了这个模块才摊开子视图，切换模块时用 grid 行高过渡，不硬跳；
   不响应 hover —— 鼠标划过不该让菜单自己长出来再收回去。 */
.nav-kids {
  display: grid;
  grid-template-rows: 0fr;
  opacity: 0;
  /* 收起时连焦点一起收：只写 0fr + opacity 0 的话，里面的 .nav-sub 仍可 Tab 到，
     焦点环落在高度 0 的盒子里，看起来就是「Tab 跳了两下没反应」。 */
  visibility: hidden;
  transition:
    grid-template-rows 0.28s var(--ease-out),
    opacity 0.2s var(--ease-out),
    visibility 0s 0.2s;
}
.node.is-open .nav-kids {
  grid-template-rows: 1fr;
  opacity: 1;
  visibility: visible;
  /* 展开时先把可见性打开（0s 0s）再长高，否则前 0.2s 里内容仍不可见 */
  transition:
    grid-template-rows 0.28s var(--ease-out),
    opacity 0.2s var(--ease-out),
    visibility 0s 0s;
}
.kids-inner {
  min-height: 0;
  overflow: hidden;
}

/* ---------- 二、三、四：行节奏 + 三态 + 选中竖条 ---------- */
.nav-item,
.nav-sub {
  position: relative;
  display: flex;
  align-items: center;
  margin: 2px 8px 2px 0;
  border-radius: 0 6px 6px 0;
  text-decoration: none;
  white-space: nowrap;
  color: color-mix(in srgb, var(--ink) 88%, transparent);
  transition:
    background-color 0.18s var(--ease-out),
    color 0.18s var(--ease-out);
}
.nav-item {
  height: 34px;
  padding: 0 10px 0 18px;
  /* 2026-12-03 用户「字调大一点点」：13.5 / 12.5 各 +1（行高不动，34 / 32 的行盒够放） */
  font-size: 14.5px;
  font-weight: 450;
}
.nav-sub {
  height: 32px;
  padding: 0 10px 0 34px;
  font-size: 13.5px;
  color: color-mix(in srgb, var(--ink) 74%, transparent);
}
/* 竖条长出来：只动 transform，上下各留 6px 不顶满 */
.nav-item::before,
.nav-sub::before {
  content: '';
  position: absolute;
  left: 0;
  top: 6px;
  bottom: 6px;
  width: 2px;
  border-radius: 0 2px 2px 0;
  background: var(--ink);
  transform: scaleY(0);
  transform-origin: center;
  transition: transform 0.24s var(--ease-out);
}
/* 三态：只换底色与字色，不做位移（整列位移会「呼吸」，很廉价） */
.nav-item:hover,
.nav-sub:hover {
  background-color: color-mix(in srgb, var(--ink) 5%, transparent);
  color: var(--ink);
}
.nav-item:active,
.nav-sub:active {
  background-color: color-mix(in srgb, var(--ink) 9%, transparent);
  transition-duration: 0.1s;
}
.nav-item.is-active,
.nav-sub.is-active {
  background-color: color-mix(in srgb, var(--ink) 8%, transparent);
  color: var(--ink);
  font-weight: 600;
}
.nav-item.is-active::before,
.nav-sub.is-active::before { transform: scaleY(1); }
/* 焦点环画在项内部，不会被侧栏裁掉一半 */
.nav-item:focus-visible,
.nav-sub:focus-visible {
  outline: 2px solid var(--ink);
  outline-offset: -2px;
}

/* ---------- 八、窄屏（<1024）：侧栏变抽屉 ----------
   破掉 .app-shell 的 1024 最小宽，否则 390 档整页横向滚动，抽屉根本出不来。 */
@media (max-width: 1023px) {
  .app-shell { min-width: 0; }
  .nav-toggle { display: inline-flex; }
  /* 顶栏在窄屏只留得下标题：英文副题收起，中文标题超长省略，别把整页撑出横向滚动 */
  .brand {
    flex: 1 1 auto;
    min-width: 0;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
    font-size: 14px;
    letter-spacing: 0;
  }
  .brand em { display: none; }
  .topbar .user { gap: 4px; }
  /* 表格类内容自己在 main 里横滚，文档层不再溢出一整条 */
  main { overflow-x: auto; }
  aside {
    position: fixed;
    top: 52px;
    bottom: 0;
    left: 0;
    z-index: 1200;
    width: 240px;
    transform: translateX(-100%);
    transition: transform 0.3s var(--ease-out);
    box-shadow: 0 12px 32px rgba(38, 32, 24, 0.18);
    -webkit-tap-highlight-color: transparent;
  }
  aside.is-drawer-open { transform: translateX(0); }
  /* 拇指点得准：行高加到 44 */
  .nav-item, .nav-sub { height: 44px; }
  .nav-sub { font-size: 13px; }
  .group-title { height: 40px; }
  .nav-scrim {
    position: fixed;
    inset: 52px 0 0 0;
    z-index: 1190;
    background: rgba(0, 0, 0, 0.28);
    animation: scrim-in 0.2s var(--ease-out);
    -webkit-tap-highlight-color: transparent;
  }
}
@media (min-width: 1024px) {
  .nav-scrim { display: none; }
}
@keyframes scrim-in {
  from { opacity: 0; }
  to { opacity: 1; }
}

main {
  flex: 1;
  min-width: 0;
  /* 长页内部滚动：main 铺满整宽，滚动条贴窗最右（不再因内容居中而偏左）；
     文档层不出现滚动条 → 通栏且切页不偏移 */
  overflow-y: auto;
  padding: var(--sp-4) 20px 16px;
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

/* ===== 账号快速切换（仅本机开发构建）===== */
.acct-cur {
  margin-left: 4px;
  color: var(--text-sub);
  font-size: var(--fs-xs);
}
.acct-note {
  margin-top: -2px;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-sub);
}
.acct-list {
  max-height: 180px;
  overflow-y: auto;
}
.acct-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 0;
  font-size: var(--fs-sm);
}
.acct-name {
  color: var(--ink);
}
</style>



