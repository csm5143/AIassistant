<template>
  <el-dialog v-model="visible" title="版本全文对比" width="min(1120px, 96vw)" append-to-body>
    <p class="hint">对比两版已解析的完整文本，保留数字、否定和适用条件。变化不等于制度已生效；表格和扫描内容请同时核对原件。</p>
    <div class="controls">
      <el-select v-model="beforeId" aria-label="旧版本" :disabled="running"><el-option v-for="v in ready" :key="v.id" :label="`旧版 v${v.versionNumber} · ${v.filename}`" :value="v.id" /></el-select>
      <span>→</span>
      <el-select v-model="afterId" aria-label="新版本" :disabled="running"><el-option v-for="v in ready" :key="v.id" :label="`新版 v${v.versionNumber} · ${v.filename}`" :value="v.id" /></el-select>
      <el-button type="primary" :loading="running" :disabled="!beforeId || !afterId || beforeId === afterId" @click="start">{{ job?.status === 'FAILED' || job?.status === 'INTERRUPTED' ? '重新对比' : '开始全文对比' }}</el-button>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <p v-if="running" role="status">正在比较完整解析文本，关闭窗口后仍会继续。服务中断后可重新对比。</p>
    <template v-if="result">
      <el-alert v-if="result.sourceNote" :title="result.sourceNote" :type="result.sameOriginalBytes ? 'warning' : 'info'" :closable="false" />
      <p>已完成全文对比：旧版 {{ result.diff.beforeChars }} 字，新版 {{ result.diff.afterChars }} 字，共 {{ result.diff.changes.length }} 项变化。</p>
      <el-alert v-for="warning in result.parseWarnings" :key="warning.documentId + warning.message" :title="warning.message" type="warning" :closable="false" />
      <p v-if="!result.diff.changes.length">两版已解析文本完全一致。未解析的图片、扫描或排版差异仍需核对原件。</p>
      <el-select v-if="result.diff.changes.length" v-model="filter" aria-label="筛选变化类型" style="margin-bottom:12px"><el-option label="全部变化" value="ALL" /><el-option v-for="(label,kind) in labels" :key="kind" :label="label" :value="kind" /></el-select>
      <div v-if="result.diff.changes.length" class="explain-controls">
        <p>勾选变化后生成解释。此操作会将所选原文交给当前模型，并计入用量；每次最多10项、共2.4万字符，不自动追加核验调用。</p>
        <el-select v-model="explanationModel" aria-label="解释模型" :disabled="explaining"><el-option v-for="model in chatStore.models" :key="model.id" :label="model.name" :value="model.id" /></el-select>
        <el-select v-model="explanationEffort" aria-label="解释思考强度" :disabled="explaining"><el-option label="不启用思考" value="none" /><el-option label="低思考" value="low" /><el-option label="高思考" value="high" /><el-option label="最高思考" value="max" /></el-select>
        <el-input v-model="explanationQuestion" placeholder="例如：哪些变化会影响报销？" maxlength="1000" :disabled="explaining" />
        <el-button type="primary" :loading="explaining" :disabled="!selectedChanges.length || !explanationModel" @click="explain">解释已选 {{ selectedChanges.length }} 项变化</el-button>
        <el-button v-if="explanation?.id" @click="readExplanation(explanation.id,generation)">刷新解释状态</el-button>
        <el-alert v-if="explanationError" :title="explanationError" type="error" :closable="false" />
        <p v-if="explanation">模型请求 {{ explanation.modelRequests || 0 }} 次 · 已回报输入 {{ explanation.promptTokens || 0 }} / 输出 {{ explanation.completionTokens || 0 }} tokens{{ explanation.usageIncomplete ? ' · 用量尚未完整返回，不能按零成本计算' : '' }}</p>
        <template v-if="explanation?.status === 'COMPLETED'">
          <el-alert :title="explanation.result.validation" type="info" :closable="false" />
          <article v-for="item in explanation.result.items" :key="item.changeId" class="change">
            <strong>{{ item.changeId }} · {{ item.summary }}</strong><p>{{ item.impact }}</p><p class="hint">{{ item.uncertainty }}</p>
            <p v-for="(quote,i) in item.quotes" :key="i"><b>{{ quote.side === 'before' ? '旧版' : '新版' }}：</b>「{{ quote.text }}」</p>
            <el-button size="small" @click="sourceForExplanation(item.changeId)">核对这项变化</el-button>
          </article>
        </template>
      </div>
      <article v-for="change in filtered" :key="change.id" class="change">
        <el-checkbox v-model="selectedChanges" :value="change.id" :disabled="explaining || selectedChanges.length >= 10 && !selectedChanges.includes(change.id)">选择解释</el-checkbox>
        <strong>{{ labels[change.kind] || change.kind }} · {{ change.id }}</strong>
        <p v-if="change.note" class="hint">{{ change.note }}</p>
        <div class="sides">
          <section v-for="side in (['before','after'] as const)" :key="side">
            <h4>{{ side === 'before' ? '旧版原文' : '新版原文' }}</h4>
            <template v-if="change[side]">
              <small>{{ change[side]?.page ? `第 ${change[side]?.page} 页 · ` : '' }}{{ change[side]?.title || '解析文本' }} · 字符 {{ change[side]?.start }}–{{ change[side]?.end }}</small>
              <pre>{{ change[side]?.preview }}</pre>
              <small v-if="change[side]?.truncated">此处为节选，打开原文可继续翻页。</small>
              <el-button size="small" @click="openSource(change,side)">核对{{ side === 'before' ? '旧版' : '新版' }}原文</el-button>
            </template>
            <p v-else class="hint">这一侧没有对应文本。</p>
          </section>
        </div>
      </article>
      <p class="hint" v-for="warning in result.diff.warnings" :key="warning">{{ warning }}</p>
    </template>
  </el-dialog>
  <el-dialog v-model="sourceVisible" :title="sourceTitle" width="min(900px, 96vw)" append-to-body>
    <el-alert v-if="sourceError" :title="sourceError" type="error" :closable="false" />
    <template v-if="source">
      <p>v{{ source.versionNumber }} · {{ source.source.fileName }} · {{ source.source.page ? `第 ${source.source.page} 页` : '解析文本位置' }} · {{ source.source.title || '' }}</p>
      <pre class="source-text">{{ source.source.text.slice(0,source.source.highlightStart) }}<mark>{{ source.source.text.slice(source.source.highlightStart,source.source.highlightEnd) }}</mark>{{ source.source.text.slice(source.source.highlightEnd) }}</pre>
      <el-button v-if="source.nextOffset >= 0" :loading="sourceLoading" @click="loadSource(source.nextOffset)">继续查看本项变化</el-button>
      <el-button :disabled="sourceLoading" @click="previewOriginal">查看该版本原件</el-button>
    </template>
  </el-dialog>
