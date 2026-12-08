<script setup lang="ts">
</script>

<template>
  <div class="report-placeholder">
    <h1>报告页</h1>
    <p>报告页 · 后续阶段实现</p>
    <el-button type="primary" @click="$router.push('/workspace/step1')">返回工作区</el-button>
  </div>
</template>

<style scoped>
.report-placeholder {
  display: grid;
  place-content: center;
  min-height: 80vh;
  text-align: center;
  gap: 1rem;
}
</style>