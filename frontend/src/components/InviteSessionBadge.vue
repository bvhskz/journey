<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  clearInviteCode,
  hasInviteCode,
  onInviteCodeChange,
  verifyInviteCode,
} from '@/api/invite'
import { INVITE_EVENTS } from '@/api/http'

const verified = ref(hasInviteCode())
const dialogVisible = ref(false)
const input = ref('')
const submitting = ref(false)

let offChange: (() => void) | undefined
const onRequired = () => { verified.value = false; dialogVisible.value = true }
const onInvalid = () => { dialogVisible.value = true }
onMounted(() => {
  offChange = onInviteCodeChange(() => { verified.value = hasInviteCode() })
  window.addEventListener(INVITE_EVENTS.required, onRequired)
  window.addEventListener(INVITE_EVENTS.invalid, onInvalid)
})
onBeforeUnmount(() => {
  offChange?.()
  window.removeEventListener(INVITE_EVENTS.required, onRequired)
  window.removeEventListener(INVITE_EVENTS.invalid, onInvalid)
})

function openDialog() {
  input.value = ''
  dialogVisible.value = true
}

async function confirm() {
  const code = input.value.trim()
  if (!code) {
    ElMessage.warning('请输入邀请码')
    return
  }
  submitting.value = true
  try {
    // 真校验：调 /api/admin/config 探测，无效码（40101）清会话并留在弹窗重输
    const result = await verifyInviteCode(code)
    if (!result.ok) {
      input.value = ''
      ElMessage.error(result.traceId
        ? `邀请码错误，请重新输入（traceId: ${result.traceId}）`
        : '邀请码错误，请重新输入')
      return
    }
    dialogVisible.value = false
    ElMessage.success('邀请码会话已建立')
  } catch {
    ElMessage.error('邀请码校验失败，请检查后端或稍后重试')
  } finally {
    submitting.value = false
  }
}

function exitSession() {
  clearInviteCode()
  ElMessage.info('已退出邀请码会话')
}
</script>

<template>
  <span class="invite-session" :class="{ verified }">
    <template v-if="verified">
      <span class="invite-status" title="邀请码仅保存在本次会话中">
        <i class="invite-dot" aria-hidden="true" />
        <span class="invite-label">已验证</span>
      </span>
      <button type="button" class="invite-text-btn" @click="openDialog">更换</button>
      <span class="invite-divider" aria-hidden="true" />
      <button type="button" class="invite-text-btn subtle" @click="exitSession">退出</button>
    </template>
    <template v-else>
      <button type="button" class="invite-enter-btn" aria-label="输入邀请码" @click="openDialog">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <circle cx="8" cy="15" r="3.2" />
          <path d="M10.4 12.6 19 4M16 7l2.4 2.4M13.3 9.7l2 2" />
        </svg>
        <span class="invite-label">输入邀请码</span>
      </button>
    </template>

    <el-dialog
        v-model="dialogVisible"
        width="min(410px, calc(100vw - 28px))"
        align-center
        append-to-body
        class="invite-dialog"
        :close-on-click-modal="false"
    >
      <template #header>
        <div class="invite-dialog-head">
          <span class="invite-dialog-icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="8" cy="15" r="3.2" />
              <path d="M10.4 12.6 19 4M16 7l2.4 2.4M13.3 9.7l2 2" />
            </svg>
          </span>
          <div>
            <div class="invite-dialog-title">邀请码会话</div>
            <div class="invite-dialog-sub">输入演示邀请码，解锁写入行程与查看报告</div>
          </div>
        </div>
      </template>
      <el-input
        v-model="input"
        placeholder="请输入邀请码"
        size="large"
        show-password
        clearable
        autocomplete="off"
        @keyup.enter="confirm"
      />
      <p class="invite-privacy">邀请码只保存在当前标签页的会话中，关闭浏览器后会自动清除。</p>
      <template #footer>
        <div class="invite-dialog-footer">
          <el-button @click="dialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="submitting" @click="confirm">确认</el-button>
        </div>
      </template>
    </el-dialog>
  </span>
</template>

<style scoped>
.invite-session {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 34px;
  padding: 0 5px 0 4px;
  white-space: nowrap;
  border-radius: 999px;
}

.invite-session.verified {
  padding-left: 11px;
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
}

.invite-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--brand-700);
  font-size: 12px;
  font-weight: 650;
}

.invite-dot {
  width: 6px;
  height: 6px;
  background: var(--brand-500);
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgba(36, 133, 115, 0.12);
}

.invite-label {
  font-size: 12px;
  font-weight: 650;
  line-height: 1;
}

.invite-text-btn {
  padding: 5px 6px;
  color: var(--brand-700);
  font-size: 12px;
  font-weight: 600;
  line-height: 1.2;
  background: transparent;
  border: 0;
  border-radius: 7px;
  cursor: pointer;
  transition: background 0.18s ease, color 0.18s ease;
}

.invite-text-btn:hover {
  color: var(--brand-800);
  background: rgba(20, 86, 73, 0.08);
}

.invite-text-btn.subtle {
  color: var(--ink-500);
}

.invite-divider {
  width: 1px;
  height: 12px;
  background: var(--brand-200);
}

.invite-enter-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 12px;
  color: var(--brand-700);
  font-size: 12px;
  font-weight: 650;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease;
}

.invite-enter-btn:hover {
  background: var(--brand-50);
  border-color: var(--brand-200);
  box-shadow: var(--shadow-xs);
}

.invite-enter-btn svg {
  width: 15px;
  height: 15px;
  flex: none;
}

.invite-dialog-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.invite-dialog-icon {
  display: grid;
  width: 40px;
  height: 40px;
  flex: 0 0 40px;
  color: var(--brand-700);
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: 12px;
  place-items: center;
}

.invite-dialog-icon svg {
  width: 21px;
  height: 21px;
}

.invite-dialog-title {
  color: var(--ink-900);
  font-size: 17px;
  font-weight: 750;
  line-height: 1.35;
}

.invite-dialog-sub {
  margin-top: 2px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 400;
  line-height: 1.5;
}

.invite-privacy {
  margin: 12px 0 0;
  color: var(--ink-400);
  font-size: 12px;
  line-height: 1.6;
}

.invite-dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 560px) {
  .invite-session .invite-label {
    font-size: 11px;
  }

  .invite-session.verified {
    padding-left: 8px;
  }

  .invite-text-btn {
    padding: 5px 4px;
    font-size: 11px;
  }
}

@media (max-width: 400px) {
  .invite-status .invite-label,
  .invite-enter-btn .invite-label {
    display: none;
  }

  .invite-enter-btn {
    width: 34px;
    justify-content: center;
    padding: 0;
  }
}
</style>
