<template>
  <div class="auth-page">
    <div class="auth-shell">
      <aside class="auth-brand">
        <div class="brand-top">
          <div class="seal"><span>中</span><span>医</span></div>
          <div class="brand-name">
            TCM-EHR
            <small>质控平台</small>
          </div>
        </div>

        <div class="brand-main">
          <div class="ornament"></div>
          <h2>中医电子病历<br>智能结构化与<em>数据质量控制</em></h2>
          <p class="en">标准术语 · 自动评分 · 质量可追溯</p>

          <div class="brand-metrics">
            <div><b>9</b><span>类术语词表</span></div>
            <div><b>12</b><span>项质控规则</span></div>
            <div><b>3</b><span>级病历评级</span></div>
          </div>

          <div class="auth-flow" aria-label="系统处理流程">
            <span><b>01</b>录入病历</span>
            <i aria-hidden="true"></i>
            <span><b>02</b>换成标准词</span>
            <i aria-hidden="true"></i>
            <span><b>03</b>打分查质量</span>
          </div>
        </div>

        <div class="brand-foot">
          <span>v1.0 · 2026-11</span>
          <span>课程设计</span>
        </div>
      </aside>

      <section class="auth-form">
        <div class="auth-status"><i></i><span>服务运行正常</span></div>
        <div class="auth-form-inner">
          <slot />
        </div>
        <div class="copyright">© 2026 中医电子病历质控系统 · 数据仅用于课程演示</div>
      </section>
    </div>
  </div>
</template>

<script setup>
// 登录 / 注册共用外壳：左侧品牌区（印章标识 / 系统名 / 指标 / 三步流程 / 版本）
// + 右侧表单区（默认插槽，登录与注册表单照旧）+ 底部版权行。
// 样式不设 scoped：外壳需要同时作用到插槽内容（各页的表单），
// 但所有选择器都收敛在 .auth-page / .auth-shell 命名空间下，不污染全局。
// 本次改版只动结构与样式，插槽契约、类名（.auth-submit / .auth-switch /
// .auth-demo / .auth-role-tip）全部保留，Login.vue / Register.vue 的业务逻辑不受影响。
</script>

<style>
/* ========== 页面与整体骨架 ========== */
.auth-page {
  min-height: 100vh;
  /* 宣纸底 + 极淡墨点纹理（内联 SVG，非 CSS 渐变） */
  background-color: var(--paper);
  background-image: url("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='18' height='18'><circle cx='1' cy='1' r='0.9' fill='%232f4639' fill-opacity='0.05'/></svg>");
}

.auth-shell {
  min-height: 100vh;
  display: grid;
  grid-template-columns: clamp(340px, 38%, 520px) 1fr;
  background: var(--cmp-auth-bg);
}

/* ========== 左：品牌区 ==========
   深墨绿底 + 两枚缓慢漂移的墨晕 + 极淡颗粒，承担「这是什么系统」的第一印象。
   纯装饰层全部 pointer-events: none，不影响交互。 */
