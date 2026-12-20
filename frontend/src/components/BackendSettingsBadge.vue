<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  clearJourneyLocalState,
  getApiBaseOverride,
  getApiBaseUrl,
  getConfiguredApiBaseUrl,
  hasApiBaseOverride,
  saveApiBaseOverride,
  validateApiBaseUrl,
} from '@/api/runtimeConfig'

const open = ref(false)
const input = ref('')
const overriding = ref(hasApiBaseOverride())

const effective = computed(() => getApiBaseUrl() || '同源 /api（默认）')
const configured = computed(() => getConfiguredApiBaseUrl() || '同源 /api（默认）')
const placeholder = computed(() => {
  const cfg = getConfiguredApiBaseUrl()
  return cfg ? `留空使用页面默认：${cfg}` : '例如 https://xxxx.trycloudflare.com'
})

function openDialog() {
  overriding.value = hasApiBaseOverride()
  input.value = getApiBaseOverride()
  open.value = true
}

function save() {
  const err = validateApiBaseUrl(input.value)
  if (err) {
    ElMessage.error(err)
    return
  }
  saveApiBaseOverride(input.value)
  clearJourneyLocalState()
  open.value = false
  ElMessage.success('后端地址已保存，正在重新载入…')
  window.location.reload()
}

function resetDefault() {
  saveApiBaseOverride('')
  clearJourneyLocalState()
  open.value = false
  ElMessage.success('已恢复页面默认后端地址，正在重新载入…')
  window.location.reload()
}
</script>

<template>
  <span class="backend-session">
    <button
        type="button"
        class="backend-btn"
        :class="{ custom: overriding }"
        :title="overriding ? `当前浏览器使用自定义后端：${effective}` : `当前使用页面默认后端：${effective}`"
        aria-label="设置后端 API 地址"
        @click="openDialog"
    >
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <rect x="3.5" y="4" width="17" height="7" rx="2" />
        <rect x="3.5" y="13" width="17" height="7" rx="2" />
        <path d="M7 7.5h.1M7 16.5h.1" />
      </svg>
      <span class="backend-label">{{ overriding ? '后端 · 自定义' : '后端' }}</span>
    </button>

    <el-dialog
        v-model="open"
        width="min(480px, calc(100vw - 28px))"
        align-center
        append-to-body
        class="backend-dialog"
        :close-on-click-modal="false"
    >
      <template #header>
        <div class="backend-dialog-head">
          <div class="backend-dialog-title">后端 API 地址</div>
          <div class="backend-dialog-sub">共享的 GitHub Pages 只托管前端；在这里填写你自己的后端地址，仅保存在当前浏览器，不影响其他队员。</div>
        </div>
      </template>

      <div class="backend-field">
        <label for="journey-backend-input">你的后端地址（需 HTTPS）</label>
        <el-input
            id="journey-backend-input"
            v-model="input"
            size="large"
            clearable
            :placeholder="placeholder"
            @keyup.enter="save"
        />
        <p class="backend-hint">
          先在本机启动后端（CORS 允许 <code>https://bvhskz.github.io</code>）和隧道，再把隧道地址填到这里，例如
          <code>https://xxxx.trycloudflare.com</code>。切换后当前行程、报告与邀请码会话会被清空。
        </p>
      </div>

      <div class="backend-current">
        <div><span>当前生效</span><b>{{ effective }}</b></div>
        <div><span>页面默认</span><b>{{ configured }}</b></div>
        <div><span>本浏览器</span><b>{{ overriding ? '已设置自定义后端' : '使用页面默认后端' }}</b></div>
      </div>

      <template #footer>
        <div class="backend-footer">
          <el-button :disabled="!overriding && !input" @click="resetDefault">恢复页面默认</el-button>
          <div class="backend-footer-right">
            <el-button @click="open = false">取消</el-button>
            <el-button type="primary" @click="save">保存并重新载入</el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </span>
</template>

<style scoped>
.backend-session {
  display: inline-flex;
  align-items: center;
  height: 34px;
}

.backend-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 12px;
  color: var(--ink-600);
  font-size: 12px;
  font-weight: 650;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 999px;
  cursor: pointer;
  white-space: nowrap;
  transition: background 0.18s ease, border-color 0.18s ease, color 0.18s ease, box-shadow 0.18s ease;
}

.backend-btn:hover {
  color: var(--brand-700);
  background: var(--brand-50);
  border-color: var(--brand-200);
  box-shadow: var(--shadow-xs);
}

.backend-btn.custom {
  color: var(--brand-700);
  background: var(--brand-50);
  border-color: var(--brand-100);
}

.backend-btn svg {
  width: 15px;
  height: 15px;
  flex: none;
}

.backend-dialog-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.backend-dialog-title {
  color: var(--ink-900);
  font-size: 17px;
  font-weight: 750;
  line-height: 1.35;
}

.backend-dialog-sub {
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 400;
  line-height: 1.6;
}

.backend-field label {
  display: block;
  margin-bottom: 6px;
  color: var(--ink-700);
  font-size: 13px;
  font-weight: 650;
}

.backend-hint {
  margin: 8px 0 0;
  color: var(--ink-400);
  font-size: 12px;
  line-height: 1.7;
}

.backend-hint code {
  color: var(--ink-600);
  font-size: 11.5px;
  word-break: break-all;
}

.backend-current {
  display: grid;
  gap: 6px;
  padding: 10px 12px;
  margin-top: 14px;
  font-size: 12px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: 10px;
}

.backend-current div {
  display: flex;
  gap: 10px;
  min-width: 0;
}

.backend-current span {
  flex: 0 0 64px;
  color: var(--ink-400);
}

.backend-current b {
  overflow-wrap: anywhere;
  color: var(--ink-700);
  font-weight: 600;
}

.backend-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.backend-footer-right {
  display: flex;
  gap: 8px;
  margin-left: auto;
}

@media (max-width: 520px) {
  .backend-label {
    display: none;
  }

  .backend-btn {
    width: 34px;
    justify-content: center;
    padding: 0;
  }
}
</style>
