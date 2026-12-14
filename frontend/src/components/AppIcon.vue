<template>
       <!-- 全站唯一的矢量图标出口。
       图标不用字体字形：「› ▾ ← ▸ ▾」这类字符会吃字体基线、不同系统下粗细/倾角漂移，
       在高分屏上还会糊。这里收一份 24×24 / stroke 1.6 的线条图标集，
       路径沿用 MainLayout 铃铛/组织、Governance 步骤箭头的同一套线条语言，
       需要新图标时先在这里加，不再往页面里塞字符。 -->
  <svg
    class="app-icon"
    :class="`app-icon--${name}`"
    :width="size"
    :height="size"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    :stroke-width="strokeWidth"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
    focusable="false"
  >
    <template v-if="name === 'chevron-right'">
      <path d="m9 5.5 6.5 6.5-6.5 6.5" />
    </template>
    <template v-else-if="name === 'chevron-down'">
      <path d="m5.5 9 6.5 6.5 6.5-6.5" />
    </template>
    <template v-else-if="name === 'arrow-left'">
      <path d="M19.5 12h-15" />
      <path d="m10.5 6.5-5.5 5.5 5.5 5.5" />
    </template>
    <template v-else-if="name === 'arrow-right'">
      <path d="M4.5 12h13" />
      <path d="m12.8 7 5.2 5-5.2 5" />
    </template>
    <template v-else-if="name === 'search'">
      <circle cx="10.8" cy="10.8" r="6.3" />
      <path d="m15.6 15.6 4 4" />
    </template>
    <template v-else-if="name === 'refresh'">
      <path d="M20 11a8 8 0 1 0-2.2 6.5" />
      <path d="M20 4.5v6h-6" />
    </template>
    <template v-else-if="name === 'download'">
      <path d="M12 3.5v11" />
      <path d="m7.5 10.5 4.5 4.5 4.5-4.5" />
      <path d="M4.5 19.5h15" />
    </template>
    <template v-else-if="name === 'upload'">
      <path d="M12 20.5v-11" />
      <path d="m7.5 13.5 4.5-4.5 4.5 4.5" />
      <path d="M4.5 4.5h15" />
    </template>
    <template v-else-if="name === 'play'">
      <path d="M8 5.2v13.6a.6.6 0 0 0 .9.5l10.7-6.8a.6.6 0 0 0 0-1L8.9 4.7a.6.6 0 0 0-.9.5Z" />
    </template>
    <template v-else-if="name === 'plus'">
      <path d="M12 5v14" />
      <path d="M5 12h14" />
    </template>
    <template v-else-if="name === 'info'">
      <circle cx="12" cy="12" r="8.5" />
      <path d="M12 11v5.5" />
      <path d="M12 7.8h.01" />
    </template>
    <template v-else-if="name === 'close'">
      <path d="m6.5 6.5 11 11" />
      <path d="m17.5 6.5-11 11" />
    </template>
    <template v-else-if="name === 'check'">
      <path d="m5 12.5 4.8 4.8 9.2-10" />
    </template>
    <template v-else-if="name === 'trash'">
      <path d="M4.5 7h15" />
      <path d="M9.5 7V4.8h5V7" />
      <path d="M6.8 7l.9 12.2h8.6l.9-12.2" />
    </template>
  </svg>
</template>

<script setup>

/**
 * 组件：内置图标（全站复用）。
 * 区域：按 name 渲染对应 SVG 路径。
 * 接口：无。
 * 流程：父组件传 name / size / stroke → 输出内联 SVG。
 * 边界：未知名回退默认图标，不抛错。
 */

defineProps({
  // 见上方路径表；传不认识的 name 会渲染空 svg（不报错，便于渐进替换）
  name: { type: String, required: true },
  size: { type: [Number, String], default: 16 },
  strokeWidth: { type: [Number, String], default: 1.6 }
})
</script>

<style scoped>
.app-icon {
  display: inline-block;
  vertical-align: -2px;
  flex: none;
}
</style>
