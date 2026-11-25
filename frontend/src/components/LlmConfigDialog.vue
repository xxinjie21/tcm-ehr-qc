<template>
  <!-- 我的 LLM 配置弹窗（管理员）：切换运行时模型通道并就地探测连通性。
       每次打开都从服务端重读配置（@open）；禁止点遮罩关闭，避免填了一半误关。
       保存后立即生效，无需重启后端。 -->
  <el-dialog
    v-model="visible"
    class="llm-dialog"
    title="我的 LLM"
    width="min(960px, 94vw)"
    top="6vh"
    :close-on-click-modal="false"
    @open="loadConfig"
  >
    <!-- 两条告警互斥：读失败说明「表单里不是服务端现状」，存失败说明「改动没有生效」。
         都必须放在表单上方说清，否则用户会把旧值当成已保存的值 -->
    <p v-if="loadFailed" class="llm-warn">
      配置读取失败，下面显示的不是服务端的当前配置 —— 请关闭本弹窗后重开，或检查后端是否可用。
    </p>
    <p v-if="saveFailed" class="llm-warn">
      保存失败，本次修改<b>没有生效</b>；表单里是你刚填的值，可修正后重试。
    </p>

    <p class="llm-tip">
      配置运行时生效的模型通道：<b>ollama</b> 走本机、无需 API Key；<b>openai</b> 兼容三方网关，
      改接口地址即可接入 DeepSeek / 通义 / 智谱等。保存后立即生效，<b>无需重启</b>。
      通道与模型会保存、重启后仍回显；<b>API Key 加密保存在服务端，重启后仍生效</b>。
    </p>

    <!-- 左右两栏：原先 7 个表单项纵向堆叠，窗口一矮就要滚动才能
         填到最后一项、也看不到探测结果。改为左「通道与接入」/ 右「模型参数 + 探测结果」，
         一屏内可填完并即时看到连接是否可用 -->
    <div class="llm-body">
      <!-- 加载态：骨架占位（P0-3），不挂 v-loading 遮罩（遮罩会盖住表单区） -->
      <LoadingSkeleton v-if="loading" variant="form" :rows="6" label="正在读取模型配置…" />
      <template v-else>
      <div class="llm-col">
        <div class="col-hd">通道与接入</div>
        <el-form label-position="top" class="llm-form">
          <el-form-item label="启用 LLM">
            <el-switch v-model="form.enabled" />
            <span class="llm-hint">总开关：关闭时所有 AI 功能一律回退规则输出</span>
          </el-form-item>

          <!-- 总开关开启后仍可逐项单独启停：关闭项回退规则输出，其余项不受影响。
               总开关关闭时整体置灰，但保留各开关的值，便于重新开启后原样恢复 -->
          <el-form-item label="AI 功能">
            <div class="llm-feats">
              <label class="llm-feat">
                <el-switch v-model="form.interpretEnabled" :disabled="!form.enabled" />
                <span>AI 解读</span>
              </label>
              <label class="llm-feat">
                <el-switch v-model="form.reviewEnabled" :disabled="!form.enabled" />
                <span>复核意见</span>
              </label>
              <label class="llm-feat">
                <el-switch v-model="form.termSuggestEnabled" :disabled="!form.enabled" />
                <span>术语建议</span>
              </label>
            </div>
            <span class="llm-hint">总开关开启时，可单独关闭某一项；关闭项回退规则输出</span>
          </el-form-item>

          <el-form-item label="通道">
            <el-radio-group v-model="form.provider">
              <el-radio value="ollama">ollama（本机）</el-radio>
              <el-radio value="openai">openai（含兼容三方）</el-radio>
            </el-radio-group>
          </el-form-item>

          <el-form-item label="接口地址">
            <el-input
              v-model="form.baseUrl"
              :placeholder="form.provider === 'ollama' ? 'http://localhost:11434' : 'https://api.openai.com/v1'"
            />
            <span class="llm-hint">留空用通道默认地址</span>
          </el-form-item>

          <!-- API Key 只在 openai 通道出现；ollama 走本机不需要密钥 -->
          <el-form-item v-if="form.provider === 'openai'" label="API Key">
            <el-input
              :model-value="apiKeyModel"
              :type="apiKeyVisible ? 'text' : 'password'"
              placeholder="输入新密钥可替换，留空不变"
              @input="onApiKeyInput"
            >
              <template #suffix>
                <button
                  type="button"
                  class="key-eye"
                  :title="apiKeyVisible ? '隐藏密钥' : '查看密钥'"
                  :aria-label="apiKeyVisible ? '隐藏密钥' : '查看密钥'"
                  @click="toggleApiKey"
                >
                  <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
                    <path v-if="apiKeyVisible" d="M3 3l18 18M10.6 10.6a2 2 0 0 0 2.8 2.8M9.9 5.2A10.6 10.6 0 0 1 12 5c6.5 0 10 7 10 7a18.5 18.5 0 0 1-2.2 3.1M6.2 6.2A18.6 18.6 0 0 0 2 12s3.5 7 10 7c1.4 0 2.7-.3 3.8-.8" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" />
                    <path v-else d="M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7-10-7-10-7Z" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" /><circle v-if="!apiKeyVisible" cx="12" cy="12" r="3" fill="none" stroke="currentColor" stroke-width="1.8" />
                  </svg>
                </button>
              </template>
            </el-input>
            <span class="llm-hint">点眼睛查看真实密钥，再点一次立即隐藏；输入新值才会替换。</span>
          </el-form-item>
        </el-form>
      </div>

      <div class="llm-col">
        <div class="col-hd">模型参数</div>
        <el-form label-position="top" class="llm-form">
          <el-form-item label="模型名">
            <!-- filterable + allow-create：既能从候选里挑，也能手输自定义模型名 -->
            <el-select
              v-model="form.model"
              filterable
              allow-create
              default-first-option
              :reserve-keyword="false"
              :placeholder="form.provider === 'ollama' ? '选择或输入，如 qwen2.5:7b' : '选择或输入，如 deepseek-chat'"
              style="width: 100%"
            >
              <el-option v-for="m in modelOptions" :key="m" :label="m" :value="m" />
            </el-select>
            <span class="llm-hint">从下拉选择，或直接输入自定义模型名</span>
          </el-form-item>

          <div class="llm-row">
            <el-form-item label="温度">
              <el-input-number v-model="form.temperature" :min="0" :max="2" :step="0.1" />
            </el-form-item>
            <el-form-item label="超时（毫秒）">
              <el-input-number v-model="form.timeout" :min="1000" :max="300000" :step="1000" />
            </el-form-item>
          </div>
        </el-form>

        <!-- 探测结果就地展示，不用额外弹窗-->
        <div v-if="testResult" class="llm-result" :class="testResult.ok ? 'is-ok' : 'is-bad'">
          <template v-if="testResult.ok">
            连接正常 · {{ testResult.provider }} / {{ testResult.model }} · 往返 {{ testResult.latencyMs }} ms
            <div v-if="testResult.reply" class="llm-reply">模型回复：{{ testResult.reply }}</div>
          </template>
          <template v-else>{{ testResult.message }}</template>
        </div>
        <div v-else class="llm-result is-idle">
          点左下「测试连接」可就地看到结果，不必先保存
        </div>
      </div>
      </template>
    </div>

    <template #footer>
      <el-button :loading="testing" @click="handleTest">测试连接</el-button>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="handleSave">保存并生效</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
