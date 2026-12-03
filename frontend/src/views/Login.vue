<template>
  <AuthShell>
    <h3>欢迎回来</h3>
    <p class="hint">登录后进入病历录入、术语归一与质控看板</p>
    <!-- 回车提交提到表单容器，任一输入框回车都生效-->
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @keyup.enter="handleLogin">
      <el-form-item label="用户名" prop="username">
        <div class="field-box">
          <svg class="field-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" aria-hidden="true">
            <circle cx="12" cy="8" r="3.6" />
            <path d="M4.8 20c0-4 3.2-6.4 7.2-6.4s7.2 2.4 7.2 6.4" />
          </svg>
          <el-input
            v-model="form.username"
            placeholder="请输入用户名"
            size="large"
            autocomplete="username"
          />
        </div>
      </el-form-item>
      <el-form-item label="密码" prop="password">
        <div class="field-box">
          <svg class="field-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" aria-hidden="true">
            <rect x="4.2" y="10" width="15.6" height="10" rx="2.4" />
            <path d="M7.6 10V7.4a4.4 4.4 0 0 1 8.8 0V10" />
          </svg>
          <el-input
            ref="pwdRef"
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            size="large"
            show-password
            autocomplete="current-password"
          />
        </div>
      </el-form-item>
      <el-button
        type="primary"
        size="large"
        class="auth-submit"
        :loading="loading"
        @click="handleLogin"
      >
        登 录
      </el-button>
    </el-form>

    <!-- 演示账号：只做一键填充，不提交、不改动登录流程 -->
    <div class="auth-demo">
      <div class="demo-title">演示账号 · 点一下自动填入</div>
      <div class="demo-chips">
        <button type="button" class="demo-chip" @click="fillDemo('admin', '123456')">
          <span>管理员</span>
          <b>admin / 123456</b>
        </button>
        <button type="button" class="demo-chip" @click="fillDemo('zhangsan', '123456')">
          <span>普通成员</span>
          <b>zhangsan / 123456</b>
        </button>
      </div>
    </div>

    <div class="auth-switch">还没有账号？<router-link to="/register">立即注册</router-link></div>
  </AuthShell>
</template>

<script setup>
import { ref, reactive, onMounted, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import AuthShell from '@/components/AuthShell.vue'
import { login } from '@/api/auth'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const formRef = ref(null)
const pwdRef = ref(null)
const loading = ref(false)

// 注册成功跳转时会带 ?username=，回填后只需输入密码
const form = reactive({
  username: (route.query.username || '').toString(),
  password: ''
})

onMounted(() => {
  if (form.username) nextTick(() => pwdRef.value?.focus())
})
const rules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

// 只接受站内路径，避免 ?redirect= 被用作开放重定向
const safeRedirect = () => {
  const target = route.query.redirect
  return typeof target === 'string' && target.startsWith('/') && !target.startsWith('//')
    ? target
    : '/dashboard'
}

// 演示账号一键填充：仅写入表单值并聚焦密码框；不调用接口，不触发提交
const fillDemo = (username, password) => {
  form.username = username
  form.password = password
  pwdRef.value?.focus()
}

// 提交登录：先校验表单（validate 失败会 reject，需 catch 兜住避免未处理异常）；
// 成功后写入登录态并按 redirect 还原目标页，失败由请求拦截器统一提示
const handleLogin = async () => {
  // validate 失败会 reject，未捕获会产生未处理的 Promise 异常
  // 1. 先做表单校验；失败直接中止（validate 会 reject，需 catch 兜住）
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  // 2. 置加载态：按钮转圈，避免重复提交
  loading.value = true
  try {
    // 3. 提交登录并写入登录态（token / 角色 / 菜单）
    const res = await login(form)
    userStore.setLogin(res.data)
    ElMessage.success('登录成功')
    // 还原登录前的目标页（如会话过期时被中断的页面）
    router.push(safeRedirect())
  } catch {
    // 拦截器已提示（凭证错误 / 网络异常）
  } finally {
    // 无论成败都复位加载态，避免按钮卡在 loading
    loading.value = false
  }
}
</script>

<style scoped>
/* 输入框外包一层，用于叠加左侧线性图标；不影响 el-form-item 的 prop 校验 */
.field-box {
  position: relative;
  width: 100%;
}
.field-ico {
  position: absolute;
  left: 14px;
  top: 50%;
  z-index: 1;
  width: 17px;
  height: 17px;
  transform: translateY(-50%);
  color: var(--ink);
  opacity: 0.40;
  pointer-events: none;
  transition: opacity 200ms ease-out;
}
.field-box:focus-within .field-ico {
  opacity: 0.78;
}

/* 覆盖 Element Plus 输入框的默认描边与内边距，保持中式细线质感 */
.field-box :deep(.el-input__wrapper) {
  min-height: 46px;
  padding-left: 40px;
  border-radius: 8px;
  background: #fffefb;
  box-shadow: 0 0 0 1px var(--line) inset;
  transition: box-shadow 220ms ease-out, background 220ms ease-out;
}
.field-box :deep(.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px #cfc8b7 inset;
}
.field-box :deep(.el-input__wrapper.is-focus) {
  background: #fff;
  box-shadow: 0 0 0 1px var(--ochre) inset, 0 0 0 3px rgba(150, 113, 79, 0.12);
}
.field-box :deep(.el-input__inner::placeholder) {
  color: #b4aea2;
  letter-spacing: 0.6px;
}

/* 演示账号快捷填充 */
.demo-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
  font-size: 11.5px;
  letter-spacing: 1px;
  color: var(--ochre-text);
}
.demo-title::before {
  content: '';
  width: 3px;
  height: 11px;
  border-radius: 2px;
  background: var(--ochre);
}
.demo-chips {
  display: flex;
  gap: 8px;
}
.demo-chip {
  flex: 1;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 7px;
  background: #fff;
  font-family: inherit;
  text-align: left;
  line-height: 1.5;
  transition: border-color 200ms ease-out, background 200ms ease-out, transform 200ms ease-out;
}
.demo-chip span {
  display: block;
  font-size: 11px;
  color: var(--text-sub-strong);
}
.demo-chip b {
  display: block;
  font-family: Consolas, monospace;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--ink);
}
.demo-chip:hover {
  border-color: var(--ochre);
  background: var(--ochre-light);
  transform: translateY(-1px);
}
.demo-chip:active {
  transform: translateY(0);
}

@media (max-width: 420px) {
  .demo-chips {
    flex-direction: column;
  }
}
</style>
