<template>
  <!-- 病历检索筛选条：科室 / 就诊时间 / 导入时间 / 分级。**全站唯一的范围查询实现** ——
       P0-1：不另留 StatsFilter（仅首页看板在用，字段/宽度/自带查询重置都不一样），
       统一到这一个组件：相同功能只留一个组件模型，跨页位置与外形才可能一致。 -->
  <div class="range-filter" :class="{ 'is-compact': compact }">
    <!-- 编号检索：登记号与门诊号两列取「或」模糊匹配（后端 keyword，见 RecordFilter#andNoKeyword）。
         只给病历数据页开 —— 其它页的范围口径是「科室 / 时间 / 分级」，多一个输入框会挤掉日期列 -->
    <div v-if="showNoSearch" class="rf-item rf-item--no">
      <label>登记号</label>
      <el-input
        v-model="inner.keyword"
        aria-label="登记号或门诊号"
        placeholder="登记号 / 门诊号"
        clearable
      />
    </div>
    <div class="rf-item rf-item--dept">
      <label>科室</label>
      <el-select v-model="inner.department" aria-label="科室" placeholder="全部科室" clearable>
        <el-option v-for="d in departments" :key="d" :label="d" :value="d" />
      </el-select>
    </div>
    <div class="rf-item rf-item--date">
      <!-- 范围选择器内部是「两个 input」（起 / 止），因此**不用 label for 关联**：
           Element Plus 的 el-date-picker 会把 id prop 落到外层 wrapper div，
           而内部两个 input 用的是组件自生成的 inputId，label for 指不到它们，
           Chrome 会报「Incorrect use of <label for=FORM_ELEMENT>」。
           改用 aria-label：它是 Picker 的显式 prop（ariaLabel），范围分支会把它
           透传给 PickerRangeTrigger，后者用 useAttrs 把同一份 attrs 合并进
           「两个」input —— 所以这一行同时给起止两个框补上无障碍名称。 -->
      <label>就诊时间</label>
      <el-date-picker
        aria-label="就诊时间"
        v-model="inner.dateRange"
        type="daterange"
        value-format="YYYY-MM-DD"
        start-placeholder="开始"
        end-placeholder="截止"
      />
    </div>
    <div v-if="showImport" class="rf-item rf-item--import">
      <!-- 导入时间：与「就诊时间」是两个独立维度（后者筛 visit_time，本项筛 create_time），
           可同时设置、取交集。典型用法是刚导入一批数据后，点「今天」只看这批新数据。
           无障碍名称同样走 aria-label（Picker 会透传给起止两个 input），见上一处注释。 -->
      <label>导入时间</label>
      <div class="rf-import">
        <el-date-picker
          aria-label="导入时间"
          v-model="inner.importRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="开始"
          end-placeholder="截止"
        />
        <el-button @click="todayImport">今天</el-button>
      </div>
    </div>
    <div v-if="showGrade" class="rf-item rf-item--grade">
      <label>分级</label>
      <el-select v-model="inner.grade" aria-label="分级" placeholder="全部" clearable>
        <el-option label="合格" value="合格" />
        <el-option label="待复核" value="待复核" />
        <el-option label="无效" value="无效" />
      </el-select>
    </div>
  </div>
</template>

<script setup>

/**
 * 组件：范围筛选条（页面 /records、/review、/governance、/qc-check、/dashboard）。
 * 区域：科室下拉、接诊时间区间、导入时间区间、重置；按页面能力裁剪显示项。
 * 接口：GET /api/stats/departments（失败静默，允许手输）。
 * 流程：改任一项 → emit('change', 条件对象) → 父组件重新查询。
 * 边界：两个时间维度独立，各自两端齐全才生效；只给一端不生效；重置清空后再 emit。
 */

// 筛选条（受控组件）：自身不持有筛选状态，通过 v-model 与父组件同步；
// 科室候选来自后端 DISTINCT。
import { useDepartments } from '@/composables/useDepartments'
import { computed, onMounted, ref } from 'vue'

