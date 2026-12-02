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
// 换页转场：**不再安装 View Transition**（2026-12-02 批 2）。
// 整页快照在表格页上要捕获 300–800ms，观感是「点了没反应 → 突然整页换掉」，比没有动画更像卡死；
// 现在切页走的是零捕获的类名动画（MainLayout 调 reveal.js 的 staggerReveal 挂 .rv-in + 顶栏进程线）。
// utils/view-transition.js 保留不引 —— 将来 3.11 的 A 方案（共享元素，只捕获小区域）还要用它。
app.mount('#app')
