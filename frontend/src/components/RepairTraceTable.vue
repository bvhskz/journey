<script setup lang="ts">
/**
 * 4.7 共享组件：迭代轨迹表（Step5 与 ReportView 复用）。
 * 列：迭代 / 动作 / 目标 / fail 数（前→后）/ 未封顶惩罚和（前→后）/ score（前→后）/ 结果 / 说明。
 */
import { ACTION_LABEL, actionResult, targetLabel } from '@/utils/repair'
import type { components } from '@/api/types.gen'
type RepairTraceEntry = components['schemas']['RepairTraceEntry']

const props = defineProps<{ trace: RepairTraceEntry[] }>()

// 按契约按 iteration 升序展示
const sorted = () =>
    [...props.trace].sort((a, b) => a.iteration - b.iteration)

function resultTagType(entry: RepairTraceEntry): 'success' | 'danger' | 'warning' {
    const r = actionResult(entry)
    return r === '接受' ? 'success' : r === '回滚' ? 'danger' : 'warning'
}
</script>

<template>
  <div>
    <div v-if="trace.length === 0" class="trace-empty">本次校验未执行自动修正…</div>
    <el-table v-else :data="sorted()" size="small">
      <el-table-column prop="iteration" label="迭代" width="60" />
      <el-table-column label="动作" min-width="150">
        <template #default="{ row }">
          {{ ACTION_LABEL[row.actionCode as keyof typeof ACTION_LABEL] }}
          <el-tag v-if="actionResult(row) === '建议'" size="small" type="warning">建议</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="目标" width="150">
        <template #default="{ row }">{{ targetLabel(row) }}</template>
      </el-table-column>
      <el-table-column label="fail 数" width="90">
        <template #default="{ row }">{{ row.failCountBefore }} → {{ row.failCountAfter }}</template>
      </el-table-column>
      <el-table-column label="未封顶惩罚和" width="110">
        <template #default="{ row }">{{ row.weightedPenaltyBefore }} → {{ row.weightedPenaltyAfter }}</template>
      </el-table-column>
      <el-table-column label="score" width="80">
        <template #default="{ row }">{{ row.scoreBefore }} → {{ row.scoreAfter }}</template>
      </el-table-column>
      <el-table-column label="结果" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="resultTagType(row)">{{ actionResult(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="reason" label="说明" min-width="200" show-overflow-tooltip />
    </el-table>
    <div class="trace-foot">脚注：stateHash 重复检测防重放；迭代上限 3 次；接受采用字典序比较（fail 数 → 未封顶惩罚和 → score）</div>
  </div>
</template>

<style scoped>
.trace-empty { color: #909399; font-size: 13px; padding: 12px 0; }
.trace-foot { color: #909399; font-size: 12px; margin-top: 8px; }
</style>