const props = defineProps({
  // 筛选值对象，字段：department / dateRange / grade / importRange。
  // 默认值给出完整空结构，父组件少传字段时子控件也不会取到 undefined。
  // importRange 筛的是「导入时间」（后端 records.create_time），dateRange 筛的是「就诊时间」。
  modelValue: {
    type: Object,
    default: () => ({ department: '', dateRange: null, grade: '', importRange: null })
  },
  // 是否显示「分级」选择器。清洗页传 false —— 清洗只作用于「质控合格」，
  // 分级对清洗没有意义，留着只会让用户以为能把整库都洗一遍。
  showGrade: {
    type: Boolean,
    default: true
  },
  // 是否显示「导入时间」。默认 true（病历数据 / Qc / 结构化解析 / 首页看板的标准化质量区都用）。
  // 首页看板的标准化质量区同样传 true —— 它的默认口径就是「今天导入」：importRange 下推
  // records.create_time，与 start/end（接诊时间）是两个独立维度、可同时生效。
  showImport: {
    type: Boolean,
    default: true
  },
  // 窄容器用的紧凑排布（结构化解析页把这条筛选放进了左栏卡片，内容宽约 450）。
  // 默认 false —— 整页宽度的那几个页面仍按单行排，不为这一处改掉它们的口径。
  compact: {
    type: Boolean,
    default: false
  },
  // 是否显示「登记号 / 门诊号」检索框。默认 false：
  // 只有病历数据页需要按编号定位单条记录，其余页面按范围查询，不需要这一列。
  showNoSearch: {
    type: Boolean,
    default: false
  }
})
const emit = defineEmits(['update:modelValue'])

// v-model 桥接：读直接透传 props，写立刻 emit 回父组件
// （不在本地复制一份状态，避免出现双份真相）
const inner = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

/** 「今天」快捷：把导入时间设成今天一整天，便于只看刚导进来的那批病历 */
const todayImport = () => {
  const d = new Date()
  const s = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  // 就地改 props.modelValue（与模板里 inner.xxx = 的写法同一路径）：
  // 不能走 inner.value = {...} —— 父组件用 const filters = reactive({...}) 接 v-model，
  // 整体赋值会编译成对 const 的赋值而抛错。父对象是 reactive，新键同样是响应式的。
  inner.value.importRange = [s, s]
// 只填时间、不要触发搜索：这里到此为止，不再 emit 任何「提交」事件。
  // 快捷按钮只负责把导入时间填成今天，查不查由用户按自己的「查 询」按钮决定 ——
  // 与「改科室/改日期不自动查」同一口径，避免只看一眼日期就把列表刷掉。
}

// U11：科室选项由后端动态获取（records.department DISTINCT），缓存收敛到 useDepartments
const { departments, reload } = useDepartments()
onMounted(reload)
</script>

<style scoped>
/* 单行筛选条：与页首 .scope-bar 同构（控件中线对齐、窄屏逐项换行），视觉令牌来自 theme.css */
.range-filter {
 /* 就诊时间 / 导入时间两个筛选框大小要一致，刚好放得下日期、别太长：
     两个 daterange 编辑器共用这一个宽度。12px 下该单元格每格需 78px，
     228 = 两个 82 的输入格 + 分隔与内边距，末尾留 ~4px 余量；再窄（220）就顶到边。 */
  --rf-range-w: 228px;
  /* 科室 / 分级两个下拉的宽度（上面那条规则在用）：全站同宽同长 */
  --rf-select-w: 160px;
  display: flex;
  gap: var(--sp-4);
 /* 取每个组件和文字的 y 轴中点对齐：底对齐 → 中线对齐。
     条内控件已不全是 32px（输入族 40 / 圆形按钮 32），底对齐会让按钮中线比控件低 4px。 */
  align-items: center;
 /* 默认 **不换行** —— flex-wrap:wrap 加各控件写死 px 时，2548 屏上
     仍会把「就诊时间」折到第二行（用户截图），1366 屏上又让日期框溢出压住「查 询」。
     现在：内部强制一行、每项按类型给固定宽度，日期框跟随自己的列宽（EP 的 350px 已
     在 theme.css 里统一收口）。真的放不下（≤1360）时整条由 .scope-bar 一起换行，
     而不是把单个控件挤到下一行。 */
  flex-wrap: nowrap;
  /* 可收缩但不伸展：宽度不足时优先让「日期区间」变窄，而不是把某个控件折到下一行；
     伸展到 1 1 auto 会把右侧按钮推到屏尾（中间空出上千像素）。 */
  flex: 0 1 auto;
  min-width: 0;
}
/* 每个筛选项：（用户批注「合并成同一行」）由「标签在上、控件在下」改成
   标签在左、控件在右，一条只有 32px 高（标签在上时要 18 + 间距 4 + 控件 32 = 54）。
   省下的竖向空间换横向：每项宽度把标签算进去，控件本身宽度不变。 */