// LLM 配置弹窗：左栏「通道与接入」，右栏「模型参数 + 探测结果」。
// 配置存在服务端内存（LlmConfigStore），保存即生效；API Key 不落盘，点眼睛才按需读取明文。
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getLlmConfig, updateLlmConfig, testLlmConfig, getLlmApiKey } from '@/api/llm'
import LoadingSkeleton from '@/components/LoadingSkeleton.vue'
import { apiErrorMessage } from '@/utils/errorMessage'

// 常用模型（可选择或手输；避免用户不知道填什么）
const MODEL_OPTIONS = {
  ollama: ['qwen2.5:7b', 'qwen2.5:14b', 'llama3.1', 'deepseek-r1:7b'],
  openai: ['deepseek-chat', 'deepseek-reasoner', 'gpt-4o-mini', 'qwen-plus', 'glm-4', 'moonshot-v1-8k']
}

// 显隐由父组件 v-model 控制；saved 事件用于通知父组件刷新当前通道显示
const visible = defineModel({ type: Boolean, default: false })
const emit = defineEmits(['saved'])

// loading 覆盖整个表单区（读配置时）；saving / testing 分别驱动对应按钮
const loading = ref(false)
const saving = ref(false)
// 读配置失败 / 保存失败 —— 都不该让表单停在上一次的值而不说明
const loadFailed = ref(false)
const saveFailed = ref(false)
// 密钥框：未编辑时回显掩码（type=password 自动画成圆点）；用户输入过才视为替换
const apiKeyTouched = ref(false)
// 眼睛显隐：未编辑时点击才向服务端取本人真实密钥；关闭即丢弃，不写本地存储
const apiKeyVisible = ref(false)
const revealedKey = ref('')
// testing 驱动「测试连接」按钮的 loading；testResult 为 null 表示尚未探测
const testing = ref(false)
const testResult = ref(null)

