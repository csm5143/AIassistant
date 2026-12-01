<template>
  <el-dialog v-model="visible" title="文档版本" width="min(820px, 94vw)" append-to-body>
    <p class="hint">检索默认使用当前有效版本。新版本处理成功后自动启用；失败时继续使用旧版本。版本号表示上传顺序，不代表制度生效日期。</p>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <div class="tools">
      <label v-if="document?.sourceKind !== 'FOLDER'" class="upload">
        <span>上传新版本</span>
        <input type="file" :disabled="busy" accept=".pdf,.txt,.md,.doc,.docx,.xls,.xlsx,.csv" @change="upload" />
      </label>
      <span v-else>绑定文档请修改原文件，再同步文件夹。</span>
      <el-button :loading="loading" :disabled="busy" @click="load">刷新</el-button>
      <el-button :disabled="versions.filter(v=>v.status==='READY').length < 2" @click="showComparison=true">对比两个版本</el-button>
    </div>
    <div v-for="version in versions" :key="version.id" class="version">
      <div class="version-meta">
        <strong>v{{ version.versionNumber || 1 }} · {{ version.filename }}</strong>
        <span v-if="version.versionLabel">{{ version.versionLabel }}</span>
        <small v-if="version.changeNote" style="white-space:pre-wrap">变更说明：{{ version.changeNote }}</small>
        <span>{{ version.activeVersion ? '当前有效' : '历史 / 候选' }} · {{ labels[version.status] || version.status }}</span>
        <small>{{ version.createdAt }} · {{ version.sizeBytes }} 字节</small>
        <small v-if="version.contentHash" class="hash" :title="version.contentHash">SHA-256 {{ version.contentHash.slice(0, 12) }}…</small>
        <small v-else>旧资料未保存原件哈希；原文件可能已变化。</small>
        <small v-if="version.errorMessage">{{ version.errorMessage }}</small>
      </div>
      <div class="actions">
        <el-button v-if="version.status === 'READY'" size="small" type="primary" :disabled="busy" @click="askVersion(version)">使用 v{{ version.versionNumber || 1 }} 提问</el-button>
        <el-button size="small" :disabled="busy" @click="emit('preview', version)">预览此版本</el-button>
        <el-button size="small" :disabled="busy" @click="editInfo(version)">填写版本说明</el-button>
        <el-popconfirm v-if="version.status === 'READY' && !version.activeVersion" title="将此版本设为检索依据？已有回答和原文记录保留。" @confirm="activate(version)">
          <template #reference><el-button size="small" :disabled="busy">设为有效版本</el-button></template>
        </el-popconfirm>
      </div>
    </div>
    <p v-if="versions.length === 0 && !loading" class="hint">暂无版本记录。</p>
    <el-collapse><el-collapse-item title="版本操作记录（最近200条）" name="audit">
      <p class="hint">仅记录此功能启用后的操作；旧版本的历史操作人和时间未补写。</p>
      <p v-for="event in events" :key="event.id">{{ event.createdAt }} · {{ event.actorType === 'SYSTEM' ? '系统' : '文档所有者' }} · {{ eventLabels[event.action] || event.action }} · {{ versionName(event.versionId) }}{{ event.previousVersionId ? `（此前 ${versionName(event.previousVersionId)}）` : '' }}</p>
      <p v-if="!events.length">暂无已记录操作。</p>
    </el-collapse-item></el-collapse>
  </el-dialog>
  <VersionComparison v-model="showComparison" :versions="versions" @preview="version=>emit('preview',version)" />
  <el-dialog v-model="infoVisible" title="版本说明" width="min(600px, 94vw)" append-to-body>
    <p class="hint">名称与说明由你填写，不改变原文和版本生效状态。</p>
    <el-input v-model="infoLabel" aria-label="版本名称" placeholder="版本名称（可选）" maxlength="100" show-word-limit />
    <el-input v-model="infoNote" aria-label="变更说明" placeholder="变更说明（可选）" type="textarea" :rows="5" maxlength="2000" show-word-limit style="margin-top:16px" />
    <el-alert v-if="infoError" :title="infoError" type="error" :closable="false" />
    <template #footer><el-button type="primary" :loading="busy" @click="saveInfo">保存说明</el-button></template>
  </el-dialog>
