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
  <div class="trace-wrap">
    <div v-if="trace.length === 0" class="trace-empty">
      <span class="trace-empty-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M4 7h16M4 12h16M4 17h9" />
        </svg>
      </span>
      <div>
        <b>本次校验未执行自动修正</b>
        <p>如果之后运行「一键修正」，每一步尝试、接受或回滚都会记录在这里。</p>
      </div>
    </div>
    <div v-else class="trace-table-wrap">
      <el-table :data="sorted()" size="small">
        <el-table-column prop="iteration" label="迭代" width="64" />
        <el-table-column label="动作" min-width="150">
          <template #default="{ row }">
            {{ ACTION_LABEL[row.actionCode as keyof typeof ACTION_LABEL] }}
            <el-tag v-if="actionResult(row) === '建议'" size="small" type="warning">建议</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="目标" width="150">
          <template #default="{ row }">{{ targetLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="失败项 前→后" width="110">
          <template #default="{ row }"><span class="number-flow">{{ row.failCountBefore }} → {{ row.failCountAfter }}</span></template>
        </el-table-column>
        <el-table-column label="未封顶惩罚 前→后" width="144">
          <template #default="{ row }"><span class="number-flow">{{ row.weightedPenaltyBefore }} → {{ row.weightedPenaltyAfter }}</span></template>
        </el-table-column>
        <el-table-column label="评分 前→后" width="106">
          <template #default="{ row }"><span class="number-flow">{{ row.scoreBefore }} → {{ row.scoreAfter }}</span></template>
        </el-table-column>
        <el-table-column label="结果" width="82">
          <template #default="{ row }">
            <el-tag size="small" :type="resultTagType(row)">{{ actionResult(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="说明" min-width="210" show-overflow-tooltip />
      </el-table>
    </div>
    <div class="trace-foot">说明：系统会检测重复状态避免无效循环；最多迭代 3 次；只接受让失败项更少、惩罚更低或评分更高的结果。</div>
  </div>
</template>

<style scoped>
.trace-wrap { min-width: 0; }
.trace-empty {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 14px;
  color: var(--ink-500);
  background: var(--surface-subtle);
  border: 1px dashed var(--line);
  border-radius: var(--radius-md);
}
.trace-empty-icon {
  display: grid;
  width: 30px;
  height: 30px;
  flex: 0 0 30px;
  color: var(--brand-600);
  background: var(--brand-50);
  border-radius: 9px;
  place-items: center;
}
.trace-empty-icon svg { width: 17px; height: 17px; }
.trace-empty b { display: block; color: var(--ink-700); font-size: 12.5px; font-weight: 700; }
.trace-empty p { margin: 2px 0 0; color: var(--ink-400); font-size: 12px; line-height: 1.6; }
.trace-table-wrap { width: 100%; overflow-x: auto; }
.trace-table-wrap :deep(.el-table) { min-width: 860px; }
.number-flow { font-variant-numeric: tabular-nums; white-space: nowrap; }
.trace-foot {
  margin-top: 10px;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.6;
}
</style>