</template>
<script setup lang="ts">
import { computed,ref,watch,onUnmounted } from 'vue'
import api,{type KbDocument} from '@/api'
import {useChatStore} from '@/stores/chat'
const chatStore=useChatStore()
interface Side{start:number;end:number;preview:string;truncated:boolean;page:number|null;title:string|null}
interface Change{id:string;kind:string;before:Side|null;after:Side|null;note:string}
interface Result{beforeVersionId:string;afterVersionId:string;sameOriginalBytes?:boolean;sourceNote?:string;diff:{beforeChars:number;afterChars:number;changes:Change[];warnings:string[]};parseWarnings:{documentId:string;message:string}[]}
interface Job{id:string;status:string;note:string;result:Result|null}
const props=defineProps<{modelValue:boolean;versions:KbDocument[]}>()
const emit=defineEmits<{'update:modelValue':[boolean];preview:[KbDocument]}>()
const visible=computed({get:()=>props.modelValue,set:v=>emit('update:modelValue',v)})
const ready=computed(()=>props.versions.filter(v=>v.status==='READY'))
const beforeId=ref(''),afterId=ref(''),job=ref<Job|null>(null),error=ref(''),filter=ref('ALL'),starting=ref(false)
const running=computed(()=>starting.value || job.value?.status==='RUNNING')
const result=computed(()=>job.value?.status==='COMPLETED'?job.value.result:null)
const filtered=computed(()=>(result.value?.diff.changes || []).filter(c=>filter.value==='ALL'||c.kind===filter.value))
const labels:Record<string,string>={ADDED:'新增',REMOVED:'删除',MODIFIED:'文本修改',FORMAT_ONLY:'空白 / 换行变化',POSSIBLE_MOVE:'疑似移动',UNCERTAIN:'待确认匹配'}
const selectedChanges=ref<string[]>([]),explanationModel=ref(''),explanationEffort=ref('none'),explanationQuestion=ref(''),explanation=ref<any>(null),explanationError=ref(''),explanationStarting=ref(false)
const explaining=computed(()=>explanationStarting.value || explanation.value?.status==='RUNNING')
let explanationTimer:ReturnType<typeof setTimeout>|undefined
let generation=0,timer:ReturnType<typeof setTimeout>|undefined
const savedKey=()=>`version-comparison:${beforeId.value}:${afterId.value}`
async function readJob(id:string,epoch:number){
  try{const {data}=await api.get(`/knowledge/documents/${beforeId.value}/comparisons/${id}`);if(epoch!==generation||!visible.value)return;job.value=data.data;if(job.value?.status==='RUNNING')timer=setTimeout(()=>readJob(id,epoch),1200);else if(job.value?.status!=='COMPLETED')error.value=job.value?.note || '对比未完成，不能据此判断无变化。'}
  catch(e:any){if(epoch===generation)error.value=e.response?.data?.message || e.message || '读取对比失败，请重试'}
}
async function start(){
  if(running.value)return
  const epoch=++generation;clearTimeout(timer);starting.value=true;error.value='';job.value=null
  try{const {data}=await api.post(`/knowledge/documents/${beforeId.value}/comparisons`,{afterVersionId:afterId.value});if(epoch!==generation)return;job.value=data.data;sessionStorage.setItem(savedKey(),data.data.id);await readJob(data.data.id,epoch)}
  catch(e:any){if(epoch===generation)error.value=e.response?.data?.message || e.message || '无法启动对比'}
  finally{if(epoch===generation)starting.value=false}
}
watch(()=>props.modelValue,open=>{
  ++generation;clearTimeout(timer);clearTimeout(explanationTimer);starting.value=false;error.value='';job.value=null;filter.value='ALL';selectedChanges.value=[];explanation.value=null;explanationError.value='';explanationStarting.value=false
  if(!open)return
  explanationEffort.value=chatStore.selectedThinkingEffort
  chatStore.fetchModels().then(()=>{explanationModel.value=chatStore.models.find(m=>m.id===chatStore.selectedModel||m.modelName===chatStore.selectedModel||m.name===chatStore.selectedModel)?.id || ''}).catch(()=>{explanationError.value='模型列表加载失败，请重新打开窗口'})
  const sorted=[...ready.value].sort((a,b)=>(a.versionNumber || 1)-(b.versionNumber || 1));beforeId.value=sorted[0]?.id || '';afterId.value=sorted[sorted.length-1]?.id || ''
  const saved=sessionStorage.getItem(savedKey());if(saved)readJob(saved,generation)
})
watch([beforeId,afterId],()=>{job.value=null;error.value='';filter.value='ALL';sourceVisible.value=false;selectedChanges.value=[];explanation.value=null;explanationError.value='';clearTimeout(explanationTimer)})
async function explain(){
  if(!job.value || explaining.value)return
  const epoch=generation;explanationStarting.value=true;explanationError.value=''
  try{const {data}=await api.post(`/knowledge/documents/${beforeId.value}/comparisons/${job.value.id}/explanations`,{model:explanationModel.value,thinkingEffort:explanationEffort.value,changeIds:selectedChanges.value,question:explanationQuestion.value || '解释所选变化及可能影响'});if(epoch!==generation)return;explanation.value=data.data;sessionStorage.setItem(`version-explanation:${job.value.id}`,data.data.id);await readExplanation(data.data.id,epoch)}
  catch(e:any){if(epoch===generation)explanationError.value=e.response?.data?.message || e.message || '解释未启动'}
  finally{if(epoch===generation)explanationStarting.value=false}
}
async function readExplanation(id:string,epoch:number){
  if(!job.value)return
  clearTimeout(explanationTimer)
  try{const {data}=await api.get(`/knowledge/documents/${beforeId.value}/comparisons/${job.value.id}/explanations/${id}`);if(epoch!==generation)return;explanation.value=data.data;if(data.data.status==='RUNNING')explanationTimer=setTimeout(()=>readExplanation(id,epoch),1500);else if(data.data.status!=='COMPLETED')explanationError.value=data.data.note || '解释未完成'}
  catch(e:any){if(epoch===generation)explanationError.value=e.response?.data?.message || e.message || '读取解释失败'}
}
watch(result,value=>{if(value&&job.value){const saved=sessionStorage.getItem(`version-explanation:${job.value.id}`);if(saved)readExplanation(saved,generation)}})
function sourceForExplanation(id:string){const change=result.value?.diff.changes.find(c=>c.id===id);if(change)openSource(change,change.before?'before':'after')}
const sourceVisible=ref(false),sourceLoading=ref(false),sourceError=ref(''),source=ref<any>(null),sourceChange=ref<Change|null>(null),sourceSide=ref<'before'|'after'>('before')
const sourceTitle=computed(()=>`核对${sourceSide.value==='before'?'旧版':'新版'}原文`)
let sourceGeneration=0
function openSource(change:Change,side:'before'|'after'){sourceChange.value=change;sourceSide.value=side;sourceVisible.value=true;source.value=null;loadSource(0)}
async function loadSource(offset:number){
  if(!job.value||!sourceChange.value)return
  const epoch=++sourceGeneration;sourceLoading.value=true;sourceError.value=''
  try{const {data}=await api.get(`/knowledge/documents/${beforeId.value}/comparisons/${job.value.id}/changes/${sourceChange.value.id}/source`,{params:{side:sourceSide.value,offset}});if(epoch===sourceGeneration)source.value=data.data}
  catch(e:any){if(epoch===sourceGeneration)sourceError.value=e.response?.data?.message || e.message || '原文读取失败'}
  finally{if(epoch===sourceGeneration)sourceLoading.value=false}
}
function previewOriginal(){const id=sourceSide.value==='before'?result.value?.beforeVersionId:result.value?.afterVersionId;const version=props.versions.find(v=>v.id===id);if(version)emit('preview',version)}
watch(sourceVisible,open=>{if(!open){++sourceGeneration;sourceLoading.value=false}})
onUnmounted(()=>{++generation;++sourceGeneration;clearTimeout(timer);clearTimeout(explanationTimer)})
</script>
<style scoped>
.hint,small{color:var(--el-text-color-secondary);line-height:1.7}.controls{display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin:16px 0}.controls .el-select{width:280px;max-width:100%}.change{border:1px solid var(--el-border-color);border-radius:8px;padding:16px;margin-bottom:14px}.sides{display:grid;grid-template-columns:1fr 1fr;gap:18px}.sides section{min-width:0}.sides h4{margin:12px 0 6px}.sides pre,.source-text{white-space:pre-wrap;overflow-wrap:anywhere;font-family:inherit;line-height:1.8;background:var(--el-fill-color-light);padding:12px;border-radius:6px;max-height:55vh;overflow:auto}.sides .el-button{display:block;margin-top:8px}mark{background:var(--el-color-warning-light-7);color:var(--el-text-color-primary)}@media(max-width:650px){.sides{grid-template-columns:1fr}.change{padding:10px}}
.explain-controls{border:1px solid var(--el-border-color);border-radius:8px;padding:14px;margin-bottom:16px}.explain-controls>.el-select{width:260px;max-width:100%;margin:0 8px 10px 0}.explain-controls>.el-input{margin-bottom:12px}
.change>.el-checkbox{display:flex;margin-bottom:8px}
</style>
