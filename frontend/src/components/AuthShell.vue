<!-- 登录 / 注册共用外壳：左侧品牌区，右侧默认插槽承载表单；窄屏折叠品牌区。 -->
<template>
  <div class="auth-page">
    <div class="auth-shell">
      <aside class="auth-brand">
        <div class="ornament"></div>
        <h2>中医电子病历<br>智能结构化与数据质量控制</h2>
        <div class="en">把病历里的写法换成标准词<br>并自动打分查质量</div>
        <div class="auth-flow" aria-label="系统处理流程">
          <span><b>01</b>录入病历</span><i aria-hidden="true"></i>
          <span><b>02</b>换成标准词</span><i aria-hidden="true"></i>
          <span><b>03</b>打分查质量</span>
        </div>
        <div class="ver">v1.0 · 2026-11</div>
      </aside>
      <section class="auth-form">
        <slot />
      </section>
    </div>
    <div class="copyright">© 2026 课程设计</div>
  </div>
</template>

<script setup>

/**
 * 组件：登录 / 注册外壳（页面 /login、/register）。
 * 区域：左侧品牌与能力点、右侧表单插槽、底部说明。
 * 接口：无，表单请求由页面自身发起。
 * 流程：纯布局容器，默认插槽承载页面表单。
 * 边界：窄屏折叠左侧品牌区，只保留表单。
 */

// 登录 / 注册共用外壳：
// 左品牌区（细线墨点装饰 / 系统名 / 中文副题 / 版本）+ 右表单区（默认插槽）+ 底部版权行。
// 样式不设 scoped：外壳需要同时作用到插槽内容（各页的表单），
// 但所有选择器都收敛在 .auth-page / .auth-shell 命名空间下，不污染全局。
</script>

<style>
.auth-page {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 32px 20px var(--sp-5);
  /* 宣纸底 + 极淡墨点纹理（内联 SVG，非 CSS 渐变） */
  background-color: var(--paper);
  background-image: url("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='18' height='18'><circle cx='1' cy='1' r='0.9' fill='%232f4639' fill-opacity='0.05'/></svg>");
}

.auth-shell {
  width: 100%;
  max-width: 900px;
  display: flex;
  background: var(--cmp-auth-bg);
  border: 1px solid var(--line);
  min-height: 470px;
  box-shadow: 0 18px 50px rgba(47, 70, 57, 0.08);
  transition: box-shadow 180ms ease-out;
}
.auth-shell:hover {
  box-shadow: 0 22px 60px rgba(47, 70, 57, 0.12);
}

/* ===== 左品牌区 ===== */
.auth-brand {
  width: 360px;
  flex-shrink: 0;
  background: var(--ink-light);
  border-right: 1px solid var(--line);
  padding: 56px 36px;
  display: flex;
  flex-direction: column;
  position: relative;
  overflow: hidden;
}
/* 左品牌区的缓慢呼吸装饰：一圈淡赭石环 + 一个浮动墨点。
   只做装饰，不承载状态；prefers-reduced-motion 下由全局规则统一停掉。 */
