import { defineStore } from 'pinia'
import { getMyOrg, listMyOrgs, switchOrg as switchOrgApi } from '@/api/org'

/**
 * 登录态（阶段2 起带组织上下文）。
 *
 * <p>orgId / orgRole / status 随登录带出，<b>仅供前端渲染</b>
 * （菜单、引导页文案）；服务端每请求由 JwtInterceptor 重新解析组织，
 * 客户端改 localStorage 无效 —— 不要在这里做任何鉴权逻辑。</p>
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
    orgs: [],
    // 词典 / 质控规则的写授权位：后端下发，默认 false（无授权时前端不显示写入口）
    canWriteDictionary: localStorage.getItem('canWriteDictionary') === '1',
    canWriteQcRules: localStorage.getItem('canWriteQcRules') === '1'
  }),

  getters: {
    isAdmin: (s) => s.role === '管理员',
    hasOrg: (s) => !!s.orgId && s.orgId !== '',
    isOrgOwner: (s) => s.orgRole === 'owner',
    /**
     * 词典维护权限（2026-11-18 精简方案）：只有管理员与组织所有者能写。
     *
     * 原「被授权位 canWriteDictionary」不再作为词典写入口 —— 组员一律只读。
     * 该字段本身保留（登录接口仍返回、已落 localStorage），继续供别的功能使用，
     * 这里只把"词典能不能改"的口径收紧成两档。
     */
    canManageDictionary: (s) => s.role === '管理员' || s.orgRole === 'owner',
    // 词典写入口：管理员 / 所有者 / 被授权成员
    canWriteDictionaryEntry: (s) =>
      s.role === '管理员' || s.orgRole === 'owner' || s.canWriteDictionary,
    // 质控规则写入口：管理员 / 所有者 / 被授权成员
    canWriteQcRulesEntry: (s) =>
      s.role === '管理员' || s.orgRole === 'owner' || s.canWriteQcRules
  },

  actions: {
    setLogin({ token, username, role, menus, orgId = '', orgRole = '', status = '',
      canWriteDictionary = false, canWriteQcRules = false }) {
      this.token = token
      this.username = username || ''
      this.role = role
      this.menus = menus || []
      this.orgId = orgId || ''
      this.orgRole = orgRole || ''
      this.status = status || ''
      this.canWriteDictionary = !!canWriteDictionary
      this.canWriteQcRules = !!canWriteQcRules
      localStorage.setItem('token', this.token)
      localStorage.setItem('username', this.username)
      localStorage.setItem('role', this.role)
      localStorage.setItem('menus', JSON.stringify(this.menus))
      localStorage.setItem('orgId', this.orgId)
      localStorage.setItem('orgRole', this.orgRole)
      localStorage.setItem('status', this.status)
      localStorage.setItem('canWriteDictionary', this.canWriteDictionary ? '1' : '0')
      localStorage.setItem('canWriteQcRules', this.canWriteQcRules ? '1' : '0')
    },
    /**
     * 28.20：向服务端重取组织上下文与两个写授权位。
     *
     * <p>登录时把权限快照进了 localStorage，owner 之后改你的权限 / 把你移出组织，
     * 本机在重新登录前一直显示旧状态 —— 连刷新页面也不行。进主框架时调一次即可让刷新生效。
     * 纯体验修正，不是鉴权：失败（含无 token）就保持原状，服务端每请求仍会重新解析组织。</p>
     */
    async refreshOrg() {
      try {
        const res = await getMyOrg()
        const data = res.data || {}
        this.orgId = data.org?.id || ''
        this.orgRole = data.myRole || ''
        this.canWriteDictionary = !!data.canWriteDictionary
        this.canWriteQcRules = !!data.canWriteQcRules
        localStorage.setItem('orgId', this.orgId)
        localStorage.setItem('orgRole', this.orgRole)
        localStorage.setItem('canWriteDictionary', this.canWriteDictionary ? '1' : '0')
        localStorage.setItem('canWriteQcRules', this.canWriteQcRules ? '1' : '0')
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
      this.canWriteDictionary = false
      this.canWriteQcRules = false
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