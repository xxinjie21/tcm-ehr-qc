<template>
  <svg class="run-beam" aria-hidden="true" focusable="false">
    <rect pathLength="100" />
  </svg>
</template>

<script setup>

/**
 * 组件：运行光束动效（批任务进度卡的视觉指示）。
 * 区域：沿卡片边缘流动的高光路径。
 * 接口：无。
 * 流程：父组件传 active → 控制动画启停。
 * 边界：非 active 静止；reduced-motion 下隐藏动效。
 */

/* 批 4-3（用户：流光换 SVG）：
   原来是用 ::after 沿 offset-path 巡边，offset-distance 的进度在圆角处不吃「路程」，
   右侧与底部会比左边慢半拍，看起来像错位。改成真描边：
   pathLength="100" 把周长归一成 100，stroke-dashoffset 从 100 到 0 就是匀速跑一圈，
   四条边 + 四个圆角同一个速度。挂载容器只需保留 data-run-beam 作为开关。 */
</script>

<style scoped>
.run-beam {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  overflow: visible;
  pointer-events: none;
  z-index: 3;
}
.run-beam rect {
  x: 1px;
  y: 1px;
  width: calc(100% - 2px);
  height: calc(100% - 2px);
  rx: var(--radius-md, 12px);
  fill: none;
  stroke: var(--ochre);
  stroke-width: 2;
  stroke-linecap: round;
  stroke-dasharray: 9 91;
  animation: run-beam 3.2s linear infinite;
}
@keyframes run-beam {
  from {
    stroke-dashoffset: 100;
  }
  to {
    stroke-dashoffset: 0;
  }
}
@media (prefers-reduced-motion: reduce) {
  .run-beam rect {
    animation: none;
    stroke-dasharray: none;
    stroke: transparent;
  }
}
</style>
