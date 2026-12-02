import { defineStore } from 'pinia'
import { getMyOrg, listMyOrgs, switchOrg as switchOrgApi } from '@/api/org'

/**
 * 登录态（阶段2 起带组织上下文）。
 *
 * <p>orgId / orgRole / status 随登录带出，<b>仅供前端渲染</b>
 * （菜单、引导页文案）；服务端每请求由 JwtInterceptor 重新解析组织，
 * 客户端改 localStorage 无效 —— 不要在这里做任何鉴权逻辑。</p>
 *
 * <p>2026-12-01：后端两个成员级授权位（can_write_dictionary / can_write_qc_rules）
 * 已从表与接口中删除，前端不再保存任何「权限快照」布尔值 ——
 * 写权限一律由下面的 getters 按 role / orgRole 现算，少一份会过期的东西。</p>
 */
export const useUserStore = defineStore('user', {
  state: () => ({
    token: localStorage.getItem('token') || '',
    // 用户名：右上角显示「这是谁」。只显示 role 的话两个管理员长得一模一样。
    username: localStorage.getItem('username') || '',
    role: localStorage.getItem('role') || '',
    menus: JSON.parse(localStorage.getItem('menus') || '[]'),
    orgId: localStorage.getItem('orgId') || '',
    orgRole: localStorage.getItem('orgRole') || '',
    status: localStorage.getItem('status') || '',
    // 多组织：当前用户所属的所有 active 组织（含 current 标记），供右上角切换下拉
    orgs: []
  }),

  getters: {
    isAdmin: (s) => s.role === '管理员',
    hasOrg: (s) => !!s.orgId && s.orgId !== '',
    isOrgOwner: (s) => s.orgRole === 'owner',
    /**
     * 词典写入权限**分两层**（2026-12-01 与后端 requireDictWrite 对齐）：
     *
     * <ul>
     *   <li>{@code base}（系统默认词典，影响全部组织）→ 只认系统管理员；</li>
     *   <li>{@code org}（组内词典，本组业务词表）→ 只认本组组长。</li>
     * </ul>
     *
     * 原写法把「管理员」与「组长」并成一个 canManageDictionary，
     * 于是一个在自己不是组长的组织里切换过去的管理员也照样看到编辑/删除按钮，
     * 而后端已收紧为 403 —— 前端必须按目标层分开判断，不能再用一个布尔糊过去。
     */
    canWriteBaseDict: (s) => s.role === '管理员',
    canWriteOrgDict: (s) => s.orgRole === 'owner',
    /** 是否存在任一层可写：给「词典导入」这类页面级入口用，具体写哪层再按层判断 */
    canManageDictionary: (s) => s.role === '管理员' || s.orgRole === 'owner',
    /** 词典写入口：管理员 / 本组组长。组员一律只读，没有授权位可开。 */
    canWriteDictionaryEntry: (s) => s.role === '管理员' || s.orgRole === 'owner',
    /**
     * 质控规则写入口：只认本组组长。
     * 规则按组织一行（qc_rules.org_id），管理员在本组不是组长时同样不能改。
     */
    canWriteQcRulesEntry: (s) => s.orgRole === 'owner',
    /**
     * 菜单名集合（父项 + 子项都摊平），给「这张卡能不能点进去」这类判断用。
     *
     * <p>2026-12-02 修：批次 17 起 menus 已经是**树**（{title, path, children}），
     * 首页待办卡却还在用 `menus.includes('人工复核')` 直接比字符串 ——
     * 对着一堆对象比字符串永远 false，于是一条待办都点不进去，
     * 全都弹「不在你的菜单里，不可访问」。</p>
     */
    menuTitles: (s) => {
      const out = new Set()
      const walk = (list) => {
        for (const m of list || []) {
          const t = typeof m === 'string' ? m : m?.title
          if (t) out.add(t)
          if (m && Array.isArray(m.children)) walk(m.children)
        }
      }
      walk(s.menus)
      return out
    }
  },

  actions: {
    setLogin({ token, username, role, menus, orgId = '', orgRole = '', status = '' }) {
      this.token = token
      this.username = username || ''
      this.role = role
      this.menus = menus || []
      this.orgId = orgId || ''
      this.orgRole = orgRole || ''
      this.status = status || ''
      localStorage.setItem('token', this.token)
      localStorage.setItem('username', this.username)
      localStorage.setItem('role', this.role)
      localStorage.setItem('menus', JSON.stringify(this.menus))
      localStorage.setItem('orgId', this.orgId)
      localStorage.setItem('orgRole', this.orgRole)
      localStorage.setItem('status', this.status)
      // 旧版本写入过这两个键，清掉避免长期残留在用户浏览器里
      localStorage.removeItem('canWriteDictionary')
      localStorage.removeItem('canWriteQcRules')
    },
    /**
     * 28.20：向服务端重取组织上下文。
     *
     * <p>登录时把角色快照进了 localStorage，owner 之后把你移出组织 / 转让组长，
     * 本机在重新登录前一直显示旧状态 —— 连刷新页面也不行。进主框架时调一次即可让刷新生效。
     * 纯体验修正，不是鉴权：失败（含无 token）就保持原状，服务端每请求仍会重新解析组织。</p>
     */
    async refreshOrg() {
      try {
        const res = await getMyOrg()
        const data = res.data || {}
        this.orgId = data.org?.id || ''
        this.orgRole = data.myRole || ''
        localStorage.setItem('orgId', this.orgId)
        localStorage.setItem('orgRole', this.orgRole)
      } catch {
        // 保持登录时的快照
      }
    },
    // 多组织：拉取我所属的所有 active 组织（进主框架时调一次，与 refreshOrg 同时机）
    async loadOrgs() {
      try {
        const res = await listMyOrgs()
        this.orgs = res.data || []
      } catch {
        // 失败保持空，切换下拉降级为只显示当前组织
      }
    },

    // 多组织：切换到指定组织。成功后整页刷新，让各页数据按新组织重载
    // （各页缓存了旧组织的数据，不刷新会显示错组织的病历）。
    async switchOrg(id) {
      await switchOrgApi(id)
      await this.refreshOrg()
      await this.loadOrgs()
      location.reload()
    },

    logout() {
      this.token = ''
      this.username = ''
      this.role = ''
      this.menus = []
      this.orgId = ''
      this.orgRole = ''
      this.status = ''
      localStorage.removeItem('token')
      localStorage.removeItem('username')
      localStorage.removeItem('role')
      localStorage.removeItem('menus')
      localStorage.removeItem('orgId')
      localStorage.removeItem('orgRole')
      localStorage.removeItem('status')
      localStorage.removeItem('canWriteDictionary')
      localStorage.removeItem('canWriteQcRules')
    }
  }
})