// 当前生效配置（只读展示用，含掩码）
const config = reactive({
  apiKeySet: false,
  apiKeyMask: '',
  available: false
})

// 表单：apiKey 恒为空 = 不修改；用户输入新值才提交
const form = reactive({
  enabled: false,
  provider: 'ollama',
  baseUrl: '',
  apiKey: '',
  model: '',
  temperature: 0.2,
  timeout: 60000,
  // 分功能的局部开关：仅在总开关开启时生效；默认沿用服务端值
  interpretEnabled: true,
  reviewEnabled: true,
  termSuggestEnabled: true
})

// 密钥显示值：隐藏态显示圆点（掩码/输入值），显示态显示真实密钥或用户新输入
const apiKeyModel = computed({
  get() {
    if (apiKeyVisible.value) {
      return apiKeyTouched.value ? form.apiKey : revealedKey.value
    }
    return !apiKeyTouched.value && config.apiKeySet ? config.apiKeyMask : form.apiKey
  },
  set(v) {
    form.apiKey = v
  }
})
function onApiKeyInput(v) {
  apiKeyTouched.value = true
  form.apiKey = v
}
async function toggleApiKey() {
  if (apiKeyVisible.value) {
    apiKeyVisible.value = false
    revealedKey.value = ''
    return
  }
  if (apiKeyTouched.value) {
    apiKeyVisible.value = true
    return
  }
  if (!config.apiKeySet) {
    ElMessage.info('当前还没有配置 API Key')
    return
  }
  try {
    const { data } = await getLlmApiKey()
    revealedKey.value = data || ''
    apiKeyVisible.value = true
  } catch {
    // 请求拦截器已提示失败，这里只保持隐藏态，不把密钥写进任何本地存储
  }
}

// 下拉候选：按当前通道给常用模型
const modelOptions = computed(() => MODEL_OPTIONS[form.provider] || MODEL_OPTIONS.openai)