.auth-brand {
  position: relative;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  padding: 40px 40px 28px;
  color: #e8ece5;
  background-color: var(--ink);
  background-image:
    url("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='20' height='20'><circle cx='1' cy='1' r='0.8' fill='%23ffffff' fill-opacity='0.055'/><circle cx='11' cy='13' r='0.6' fill='%23000000' fill-opacity='0.05'/></svg>"),
    radial-gradient(120% 78% at 82% 4%, rgba(126, 158, 137, 0.24) 0%, rgba(126, 158, 137, 0) 58%),
    radial-gradient(90% 60% at 0% 100%, rgba(201, 169, 122, 0.20) 0%, rgba(201, 169, 122, 0) 66%),
    linear-gradient(158deg, #22342a 0%, #2f4639 52%, #37503f 100%);
}
.auth-brand::before {
  content: '';
  position: absolute;
  width: 420px;
  height: 420px;
  right: -170px;
  top: -140px;
  border-radius: 50%;
  pointer-events: none;
  background: radial-gradient(circle at 48% 48%, rgba(150, 180, 160, 0.20), rgba(150, 180, 160, 0) 70%);
  animation: brand-drift 20s ease-in-out infinite alternate;
}
.auth-brand::after {
  content: '';
  position: absolute;
  width: 300px;
  height: 300px;
  left: -140px;
  bottom: -120px;
  border-radius: 50%;
  pointer-events: none;
  background: radial-gradient(circle at 50% 50%, rgba(201, 169, 122, 0.16), rgba(201, 169, 122, 0) 72%);
  animation: brand-drift 24s ease-in-out infinite alternate-reverse;
}
@keyframes brand-drift {
  from { transform: translate(0, 0) scale(1); }
  to { transform: translate(-22px, 18px) scale(1.08); }
}

/* 顶部：方印 + 系统标识 */
.brand-top {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  gap: 14px;
}
.seal {
  width: 44px;
  height: 44px;
  flex-shrink: 0;
  border: 2px solid rgba(201, 169, 122, 0.8);
  border-radius: 4px;
  display: grid;
  grid-template-rows: 1fr 1fr;
  place-items: center;
  transform: rotate(-3deg);
  background: rgba(201, 169, 122, 0.10);
  box-shadow: inset 0 0 12px rgba(201, 169, 122, 0.14);
}
.seal span {
  font-family: 'Songti SC', 'SimSun', 'Noto Serif SC', serif;
  font-size: 14px;
  font-weight: 600;
  line-height: 1;
  letter-spacing: 1px;
  color: rgba(232, 214, 182, 0.95);
}
.brand-name {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-left: 14px;
  border-left: 1px solid rgba(255, 255, 255, 0.16);
  font-size: 11.5px;
  letter-spacing: 2.5px;
  line-height: 1.4;
  color: rgba(216, 223, 217, 0.75);
}
.brand-name small {
  font-size: 11px;
  letter-spacing: 2px;
  color: rgba(216, 223, 217, 0.50);
}

/* 中部：标题 / 指标 / 流程 */
.brand-main {
  position: relative;
  z-index: 2;
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 30px 0;
}
.ornament {
  position: relative;
  width: 40px;
  height: 1px;
  margin-bottom: 22px;
  background: rgba(255, 255, 255, 0.45);
}
.ornament::after {
  content: '';
  position: absolute;
  right: -7px;
  top: -2.5px;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.45);
}
.auth-brand h2 {
  font-family: 'Songti SC', 'SimSun', 'Noto Serif SC', serif;
  font-size: clamp(20px, 1.6vw, 24px);
  font-weight: 600;
  line-height: 1.7;
  letter-spacing: 1.5px;
  color: #f4f1e8;
  text-shadow: 0 2px 16px rgba(0, 0, 0, 0.16);
}
.auth-brand h2 em {
  font-style: normal;
  color: var(--ochre-glow, #c9a97a);
}
.auth-brand .en {
  margin-top: 14px;
  font-size: 11.5px;
  line-height: 1.75;
  letter-spacing: 1.2px;
  color: rgba(216, 223, 217, 0.55);
}

/* 指标条：给答辩现场一眼可见的系统体量 */
.brand-metrics {
  margin-top: 26px;
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  border: 1px solid rgba(255, 255, 255, 0.13);
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.045);
  overflow: hidden;
}
.brand-metrics > div {
  padding: 14px 6px 12px;
  text-align: center;
  border-right: 1px solid rgba(255, 255, 255, 0.10);
  transition: background 280ms ease;
}
.brand-metrics > div:last-child {
  border-right: none;
}
.brand-metrics > div:hover {
  background: rgba(201, 169, 122, 0.10);
}
.brand-metrics b {
  display: block;
  font-family: 'Songti SC', 'SimSun', 'Noto Serif SC', serif;
  font-size: 24px;
  font-weight: 600;
  line-height: 1.2;
  color: #f0e6d2;
  letter-spacing: 1px;
}
.brand-metrics span {
  display: block;
  margin-top: 5px;
  font-size: 11px;
  letter-spacing: 0.6px;
  color: rgba(216, 223, 217, 0.60);
}