.auth-brand::before {
  content: '';
  position: absolute;
  width: 180px;
  height: 180px;
  right: -68px;
  bottom: 52px;
  border: 1px solid rgba(150, 113, 79, 0.20);
  border-radius: 50%;
  pointer-events: none;
  animation: auth-ring 6s ease-in-out infinite;
}
.auth-brand::after {
  content: '';
  position: absolute;
  width: 7px;
  height: 7px;
  right: 22px;
  bottom: 134px;
  border-radius: 50%;
  background: var(--ochre);
  opacity: 0.45;
  pointer-events: none;
  animation: auth-dot 4s ease-in-out infinite;
}
@keyframes auth-ring {
  0%, 100% { transform: scale(1); opacity: 0.55; }
  50% { transform: scale(1.08); opacity: 0.9; }
}
@keyframes auth-dot {
  0%, 100% { transform: translateY(0); }
  50% { transform: translateY(-10px); }
}
.auth-brand .ornament {
  width: 44px;
  height: 1px;
  background: var(--ink);
  opacity: 0.5;
  position: relative;
  margin-bottom: 28px;
}
.auth-brand .ornament::after {
  content: '';
  position: absolute;
  right: -7px;
  top: -2.5px;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--ink);
  opacity: 0.5;
}
.auth-brand h2 {
  font-size: var(--fs-page);
  line-height: 1.6;
  color: var(--ink);
  letter-spacing: 1px;
  white-space: nowrap;
}
.auth-brand .en {
  margin-top: var(--sp-3);
  font-size: var(--fs-xs);
  line-height: 1.75;
  color: var(--ochre-text);
  letter-spacing: 1.2px;
  text-transform: uppercase;
}
.auth-brand .ver {
  margin-top: auto;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  letter-spacing: 0.5px;
}
/* 三步流程条：让答辩现场一眼看懂系统做什么，同时给登录页增加层级。 */
.auth-flow {
  margin-top: var(--sp-4);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.auth-flow span {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
}
.auth-flow b {
  min-width: 26px;
  padding: 2px 6px;
  border-radius: 999px;
  background: var(--ochre-light);
  font-size: var(--fs-xs);
  font-weight: 600;
  line-height: 1.4;
  text-align: center;
  letter-spacing: 1px;
  color: var(--ochre-text);
}
.auth-flow i {
  display: block;
  width: 1px;
  height: 9px;
  margin-left: 7px;
  background: var(--line-strong);
  animation: flow-pulse var(--dur-slow) var(--ease-in-out) infinite alternate;
}
@keyframes flow-pulse {
  from { opacity: 0.3; }
  to { opacity: 1; }
}
/* 品牌区与表单区分工入场：先看到标题，再看到流程与输入框。 */
.auth-brand > *,
.auth-form > * {
  animation: auth-rise var(--dur-slow) var(--ease-out) both;
}
.auth-brand > :nth-child(2) { animation-delay: 40ms; }
.auth-brand > :nth-child(3) { animation-delay: 90ms; }
.auth-brand > :nth-child(4) { animation-delay: 140ms; }
.auth-form > :nth-child(2) { animation-delay: 60ms; }
.auth-form > :nth-child(3) { animation-delay: 110ms; }
@keyframes auth-rise {
  from { opacity: 0; transform: translateY(8px); }
  to { opacity: 1; transform: none; }
}

/* ===== 右表单区 ===== */
.auth-form {
  flex: 1;
  padding: 52px 56px;
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.auth-form h3 {
  position: relative;
  display: inline-block;
  font-size: var(--fs-title);
  color: var(--ink);
  letter-spacing: 1px;
}
.auth-form h3::after {
  content: '';
  position: absolute;
  left: 0;
  bottom: -8px;
  width: 36px;
  height: 2px;
  border-radius: 2px;
  background: var(--ochre);
}
.auth-form .hint {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin: var(--sp-2) 0 var(--sp-5);
}

/* 表单控件对齐原型（覆盖 Element Plus 默认间距） */
.auth-form .el-form-item {
  margin-bottom: var(--sp-4);
}
.auth-form .el-form-item__label {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  letter-spacing: 0.5px;
  padding-bottom: var(--sp-1);
  line-height: 1.5;
}
.auth-submit {
  width: 100%;
  letter-spacing: 4px;
  margin-top: 6px;
  transition: transform 180ms ease-out, box-shadow 180ms ease-out;
}
.auth-submit:hover:not(.is-loading) {
  transform: translateY(-1px);
  box-shadow: 0 8px 18px rgba(61, 90, 76, 0.18);
}
.auth-switch {
  margin-top: var(--sp-4);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
/* 切换链接（「没有账号？立即注册」）：可点区只有 48×18 太薄（I4-3）。
   inline-block + 内边距把点击区撑到 ≥28px 高，负外边距把撑开的尺寸原样收回，
   行高/段落布局一行不变（否则这行文字会把上下间距顶开）。
   下边框仍只留 1px 下内边距：换掉整段 padding 的话，下划线会离文字 5px、不再贴字。 */
.auth-switch a {
  display: inline-block;
  padding: 5px 4px 1px;
  margin: -5px -4px -1px;
  color: var(--ink-mid);
  text-decoration: none;
  border-bottom: 1px solid var(--line);
}

/* U13：演示账号提示（登录页底部小字） */
.auth-demo {
  margin-top: auto;
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface-sub);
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
  border: 1px solid var(--line);
  border-left: 3px solid var(--ochre);
  background: var(--ochre-light);
  padding: var(--sp-2) var(--sp-3);
  font-size: var(--fs-xs);
  color: var(--ochre-ink);
  margin: 0 0 var(--sp-4);
}

.copyright {
  margin-top: var(--sp-5);
  text-align: center;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  letter-spacing: 0.5px;
}

/* ===== 窄屏：不再把左品牌区压成顶部横条 =====
   品牌区是纯装饰内容，窄屏下直接隐去，让表单占满宽度；
   外壳同步去掉边框与底色，避免出现「空壳套表单」的观感。 */
@media (max-width: 900px) {
  .auth-brand {
    display: none;
  }
  .auth-shell {
    max-width: 480px;
    min-height: 0;
    border: none;
    background: transparent;
  }
  .auth-form {
    padding: var(--sp-5) var(--sp-1);
  }
  .auth-demo {
    margin-top: var(--sp-5);
  }
}
</style>