// 每次打开弹窗都重读服务端配置，保证表单反映的是当前生效值
async function loadConfig() {
  // 1. 进入加载态，并清掉上一次的探测结果与失败标记
  loading.value = true
  testResult.value = null
  loadFailed.value = false
  try {
    // 2. 拉取服务端配置并逐项回填表单与只读展示
    const { data } = await getLlmConfig()
    form.enabled = !!data.enabled
    form.provider = data.provider || 'ollama'
    form.baseUrl = data.baseUrl || ''
    form.apiKey = ''
    apiKeyTouched.value = false
    apiKeyVisible.value = false
    revealedKey.value = ''
    form.model = data.model || ''
    form.temperature = data.temperature ?? 0.2
    form.timeout = data.timeout || 60000
    // 功能开关回传的是原始值，直接回填（总开关关闭时也原样保留，便于恢复）
    form.interpretEnabled = data.interpretEnabled ?? true
    form.reviewEnabled = data.reviewEnabled ?? true
    form.termSuggestEnabled = data.termSuggestEnabled ?? true
    config.apiKeySet = !!data.apiKeySet
    config.apiKeyMask = data.apiKeyMask || ''
    config.available = !!data.available
  } catch {
    // 原来只有 try/finally：读配置失败后表单还停在上一次的值，会被当成服务端现状
    loadFailed.value = true
  } finally {
    // 3. 无论成败都收起 loading
    loading.value = false
  }
}

// 组装提交体。apiKey 为空串 = 不修改（后端约定：空值或回显掩码都视为不修改），
// 所以这里不能做「空则不传」的裁剪，必须原样带上。
function payload() {
  return {
    enabled: form.enabled,
    provider: form.provider,
    baseUrl: form.baseUrl,
    apiKey: apiKeyTouched.value ? form.apiKey : '',
    model: form.model,
    temperature: form.temperature,
    timeout: form.timeout,
    interpretEnabled: form.interpretEnabled,
    reviewEnabled: form.reviewEnabled,
    termSuggestEnabled: form.termSuggestEnabled
  }
}

// 探测连通性：把当前表单值直接提交给后端试连，不要求先保存
async function handleTest() {
  testing.value = true
  // 1. 先清空上一次结果，避免旧的成功 / 失败信息与本次混淆
  testResult.value = null
  try {
    // 2. 成功：就地展示通道 / 模型 / 往返耗时与一句模型回复
    const { data } = await testLlmConfig(payload())
    testResult.value = { ok: true, ...data }
  } catch (e) {
    // request.js 已弹过 toast；这里保留就地结果，避免用户滚动后找不到原因。
    // 必须取后端 msg：探测失败时后端回 502 + code=1009，该消息已脱敏、契约上就是给用户看的；
    // 直接用 e.message 会退化成 axios 的 "Request failed with status code 502"，等于把原因丢掉。
    testResult.value = { ok: false, message: apiErrorMessage(e, '连接失败') }
  } finally {
    testing.value = false
  }
}

