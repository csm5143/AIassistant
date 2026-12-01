<template>
  <section v-if="visibleRuns.length" class="run-recovery" aria-label="本对话任务" @keydown.esc.stop="closePanel">
    <button ref="trigger" type="button" class="run-toggle" :aria-expanded="expanded" aria-controls="chat-run-panel" @click="expanded = !expanded">
      <span>任务记录</span><span v-if="unfinished" class="run-count">{{ unfinished }} 项未完成</span>
      <svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m4 6 4 4 4-4" /></svg>
    </button>
    <div v-show="expanded" id="chat-run-panel" class="run-panel">
      <p class="run-hint">查看本对话的回答和文件任务。恢复中断的回答会重新生成并计入用量，已保存的相同工具结果可复用。记录保留 7 天。</p>
      <article v-for="run in visibleRuns" :key="run.id">
        <header><strong>{{ run.kind !== 'TOOL' ? '回答任务' : fileToolLabels[run.question] || '文件任务' }}</strong><span>{{ statusLabels[run.status] || run.status }}</span></header>
        <p class="run-question">{{ run.kind !== 'TOOL' ? run.question : '' }}</p>
        <ol v-if="run.steps.length"><li v-for="(step, index) in run.steps" :key="index">{{ fileToolLabels[step.name] || step.name }} · {{ step.status === 'RUNNING' && run.status === 'RUNNING' ? '执行中' : stepLabels[step.status] || step.status }}</li></ol>
        <p v-if="run.note" class="run-hint">{{ run.note }}</p>
        <p v-if="run.usageIncomplete" class="run-hint">有 {{ run.modelRequests - run.reportedModelRequests }} 次模型请求未返回完整用量，已知 {{ run.promptTokens + run.completionTokens }} token。供应商可能已产生消耗。</p>
        <div class="run-actions">
          <button v-if="resumable(run)" type="button" :disabled="busy || streaming || run.attempts >= 5" @click="resume(run)">{{ acting === run.id ? '正在恢复…' : '恢复任务' }}</button>
          <button type="button" :aria-disabled="!!loadingDetail" @click="details(run)">{{ loadingDetail === run.id ? '正在读取…' : '查看保存进度' }}</button>
        </div>
        <div v-if="detail?.id === run.id" class="run-detail">
          <template v-if="detail.partial">
            <p>{{ detail.status === 'COMPLETED' ? '已完成回答' : '已保存的部分回答' }}</p>
            <pre>{{ detail.partial }}</pre>
          </template>
          <ToolArtifacts :assets="detail.artifacts || []" />
          <p v-if="!detail.partial && !detail.artifacts?.length" class="run-hint" role="status">暂无已保存的回答或文件。</p>
        </div>
      </article>
    </div>
  </section>
</template>
<script setup lang="ts">
import {ref,computed,watch,onUnmounted} from 'vue'
import {ElMessage} from 'element-plus'
import {listRuns,getRun,resumeToolRun,type RunRecord} from '@/api/runs'
import {fileToolLabels} from '@/api/workspaceTools'
import ToolArtifacts from './ToolArtifacts.vue'
const props=defineProps<{sessionId:string|null;streaming:boolean}>()
const emit=defineEmits<{resume:[run:RunRecord];completed:[];busy:[value:boolean]}>()
const runs=ref<RunRecord[]>([]),detail=ref<RunRecord|null>(null),acting=ref(''),busy=ref(false)
const expanded = ref(false)
const trigger = ref<HTMLButtonElement>()
const loadingDetail = ref('')
const statusLabels:Record<string,string>={RUNNING:'执行中',INTERRUPTED:'已中断',COMPLETED:'已完成',FAILED:'失败',CANCELLED:'已取消',UNCERTAIN:'需核对成果'}
const stepLabels:Record<string,string>={RUNNING:'中断时未确认',SUCCEEDED:'已完成',FAILED:'未完成'}
const resumable=(r:RunRecord)=>['INTERRUPTED','FAILED','CANCELLED'].includes(r.status)
const visibleRuns=computed(()=>[...runs.value.filter(r=>r.status!=='COMPLETED'),...runs.value.filter(r=>r.status==='COMPLETED').slice(0,3)].slice(0,20))
const unfinished=computed(()=>runs.value.filter(r=>r.status!=='COMPLETED').length)
let timer: ReturnType<typeof setTimeout> | undefined
let generation = 0
let loadingGeneration: number | undefined

