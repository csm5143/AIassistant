<template>
  <el-dialog
    :model-value="modelValue"
    class="assistant-console-dialog"
    title="控制台"
    width="min(1088px, calc(100vw - 32px))"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    @update:model-value="$emit('update:modelValue', $event)"
    @closed="$emit('closed')"
  >
    <el-tabs v-model="selected" class="console-tabs" aria-label="控制台栏目">
      <el-tab-pane v-for="section in consoleSections" :key="section.name" :name="section.name" :label="section.label" lazy>
        <div class="console-panel" :data-console-section="section.name">
          <component :is="panels[section.name]" />
        </div>
      </el-tab-pane>
    </el-tabs>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent } from 'vue'
import { consoleSection, consoleSections, type ConsoleSection } from '@/utils/assistantConsole'

const props = defineProps<{ modelValue: boolean; section: ConsoleSection }>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean]; 'update:section': [value: ConsoleSection]; closed: [] }>()
const selected = computed({
  get: () => props.section,
  set: (value: string | number) => { const section = consoleSection(value); if (section) emit('update:section', section) },
})
const panels = {
  dashboard: defineAsyncComponent(() => import('@/views/admin/Dashboard.vue')),
  'chat-logs': defineAsyncComponent(() => import('@/views/admin/ChatLogs.vue')),
  'tool-logs': defineAsyncComponent(() => import('@/views/admin/ToolCallLogs.vue')),
  evaluations: defineAsyncComponent(() => import('@/views/Evaluations.vue')),
  configs: defineAsyncComponent(() => import('@/views/admin/ConfigManagement.vue')),
}
</script>

<style scoped>
:global(.assistant-console-dialog.el-dialog) {
  display: flex;
  flex-direction: column;
  max-height: calc(100dvh - 64px);
  margin: 32px auto;
  padding: 24px;
  border: 1px solid var(--border);
  border-radius: var(--radius-lg);
  background: var(--bg-main);
  color: var(--text-primary);
}
:global(.assistant-console-dialog .el-dialog__header) { flex: none; padding: 0 36px 12px 0; margin: 0; }
:global(.assistant-console-dialog .el-dialog__title) { color: var(--text-primary); font-size: 20px; font-weight: 600; }
:global(.assistant-console-dialog .el-dialog__body) { display: flex; flex: 1; min-height: 0; padding: 0; color: var(--text-primary); }
:global(.assistant-console-dialog .el-dialog__headerbtn) { width: 44px; height: 44px; top: 12px; right: 12px; }
.console-tabs { display: flex; flex: 1; flex-direction: column; min-width: 0; min-height: 0; }
.console-tabs :deep(.el-tabs__header) { flex: none; margin-bottom: 0; }
.console-tabs :deep(.el-tabs__content) { overflow: auto; padding-top: 16px; overscroll-behavior: contain; }
.console-tabs :deep(.el-tabs__item) { min-height: 44px; padding-inline: 12px; }
.console-panel { min-width: 0; }
@media (max-width: 520px) {
  :global(.assistant-console-dialog.el-dialog) {
    width: calc(100vw - 16px) !important;
    max-height: calc(100dvh - 24px);
    margin: 12px auto;
    padding: 16px;
  }
  :global(.assistant-console-dialog .el-dialog__headerbtn) { top: 4px; right: 4px; }
  .console-tabs :deep(.el-tabs__nav) { width: max-content; min-width: 100%; }
  .console-tabs :deep(.el-tabs__item) { flex: 1 0 auto; padding-inline: 8px; font-size: 13px; }
}
</style>
