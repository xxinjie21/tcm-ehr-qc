<template>
  <section class="panel">
    <!-- 面板标题用 h2，与页面级 h1 构成标题层级-->
    <h2 v-if="title || $slots.header" class="panel-hd">
      <slot name="header">{{ title }}</slot>
    </h2>
    <div class="panel-bd">
      <slot />
    </div>
  </section>
</template>

<script setup>

/**
 * 组件：面板卡容器（全站卡片统一外框）。
 * 区域：标题区（标题 / 说明 / 右侧操作插槽）+ 内容插槽。
 * 接口：无。
 * 流程：父组件用 props 与插槽组合内容，卡片自身不做业务。
 * 边界：高度由父级内容决定，不强制等高，避免出现大片空白。
 */

// 通用面板容器：统一标题样式与内边距；标题可用 header 插槽覆盖（如放操作按钮）
defineProps({
  title: { type: String, default: '' }
})
</script>

<style scoped>
.panel {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  /* P2-2（标准化质量报告审查）：原 14px 不在 4/8/12/16/24 五档内 ——
     收敛到 --sp-3，与页面级区块间距（.kpi-row 等）同一档 */
  margin-bottom: var(--sp-3);
  transition: box-shadow var(--dur-fast) var(--ease-out);
}
/* hover 只给阴影，**不要** translateY：
 * transform 会让 .panel 成为 position:fixed 后代的包含块 —— 面板内的
 * el-dialog / el-tooltip / el-select 下拉（遮罩与弹层）会被限制在这个面板的
 * 方框内（表现为「被方框截断」），且鼠标在面板内移动时 hover 反复求值，
 * 包含块随之变化 → 弹层跳位 → 看起来就是闪屏。
 * box-shadow 不参与布局，也不会创建包含块，纯绘制，安全。 */
.panel:hover {
  box-shadow: var(--shadow-hover);
}
.panel-hd {
  margin: 0;
  padding: var(--sp-3) var(--sp-4);
  border-bottom: 1px solid var(--el-border-color-lighter);
  /* F4：标题此前用 --fs-base，与卡片内正文完全同号，层级只靠字重与竖条区分。
     --fs-title 令牌自定义以来几乎闲置（全站仅 2 个节点在用），此处真正启用。 */
  font-size: var(--fs-title);
  font-weight: bold;
  color: var(--ink);
  display: flex;
  align-items: center;
  gap: var(--hd-bar-gap);
}
/* 标题左侧的竖条装饰：取值全部来自 theme.css 的 --hd-bar-*，与其它三处标题同源 */
.panel-hd::before {
  content: '';
  flex: none;
  width: var(--hd-bar-w);
  height: var(--hd-bar-h);
  border-radius: var(--hd-bar-r);
  background: var(--ink-mid);
  /* 汉字字身的视觉重心比 flex 行盒中线低约 1px：条子跟着下移 1px 才「贴着字」，
     否则它会像一样浮在标题上方 */
  transform: translateY(var(--hd-bar-nudge));
}
.panel-bd {
  padding: var(--sp-4);
}
</style>