function closePanel() {
  if (!expanded.value) return
  expanded.value = false
  trigger.value?.focus()
}

function scheduleLoad(delay: number) {
  clearTimeout(timer)
  timer = setTimeout(load, delay)
}

async function load() {
  const id = props.sessionId
  const requestedGeneration = generation
  if (!id || id === 'new' || loadingGeneration === requestedGeneration) return
  loadingGeneration = requestedGeneration
  try {
    const { data } = await listRuns(id)
    if (requestedGeneration !== generation || id !== props.sessionId) return
    const fresh: RunRecord[] = data.data
    const completed = fresh.some(run => run.status === 'COMPLETED' && runs.value.some(previous => previous.id === run.id && previous.status !== 'COMPLETED'))
    runs.value = fresh
    if (completed) emit('completed')
  } catch { /* A failed status lookup must not break chat. */ }
  finally {
    if (loadingGeneration === requestedGeneration) loadingGeneration = undefined
    if (requestedGeneration === generation && id === props.sessionId) {
      scheduleLoad(props.streaming || runs.value.some(run => run.status === 'RUNNING') ? 2000 : 10000)
    }
  }
}

watch(() => props.sessionId, () => {
  generation++
  expanded.value = false
  runs.value = []
  detail.value = null
  loadingDetail.value = ''
  clearTimeout(timer)
  void load()
}, { immediate: true })
watch(() => props.streaming, () => scheduleLoad(400))
onUnmounted(() => { generation++; clearTimeout(timer) })
async function details(run: RunRecord) {
  const session = props.sessionId
  const requestedGeneration = generation
  if (!session || loadingDetail.value) return
  loadingDetail.value = run.id
  try {
    const { data } = await getRun(session, run.id)
    if (requestedGeneration === generation) detail.value = data.data
  } catch {
    if (requestedGeneration === generation) ElMessage.error('读取保存进度失败，请重试')
  } finally {
    if (requestedGeneration === generation) loadingDetail.value = ''
  }
}
async function resume(run:RunRecord){if(props.streaming||busy.value||!props.sessionId)return;if(run.kind!=='TOOL'){emit('resume',run);return}const session=props.sessionId;busy.value=true;acting.value=run.id;emit('busy',true);try{await resumeToolRun(session,run.id);await load()}catch(e:any){ElMessage.error(e.response?.data?.message||'恢复失败，请刷新查看状态')}finally{busy.value=false;acting.value='';emit('busy',false)}}
</script>
<style scoped>
.run-recovery { flex: none; margin: 8px 12px 0; color: var(--text-primary); font-size: 12px; line-height: 1.6; }
.run-toggle { display: flex; align-items: center; gap: 8px; min-height: 32px; margin-inline-start: auto; padding-inline: 8px; border: 0; border-radius: 6px; background: transparent; color: var(--text-secondary); font: inherit; cursor: pointer; }
.run-toggle:hover, .run-toggle[aria-expanded="true"] { background: var(--bg-subtle); color: var(--text-primary); }
.run-toggle[aria-expanded="true"] svg { transform: rotate(180deg); }
.run-count { color: var(--citation); }
.run-panel { max-height: min(38vh, 260px); margin-block: 4px; margin-inline-start: auto; max-width: 640px; padding: 8px 12px; border: 1px solid var(--border); border-radius: 10px; background: var(--bg-card); overflow-y: auto; overflow-wrap: anywhere; }
.run-panel article { padding: 8px 0; border-top: 1px solid var(--border); }
.run-panel header { display: flex; justify-content: space-between; gap: 8px; }
.run-hint { color: var(--text-secondary); margin: 4px 0 8px; }
.run-question { margin: 4px 0; }
.run-panel ol { padding-inline-start: 20px; margin: 4px 0; }
.run-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.run-actions button { border: 1px solid var(--control-border); border-radius: 6px; background: var(--bg-input); color: var(--text-primary); padding: 4px 8px; cursor: pointer; }
.run-actions button:hover:not(:disabled, [aria-disabled="true"]) { background: var(--bg-selected); }
.run-actions button:disabled, .run-actions button[aria-disabled="true"] { opacity: .5; cursor: default; }
.run-detail pre { white-space: pre-wrap; font: inherit; max-height: 170px; overflow: auto; }
.run-toggle:focus-visible, .run-actions button:focus-visible { outline: 2px solid var(--citation); outline-offset: 2px; }
@media (pointer: coarse) { .run-toggle, .run-actions button { min-height: 44px; } }
</style>