/* 三步流程条 */
.auth-flow {
  margin-top: 24px;
  display: flex;
  flex-direction: column;
  font-size: 12.5px;
  color: rgba(232, 238, 232, 0.82);
}
.auth-flow span {
  display: flex;
  align-items: center;
  gap: 12px;
}
.auth-flow b {
  min-width: 30px;
  padding: 3px 7px;
  border: 1px solid rgba(201, 169, 122, 0.4);
  border-radius: 999px;
  background: rgba(201, 169, 122, 0.08);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.4;
  letter-spacing: 1px;
  text-align: center;
  color: var(--ochre-glow, #c9a97a);
}
.auth-flow i {
  display: block;
  width: 1px;
  height: 14px;
  margin-left: 17px;
  background: linear-gradient(180deg, rgba(201, 169, 122, 0.42), rgba(201, 169, 122, 0.06));
  animation: flow-pulse var(--dur-slow, 280ms) var(--ease-out, ease) infinite alternate;
}
@keyframes flow-pulse {
  from { opacity: 0.35; }
  to { opacity: 1; }
}

/* 底部版本行 */
.brand-foot {
  position: relative;
  z-index: 2;
  display: flex;
  justify-content: space-between;
  padding-top: 14px;
  border-top: 1px solid rgba(255, 255, 255, 0.10);
  font-size: 10.5px;
  letter-spacing: 1px;
  color: rgba(216, 223, 217, 0.38);
}

/* ========== 右：表单区 ========== */
.auth-form {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 0 56px;
  background-image:
    radial-gradient(90% 62% at 100% 0%, rgba(150, 113, 79, 0.10) 0%, rgba(150, 113, 79, 0) 62%),
    linear-gradient(175deg, #fffdf9 0%, #f8f5ec 100%);
}
.auth-status {
  position: absolute;
  top: 30px;
  right: 44px;
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 11.5px;
  letter-spacing: 0.5px;
  color: var(--text-sub-strong);
}
.auth-status i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #4d8b5f;
  box-shadow: 0 0 0 3px rgba(77, 139, 95, 0.14);
  animation: status-pulse 2.6s ease-in-out infinite;
}
@keyframes status-pulse {
  0%, 100% { box-shadow: 0 0 0 2px rgba(77, 139, 95, 0.12); }
  50% { box-shadow: 0 0 0 5px rgba(77, 139, 95, 0.06); }
}

/* 表单内容统一宽度并垂直居中，登录/注册共用 */
.auth-form-inner {
  width: 100%;
  max-width: 372px;
  flex: 1;
  margin: 0 auto;
  padding: 64px 0 40px;
  display: flex;
  flex-direction: column;
}

.auth-form h3 {
  position: relative;
  display: inline-block;
  font-family: 'Songti SC', 'SimSun', 'Noto Serif SC', serif;
  font-size: 26px;
  font-weight: 600;
  letter-spacing: 3px;
  color: var(--ink);
}
.auth-form h3::after {
  content: '';
  position: absolute;
  left: 0;
  bottom: -10px;
  width: 34px;
  height: 2px;
  border-radius: 2px;
  background: var(--ochre);
}
/* 副题兼分隔线 */
.auth-form .hint {
  margin: 16px 0 0;
  padding-bottom: 22px;
  border-bottom: 1px solid var(--line);
  font-size: 13px;
  line-height: 1.8;
  letter-spacing: 0.4px;
  color: var(--text-sub-strong);
}

/* 表单控件对齐（覆盖 Element Plus 默认间距） */
.auth-form .el-form {
  margin-top: 22px;
}
.auth-form .el-form-item {
  margin-bottom: var(--sp-4);
}
.auth-form .el-form-item__label {
  padding-bottom: 6px;
  font-size: 12px;
  line-height: 1.5;
  letter-spacing: 0.8px;
  color: var(--text-sub-strong);
}

/* 主按钮：墨绿渐变 + 悬停微抬 + 光泽扫过 */
.auth-submit {
  /* 同步覆盖 Element Plus 的按钮色变量：背景用自定义渐变，
     文字色必须走变量，否则深浅主题下按钮字会跟着 EP 预设走 */
  --el-button-text-color: #f5f1e6;
  --el-button-bg-color: transparent;
  --el-button-border-color: transparent;
  --el-button-hover-text-color: #ffffff;
  --el-button-hover-bg-color: transparent;
  --el-button-hover-border-color: transparent;
  --el-button-active-bg-color: transparent;
  --el-button-active-border-color: transparent;
  position: relative;
  overflow: hidden;
  width: 100%;
  height: 48px;
  margin-top: 8px;
  border: none !important;
  border-radius: 8px;
  font-size: 15px;
  letter-spacing: 6px;
  color: #f5f1e6 !important;
  background: linear-gradient(135deg, #3d5a4c 0%, #2f4639 62%, #284036 100%) !important;
  box-shadow: 0 6px 16px rgba(47, 70, 57, 0.20);
  transition: transform 200ms ease-out, box-shadow 220ms ease-out;
}
.auth-submit::before {
  content: '';
  position: absolute;
  top: 0;
  left: -60%;
  width: 45%;
  height: 100%;
  background: linear-gradient(100deg, transparent, rgba(255, 255, 255, 0.18), transparent);
  transform: skewX(-18deg);
  transition: left 600ms cubic-bezier(0.22, 0.61, 0.36, 1);
  pointer-events: none;
}
.auth-submit:hover::before {
  left: 120%;
}
.auth-submit:hover:not(.is-loading) {
  transform: translateY(-1px);
  box-shadow: 0 10px 22px rgba(47, 70, 57, 0.26);
}
.auth-submit:active:not(.is-loading) {
  transform: translateY(0);
}

/* 切换链接：保留原有 ≥28px 命中区处理，只换配色与下划线行为 */
.auth-switch {
  margin-top: auto;
  padding-top: 20px;
  font-size: 12.5px;
  letter-spacing: 0.4px;
  color: var(--text-sub-strong);
}
.auth-switch a {
  display: inline-block;
  padding: 5px 4px 1px;
  margin: -5px -4px -1px;
  color: var(--ochre-text);
  font-weight: 500;
  text-decoration: none;
  border-bottom: 1px solid var(--line);
  transition: border-color 200ms ease-out;
}
.auth-switch a:hover {
  border-bottom-color: var(--ochre);
}

/* 演示账号容器（登录页专用内容由 Login.vue 自行填充） */
.auth-demo {
  margin-top: 26px;
  padding: 14px 16px;
  border: 1px dashed #d9d2c1;
  border-radius: 10px;
  background: #faf8f1;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  line-height: 2;
}
.auth-demo b {
  color: var(--ink);
}
.auth-demo code {
  font-family: Consolas, monospace;
  color: var(--ochre-text);
}

/* 注册页：角色固定提示（替代 el-alert，与中式主题一致） */
.auth-role-tip {
  margin-top: 20px;
  padding: var(--sp-2) var(--sp-3);
  border: 1px solid var(--line);
  border-left: 3px solid var(--ochre);
  background: var(--ochre-light);
  font-size: var(--fs-xs);
  line-height: 1.8;
  color: var(--ochre-ink);
}
/* 注册页：可选「同时创建组织」折叠面板 */
.auth-form .org-collapse {
  margin-top: 16px;
  border-top: none;
  border-bottom: none;
}

.copyright {
  padding-bottom: 22px;
  text-align: center;
  font-size: 11px;
  letter-spacing: 0.8px;
  color: #a29b8c;
}

/* ========== 入场动效：先标题，再指标与输入框 ========== */
.brand-main > *,
.auth-form-inner > * {
  animation: auth-rise var(--dur-slow, 280ms) var(--ease-out, ease) both;
}
.brand-main > :nth-child(2) { animation-delay: 40ms; }
.brand-main > :nth-child(3) { animation-delay: 90ms; }
.brand-main > :nth-child(4) { animation-delay: 140ms; }
.auth-form-inner > :nth-child(2) { animation-delay: 60ms; }
.auth-form-inner > :nth-child(3) { animation-delay: 110ms; }
@keyframes auth-rise {
  from { opacity: 0; transform: translateY(8px); }
  to { opacity: 1; transform: none; }
}

/* ========== 响应式 ==========
   窄屏不再把品牌区压成横条：它是纯装饰内容，直接隐去，表单占满宽度；
   外壳同步去掉底色，避免「空壳套表单」的观感。 */
@media (max-width: 900px) {
  .auth-brand {
    display: none;
  }
  .auth-shell {
    grid-template-columns: 1fr;
  }
  .auth-form {
    padding: 0 28px;
  }
  .auth-status {
    top: 22px;
    right: 24px;
  }
  .auth-form-inner {
    padding: 52px 0 30px;
  }
  .auth-form h3 {
    font-size: 24px;
  }
}

/* 窗口偏矮时收紧品牌区，避免指标与流程被裁 */
@media (max-height: 720px) {
  .brand-main {
    padding: 16px 0;
  }
  .brand-metrics {
    margin-top: 18px;
  }
  .auth-flow {
    margin-top: 16px;
  }
  .auth-brand {
    padding: 28px 36px 20px;
  }
}
</style>
