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
    const ok = await verifyInviteCode(code)
    if (!ok) {
      input.value = ''
      ElMessage.error('邀请码错误，请重新输入')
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
  <span class="invite-session">
    <template v-if="verified">
      <el-tag type="success" size="small" effect="dark">邀请码会话 · 已验证</el-tag>
      <el-button link size="small" @click="openDialog">更改</el-button>
      <el-button link size="small" @click="exitSession">退出</el-button>
    </template>
    <template v-else>
      <el-tag type="info" size="small">未认证</el-tag>
      <el-button link type="primary" size="small" @click="openDialog">输入邀请码</el-button>
    </template>

    <el-dialog v-model="dialogVisible" title="输入邀请码" width="360px" :close-on-click-modal="false">
      <el-input
        v-model="input"
        placeholder="邀请码"
        show-password
        clearable
        @keyup.enter="confirm"
      />
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="confirm">确认</el-button>
      </template>
    </el-dialog>
  </span>
</template>

<style scoped>
.invite-session {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
</style>
