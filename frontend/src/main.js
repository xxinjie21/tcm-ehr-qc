import { createApp } from 'vue'
import { createPinia } from 'pinia'
// P4.1：不再全量注册 Element Plus、不再引 element-plus/dist/index.css；
// 组件/指令由 unplugin-vue-components 按需解析，命令式 API 的样式在此显式引一次。
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
import 'element-plus/theme-chalk/el-loading.css'
import './styles/theme.css'
// 动效层（2026-12-02）：指针微反馈 / 状态切换 / 加载与顶栏进度，全部只用
// transform·opacity·box-shadow，reduced-motion 下自动退出。必须在 theme.css 之后引，
// 才能压过主题里的同名过渡。
import './styles/motion.css'
import router from './router'
import App from './App.vue'
import { installViewTransition } from './utils/view-transition'
import { installMotionPreference } from './utils/motion-pref'
// 全站图标单一出口（2026-12-01）：页面里改用 <AppIcon name="…" />，
// 不再用「› ▾ ← ▸」字体字形。全局注册一次即可，页面无需逐个 import。
import AppIcon from './components/AppIcon.vue'

const app = createApp(App)
// 评审开关要在任何动效模块判断之前落地：?motion=1 强制播放、?motion=0 回到跟随系统
installMotionPreference()
app.component('AppIcon', AppIcon)
app.use(createPinia())
app.use(router)
// 换页转场（2026-12-02）：浏览器支持 View Transitions 才装，否则硬切 —— 不做替代动画
installViewTransition(router)
app.mount('#app')