.rf-item {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: var(--sp-2);
  flex: 0 0 auto;
  min-width: 0;
}
.rf-item--dept { flex: 0 0 auto; width: auto; min-width: 0; }
.rf-item--grade { flex: 0 0 auto; width: auto; min-width: 0; }
/* 日期区间：宽度交给编辑器自己定（固定 228），项宽 = 标签 + 间距 + 编辑器，不再按项压 */
.rf-item--date { flex: 0 0 auto; width: auto; }
/* 导入时间 = 标签 + 日期区间(228) + 「今天」按钮：52 + 8 + 228 + 8 + 60 = 356 */
.rf-item--import { flex: 0 1 356px; width: 356px; min-width: 300px; }
/* 编号检索：140 够放 10 位登记号，再长由输入框内滚动；
   与科室下拉同高（theme.css 里输入族统一 40px），同一行中线对齐 */
.rf-item--no :deep(.el-input) {
  flex: none;
  width: 140px;
  min-width: 0;
}
.rf-item .el-select,
.rf-item .el-date-editor,
.rf-item .el-input {
  width: 100%;
  min-width: 0;
  max-width: 100%;
}
/* 科室和分级的宽度调为一致，不要太长，项目所有都要对应修改：
   两个下拉共用 --rf-select-w，不各写一套（科室 196 / 分级 174 会宽度不一，
   批量解析页又被拉到半卡宽 ~450，同一个「全部」下拉三种长度）。
   这里只把「项」改成按内容定宽；控件本身 160 写在 theme.css（那条要 !important
   才压得住全局的 width:100%!important，放在 scoped 里同样会被压回去）。 */
.rf-item--dept .el-select,
.rf-item--grade .el-select {
  flex: none;
}
/* 两个日期区间编辑器同宽（就诊时间 / 导入时间长得一样）。
   ⚠️ 必须走 :deep() —— el-date-picker 的根节点带的是它自己的 scope id，
   不带本组件的 data-v，普通后代选择器在这里根本不命中（
   规则写了但计算宽度仍是 theme.css 给的 100%）。 */
.rf-item--date :deep(.el-date-editor),
.rf-import :deep(.el-date-editor) {
  flex: 0 0 var(--rf-range-w);
  width: var(--rf-range-w);
  min-width: 0;
  max-width: none;
}
/* 标签与控件同排：不再占一整行，也不再压 4px 间距。
   标签一律左对齐 —— 紧凑档 / 批量页把标签补齐到 52px 后，
   右对齐会让「科室」「分级」两个两字标签往后缩 26px，同一列里「科室」的字头比
   「就诊时间」的字头晚 26px 起笔，四条标签的左沿排不成一条竖线。左对齐后字头同起，
   控件起点仍由 52px 标签盒 + 6px 间距定死，控件列不受影响。 */
.rf-item label {
  display: block;
  flex: none;
  white-space: nowrap;
  text-align: left;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
 /* 取每个组件 y 轴中点对齐：13px 中文标签的字形墨迹中心
     天然比自身行盒中心低 0.51px，而 14px 的控件文字正好落在盒中心
     （4× 像素测量：标签 +0.51 / 下拉文字 0.00 / 日期占位 −0.50）。
     这里只抬标签 0.5px，让「标签墨迹中点」与「控件文字墨迹中点」重合；
     输入框内部的占位文字按要求不动。 */
  transform: translateY(-0.5px);
}
/* 导入时间：日期区间与「今天」按钮同一行，按钮与输入框同一中线（不再用 size="small"，
   否则 24px 的按钮混在同页 40px 控件里，与「控件大小必须一致」的口径冲突） */