</template>
<script setup lang="ts">
import { computed, ref, watch, onUnmounted } from 'vue'
import api, { createSession, type KbDocument } from '@/api'
import { useChatStore } from '@/stores/chat'
import { useRouter } from 'vue-router'
import VersionComparison from './VersionComparison.vue'
const showComparison=ref(false)
const chatStore=useChatStore(), router=useRouter()
const props = defineProps<{modelValue: boolean; document: KbDocument | null}>()
const emit = defineEmits<{'update:modelValue':[boolean]; changed:[]; preview:[KbDocument]}>()
const visible = computed({get:()=>props.modelValue,set:v=>emit('update:modelValue',v)})
const versions = ref<KbDocument[]>([]), loading = ref(false), busy = ref(false), error = ref('')
const events=ref<{id:string;versionId:string;previousVersionId:string|null;actorType:string;action:string;createdAt:string}[]>([])
const eventLabels:Record<string,string>={ACTIVATE:'设为有效版本',AUTO_ACTIVATE:'处理完成后自动启用',CREATE_VERSION:'创建新版本',ANNOTATE:'修改版本说明'}
const infoVisible=ref(false),infoId=ref(''),infoLabel=ref(''),infoNote=ref(''),infoError=ref('')
function versionName(id:string){const version=versions.value.find(v=>v.id===id);return version?`v${version.versionNumber || 1}`:id}
function editInfo(version:KbDocument){infoId.value=version.id;infoLabel.value=version.versionLabel || '';infoNote.value=version.changeNote || '';infoError.value='';infoVisible.value=true}
async function saveInfo(){if(busy.value)return;busy.value=true;infoError.value='';try{await api.patch(`/knowledge/documents/${infoId.value}/version-info`,{versionLabel:infoLabel.value,changeNote:infoNote.value});infoVisible.value=false;await load()}catch(e:any){infoError.value=e.response?.data?.message || e.message || '保存失败'}finally{busy.value=false}}
const labels: Record<string,string> = {PENDING:'排队中',PROCESSING:'解析中',VECTORIZING:'索引中',READY:'索引完成',FAILED:'解析失败',VECTOR_FAILED:'索引失败'}
let request = 0, timer: ReturnType<typeof setTimeout> | undefined
async function load() {
  clearTimeout(timer)
  if(!props.document || !visible.value)return
  const current=++request; loading.value=true
  try {
    const [{data},{data:audit}]=await Promise.all([api.get(`/knowledge/documents/${props.document.id}/versions`),api.get(`/knowledge/documents/${props.document.id}/version-events`)])
    if(current!==request || !visible.value)return
    versions.value=data.data;events.value=audit.data; error.value=''
    if(versions.value.some(v=>['PENDING','PROCESSING','VECTORIZING'].includes(v.status)||v.autoActivate))
      timer=setTimeout(load,2000)
    emit('changed')
  } catch(e:any){if(current===request)error.value=e.response?.data?.message || '版本记录加载失败'}
  finally {if(current===request)loading.value=false}
}
async function upload(event:Event) {
  const input=event.target as HTMLInputElement, file=input.files?.[0]; input.value=''
  if(!file || !props.document)return
  if(!file.size || file.size>100*1024*1024){error.value='文件不能为空且不能超过100MiB';return}
  busy.value=true;error.value=''
  try {const body=new FormData();body.append('file',file);await api.post(`/knowledge/documents/${props.document.id}/versions`,body,{timeout:120000});await load()}
  catch(e:any){error.value=e.response?.data?.message || '上传失败，当前有效版本保留'}
  finally{busy.value=false}
}
async function askVersion(version:KbDocument) {
  if(busy.value)return
  busy.value=true;error.value=''
  try{
    const {data}=await createSession({title:`${version.filename} · v${version.versionNumber || 1}`,model:chatStore.selectedModel,thinkingEffort:chatStore.selectedThinkingEffort,answerMode:'LOCAL',knowledgeMode:'SELECTED',knowledgeSelectionJson:JSON.stringify({collectionIds:[version.collectionId],documentIds:[version.id],versionSelection:{mode:'PINNED',versionIds:[version.id]}})})
    await chatStore.fetchSessions();visible.value=false;await router.push(`/chat/${data.data.id}`)
  }catch(e:any){error.value=e.response?.data?.message || e.message || '无法创建历史版本对话'}
  finally{busy.value=false}
}
async function activate(version:KbDocument) {
  busy.value=true;error.value=''
  try{await api.post(`/knowledge/documents/${version.id}/activate`);await load()}
  catch(e:any){error.value=e.response?.data?.message || '版本切换失败'}
  finally{busy.value=false}
}
watch(()=>[props.modelValue,props.document?.id],()=>{++request;clearTimeout(timer);versions.value=[];error.value='';if(visible.value)load()})
onUnmounted(()=>{++request;clearTimeout(timer)})
</script>
<style scoped>
.hint {color:var(--el-text-color-secondary);line-height:1.7}.tools,.actions{display:flex;gap:10px;align-items:center;flex-wrap:wrap}.tools{margin:16px 0}.upload{position:relative;border:1px solid var(--el-border-color);border-radius:6px;padding:8px 12px;overflow:hidden}.upload input{position:absolute;inset:0;opacity:0;cursor:pointer;width:100%}.version{padding:16px 0;border-top:1px solid var(--el-border-color);display:flex;justify-content:space-between;gap:14px;flex-wrap:wrap}.version-meta{display:flex;flex-direction:column;gap:7px;min-width:0;overflow-wrap:anywhere}.version-meta small{color:var(--el-text-color-secondary)}
</style>