// 保存并生效：成功后关窗，并通知父组件刷新
async function handleSave() {
  saving.value = true
  try {
    await updateLlmConfig(payload())
    ElMessage.success('LLM 配置已生效')
    // 1. 关窗 + 通知父组件（父组件据此更新当前通道标签）
    visible.value = false
    emit('saved')
  } catch {
    // 保存失败不关窗，用户改过的值还在；拦截器已按状态提示原因
    saveFailed.value = true
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
/* 顶部提示条：左竖线 + 浅色底；提示用 ochre、告警用 danger，两者一眼可辨 */
.llm-tip {
  margin: 0 0 var(--sp-3);
  padding: var(--sp-2) var(--sp-3);
  border: 1px solid var(--line);
  border-left: 3px solid var(--ochre);
  background: var(--ochre-light);
  font-size: var(--fs-xs);
  line-height: 1.8;
  color: var(--ochre-ink);
}
/* 读配置 / 保存失败时的告警条 */
.llm-warn {
  margin: 0 0 10px;
  padding: var(--sp-2) var(--sp-3);
  border: 1px solid var(--danger);
  border-left: 3px solid var(--danger);
  background: var(--danger-surface);
  font-size: var(--fs-xs);
  line-height: 1.8;
  color: var(--danger);
}

/* 提示条里的 <b> 只用来加重语义，不加粗，避免整段显得嘈杂 */
.llm-tip b {
  color: var(--ink);
}

/* 左右两栏：窄屏（<720px）自动收为单栏，不产生横向滚动。
   等高专项：由 flex + align-items:flex-start（矮栏收缩、底部留白）改为 grid，
   align-items 取默认 stretch —— 行高随较高的左栏走，右栏被拉到同高，矮栏底部留白消除。 */
.llm-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: var(--sp-5);
  /* 内容超长时弹窗内部滚动，页脚按钮始终可见（与规则配置弹窗同策略） */
  max-height: 72vh;
  overflow-y: auto;
}
/* min-width:0：长模型名不会撑破一栏；纵列容器让右栏结果块可沉底分布 */
.llm-col {
  min-width: 0;
  display: flex;
  flex-direction: column;
}
/* 右栏左侧的分隔线（窄屏收单栏时在媒体查询里去掉） */
.llm-col + .llm-col {
  border-left: 1px solid var(--line);
  padding-left: var(--sp-5);
}
@media (max-width: 900px) {
  .llm-body {
    grid-template-columns: 1fr;
    gap: 0;
  }
  .llm-col + .llm-col {
    border-left: 0;
    padding-left: 0;
  }
}
/* 栏标题：下边框与内容分隔 */
.col-hd {
  font-size: var(--fs-xs);
  font-weight: bold;
  color: var(--ink);
  padding-bottom: 6px;
  margin-bottom: 10px;
  border-bottom: 1px solid var(--line);
}

.llm-form :deep(.el-form-item) {
  margin-bottom: var(--sp-3);
}
.llm-form :deep(.el-form-item__label) {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  padding-bottom: 2px;
  line-height: 1.6;
}
/* 字段下方的补充说明（比 label 更小、更弱） */
.llm-hint {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  line-height: 1.7;
}
/* 密钥小眼睛：无图标依赖，内联 SVG 与输入框等高；关闭态不再持有明文 */
.key-eye {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--text-sub-strong);
  cursor: pointer;
}
.key-eye:hover {
  color: var(--ink);
}
/* 四个功能开关：两列网格，窄屏自动收一列，避免长文案挤在一起 */
.llm-feats {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px var(--sp-4);
  width: 100%;
}
/* 每组「开关 + 名称」横向排布，点名称也能切换 */
.llm-feat {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  font-size: var(--fs-xs);
  color: var(--ink);
}
.llm-feat :deep(.el-switch.is-disabled) {
  cursor: not-allowed;
}
@media (max-width: 480px) {
  .llm-feats {
    grid-template-columns: 1fr;
  }
}
/* 温度与超时并排一行 */
.llm-row {
  display: flex;
  gap: var(--sp-4);
}
.llm-row :deep(.el-form-item) {
  flex: 1;
  min-width: 0;
}
/* 探测结果：正常 / 失败 / 未探测三态，靠左边框与底色区分 */
.llm-result {
  margin-top: 2px;
  padding: var(--sp-2) var(--sp-3);
  border: 1px solid var(--line);
  font-size: var(--fs-xs);
  line-height: 1.8;
  word-break: break-all;
}
/* 等高专项：右栏被 grid stretch 拉到与左栏同高后，探测结果块沉到栏底，
   避免结果块与表单项挤在栏顶、栏底空一截（窄屏收单栏时无多余空间，auto 退化为 0） */
.llm-col:last-child .llm-result {
  margin-top: auto;
}
.llm-result.is-ok {
  border-left: 3px solid var(--ink-mid);
  background: var(--ink-light);
  color: var(--ink);
}
.llm-result.is-bad {
  border-left: 3px solid var(--danger);
  background: var(--danger-surface);
  color: var(--el-color-danger-dark-2);
}
.llm-result.is-idle {
  border-style: dashed;
  color: var(--text-sub-strong);
}
/* 模型回复单独一行、用次级色，与「连接正常」这类结论区分开 */
.llm-reply {
  color: var(--text-sub-strong);
}
</style>