.rf-import { display: flex; align-items: center; gap: var(--sp-2); min-width: 0; }
/* 宽度由上面那条共用规则给（和就诊时间同宽），这里只管按钮不参与伸缩 */
.rf-import .el-button { flex: none; }
/* 窄屏（≤1360）：允许换行，两个日期区间都保持同一固定宽度（不再拉满、
   也不再压到 60px 各一半 —— 用户要求两个框一样大且完整显示日期） */
@media (max-width: 1360px) {
  .range-filter { flex-wrap: wrap; }
  .rf-item--date { width: auto; max-width: none; }
  .rf-item--import { width: 356px; }
}

/* ===== 紧凑排布（compact）=====
   结构化解析页把筛选条放进了左栏「选择病历」卡片，内容宽约 450px。
   按整页宽度写死（180 + 300 + 300 + 140 + 间距 ≈ 950）时，放进窄栏直接溢出：
   日期框压到隔壁右栏卡片上、「分级」被挤出卡外、查询按钮掉到第二行 —— 用户报的
   「窗口大小调整时乱位」就是这个。
   这里换成两列网格：科室 / 分级并排，就诊时间与导入时间各占一整行，宽度全部跟随容器。 */
/* 排版好一点：列宽按内容定、上排两个下拉一左一右贴住卡片两沿，
   与批量解析页的同一套排法。1fr/1fr 时「科室」占左半格、「分级」钉在中线，
   两个 160 的下拉各自后面拖一大段空白，卡看着被切开。日期两行仍跨整行。 */
.range-filter.is-compact {
  display: grid;
  grid-template-columns: max-content max-content;
  justify-content: space-between;
  gap: var(--sp-2) var(--sp-3);
  align-items: center;
  flex: none;
  min-width: 0;
}
.range-filter.is-compact .rf-item { width: auto; min-width: 0; }
.range-filter.is-compact .rf-item--dept { grid-column: 1; grid-row: 1; justify-self: start; }
.range-filter.is-compact .rf-item--grade { grid-column: 2; grid-row: 1; justify-self: end; }
/* 日期区间若写死 width:300 / min-width:240，在窄栏里会把「开始、截止」压到挤，
   这里改回跟随容器：整行可用宽度给足，两个占位符都能读全 */
.range-filter.is-compact .rf-item--date {
  grid-column: 1 / -1;
  grid-row: 2;
  flex: none;
  width: auto;
  /* 窄屏那段媒体查询给了 max-width:320，留着会让整行右侧空一截，这里显式放开 */
  max-width: none;
  min-width: 0;
}
.range-filter.is-compact .rf-item--import { grid-column: 1 / -1; grid-row: 3; }
/* 紧凑档四个标签统一 52px（「科室」「分级」两字只有 26px）。
   不补齐的话，上排下拉比下排日期框左移 26px，同一列的两条控件边线错开；
   批量解析那栏也按 52 对齐，全站同一副面孔。 */
.range-filter.is-compact .rf-item label { width: 52px; }
/* 窄卡（≤1500：左栏掉到 ~460 时内容区只有 430）放不下「52+6+160」两列 ——
   上门两个下拉会各溢出十来个像素。这里改成单列四行，控件仍是不变的 160。 */
@media (max-width: 1500px) {
  .range-filter.is-compact {
    grid-template-columns: minmax(0, 1fr);
    justify-content: start;
  }
  .range-filter.is-compact .rf-item--grade { grid-column: 1; grid-row: 2; justify-self: start; }
  .range-filter.is-compact .rf-item--date { grid-row: 3; }
  .range-filter.is-compact .rf-item--import { grid-row: 4; }
}
/* 结构化解析页的左栏里，两个日期框等宽（535 / 430 不等宽会读出高低台阶）——
   这里不再各自拉满，统一用 --rf-range-w，和其余页面同一副面孔。 */
</style>

