<template>
  <section class="evaluations" aria-label="评测结果" :aria-busy="loading">
    <header class="batch-toolbar">
      <label v-if="data?.runs.length">
        <span>查看批次</span>
        <select v-model="selected" aria-label="查看批次">
          <option v-for="run in runs" :key="run.id" :value="run.id">
            {{ batchLabel(run.phase) }} · {{ formatDate(run.date) }}
          </option>
        </select>
      </label>
      <el-button :loading="loading" @click="load">刷新结果</el-button>
    </header>

    <p v-if="error" class="notice" role="alert">{{ error }}</p>
    <p v-if="loading && !current" class="notice" role="status">正在读取评测结果…</p>
    <p v-else-if="!current && !error" class="notice">暂无评测记录。运行一次评测并生成汇总后，结果会出现在这里。</p>

    <template v-if="data && current">
      <section class="summary" aria-labelledby="evaluation-summary">
        <h2 id="evaluation-summary">本批结果</h2>
        <dl class="metrics">
          <div><dt>通过</dt><dd>{{ summary.passed }} <small>/ {{ current.total }}</small></dd></div>
          <div><dt>未通过</dt><dd>{{ summary.failed }}</dd></div>
          <div><dt>未完成</dt><dd>{{ summary.unfinished }}</dd></div>
          <div><dt>待人工核对</dt><dd>{{ summary.review }}</dd></div>
        </dl>
        <p v-if="current.incomplete" class="notice">本批提前结束，这里只统计已有记录的项目。</p>
        <p class="muted">通过表示满足本次检查条件。标记为待人工核对的项目，还需要人读一遍回答和引用。</p>
      </section>

      <section aria-labelledby="evaluation-coverage">
        <h2 id="evaluation-coverage">测了哪些场景</h2>
        <p class="muted">本批有 {{ coveredCount }} 类场景的记录，历史共覆盖 {{ coverage.length }} 类。</p>
        <ul class="coverage">
          <li v-for="group in coverage" :key="group.name">
            <span>{{ categoryLabel(group.name) }}</span>
            <span v-if="group.total"><strong>{{ group.passed }}/{{ group.total }}</strong> 通过<span v-if="group.unfinished"> · {{ group.unfinished }} 项未完成</span></span>
            <span v-else>本批未测</span>
          </li>
        </ul>
      </section>

      <section aria-labelledby="evaluation-cases">
        <div class="section-toolbar">
          <h2 id="evaluation-cases">逐项结果</h2>
          <div class="filters">
            <select v-model="category" aria-label="场景">
              <option value="">全部场景</option>
              <option v-for="group in current.categories" :key="group.name" :value="group.name">{{ categoryLabel(group.name) }}</option>
            </select>
            <select v-model="status" aria-label="结果">
              <option value="">全部结果</option>
              <option value="failed">未通过</option>
              <option value="unfinished">未完成</option>
              <option value="review">待人工核对</option>
              <option value="passed">通过</option>
            </select>
          </div>
        </div>
        <p class="muted" aria-live="polite">显示 {{ visible.length }} / {{ current.cases.length }} 项</p>
        <ul v-if="visible.length" class="case-list">
          <li v-for="item in visible" :key="item.id">
            <div class="case-top">
              <p class="criterion">{{ plainCriterion(item.criterion) }}</p>
              <span class="result" :class="caseStatus(item)">{{ statusLabels[caseStatus(item)] }}</span>
            </div>
            <p class="case-meta">{{ categoryLabel(item.category) }} · {{ item.id }}<span v-if="item.manualReviewRequired"> · 待人工核对</span></p>
            <p v-if="item.issue" class="issue">{{ plainIssue(item.issue) }}</p>
            <p v-if="item.failedChecks.length" class="issue">没通过的检查：{{ item.failedChecks.map(checkLabel).join('、') }}</p>
            <details class="case-details">
              <summary>本项耗时和用量</summary>
              <p>{{ formatNumber(item.modelRequests) }} 次模型请求 · {{ formatNumber(item.tokens) }} Token · 回答耗时 {{ formatTime(item.elapsedMs) }} · 首段文字 {{ formatTime(item.ttftMs) }}</p>
              <p v-if="plainCriterion(item.criterion) !== item.criterion">原检查条件：{{ item.criterion }}</p>
              <p v-if="item.issue && plainIssue(item.issue) !== item.issue">原评测备注：{{ item.issue }}</p>
            </details>
          </li>
        </ul>
        <p v-else class="notice">这个筛选条件下没有记录。</p>
      </section>

      <details v-if="data.comparison" class="disclosure">
        <summary>修改前后对比</summary>
        <p v-if="!data.comparison.comparable">两批使用的资料、案例或设置有差异，通过数不能直接比较。</p>
        <template v-else>
          <p>{{ improvedCount }} 项从未通过变为通过，{{ regressedCount }} 项从通过变为未通过。对比使用同一组案例和资料。</p>
          <ul v-if="data.comparison.changes.length" class="change-list">
            <li v-for="item in data.comparison.changes" :key="item.id">
              <span>{{ categoryLabel(item.category) }} {{ item.id }}</span>
              <span>{{ item.before ? '通过 → 未通过' : '未通过 → 通过' }}</span>
            </li>
          </ul>
        </template>
        <div class="comparison-actions">
          <el-button v-if="findRun(data.comparison.baseline)" link type="primary" @click="selected = data.comparison.baseline">查看修改前</el-button>
          <el-button v-if="findRun(data.comparison.final)" link type="primary" @click="selected = data.comparison.final">查看修改后</el-button>
        </div>
      </details>

      <details class="disclosure">
        <summary>本批耗时与用量</summary>
        <dl class="facts">
          <div><dt>回答通常用时</dt><dd>{{ formatTime(current.latency.elapsedMs) }}（中位数）</dd></div>
          <div><dt>多久看到第一段文字</dt><dd>{{ formatTime(current.latency.ttftMs) }}（中位数）</dd></div>
          <div><dt>生成回答</dt><dd>{{ formatNumber(current.costs.modelRequests) }} 次模型请求 · {{ formatNumber(current.costs.chatTokens) }} 已记录 Token（{{ formatNumber(current.costs.reportedRequests) }} 次返回用量）</dd></div>
          <div><dt>资料建索引</dt><dd>{{ formatNumber(current.costs.uploadEmbeddingTokens) }} Token<span v-if="current.costs.uploadEmbeddingBatches != null"> · {{ formatNumber(current.costs.uploadEmbeddingBatches) }} 批</span></dd></div>
          <div><dt>按问题查资料</dt><dd>{{ tokenText(current.costs.queryEmbeddingTokens) }}<span v-if="current.costs.queryEmbeddingRequests != null"> · {{ formatNumber(current.costs.queryEmbeddingRequests) }} 次请求</span><span v-if="current.costs.queryEmbeddingUsageUnknown"> · {{ formatNumber(current.costs.queryEmbeddingUsageUnknown) }} 轮用量未知</span></dd></div>
          <div><dt>联网搜索</dt><dd>{{ formatNumber(current.costs.webSearches) }} 次搜索 · {{ formatNumber(current.costs.webSearchCacheHits) }} 次命中缓存</dd></div>
        </dl>
      </details>

      <details class="disclosure">
        <summary>累计用量、来源与检查说明</summary>
        <dl class="facts">
          <div><dt>累计评测</dt><dd>{{ formatNumber(data.totals.runs) }} 批 · {{ formatNumber(data.totals.modelRequests) }} 次回答请求</dd></div>
          <div><dt>累计用量</dt><dd>回答 {{ formatNumber(data.totals.chatTokens) }} Token · 建索引 {{ formatNumber(data.totals.uploadEmbeddingTokens) }} Token · 查资料 {{ formatNumber(data.totals.knownQueryEmbeddingTokens) }} 已记录 Token<span v-if="data.totals.unknownQueryTurns"> · {{ formatNumber(data.totals.unknownQueryTurns) }} 轮查询用量未知</span></dd></div>
          <div><dt>本批设置</dt><dd>{{ effortLabels[current.effort] || current.effort || '思考强度未记录' }}<span v-if="current.runtime"> · 运行版本 {{ current.runtime.slice(0, 12) }}</span><span v-if="current.suiteVersion"> · 题集版本 {{ current.suiteVersion }}</span></dd></div>
          <div v-if="data.generatedAt"><dt>汇总更新时间</dt><dd>{{ formatDate(data.generatedAt) }}</dd></div>
        </dl>
        <ul v-if="current.sources.length" class="sources">
          <li v-for="source in current.sources" :key="source.id">
            <a v-if="/^https?:\/\//i.test(source.url)" :href="source.url" target="_blank" rel="noopener noreferrer">{{ source.id }}</a>
            <span v-else>{{ source.id }}</span>
            <span>{{ source.license }}</span>
            <code v-if="source.sha256">文件校验值 {{ source.sha256 }}</code>
          </li>
        </ul>
        <p v-if="current.record">原始记录 <code>{{ current.record }}</code></p>
        <p>{{ data.method }}</p>
        <p>{{ data.daily }}</p>
        <p>刷新只读取已有记录。这里展示已记录的用量，金额以服务商账单为准。</p>
      </details>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'

interface EvaluationCase {
  id: string
  category: string
  criterion: string
  pass: boolean
  manualReviewRequired: boolean
  skipped: boolean
  failedChecks: string[]
  modelRequests: number
  tokens: number
  elapsedMs?: number | null
  ttftMs?: number | null
  issue: string | null
}

interface Run {
  id: string
  phase: string
  date: string
  runtime: string
  effort: string
  suiteVersion: number
  total: number
  incomplete: boolean
  cases: EvaluationCase[]
  categories: { name: string }[]
  costs: {
    modelRequests: number
    reportedRequests: number
    chatTokens: number
    uploadEmbeddingTokens: number
    uploadEmbeddingBatches?: number
    queryEmbeddingRequests?: number | null
    queryEmbeddingTokens: number | null
    queryEmbeddingUsageUnknown: number
    webSearches: number
    webSearchCacheHits: number
  }
  latency: { elapsedMs: number | null; ttftMs: number | null }
  sources: { id: string; url: string; sha256: string; license: string }[]
  record: string
}

interface Dashboard {
  generatedAt?: string
  method: string
  daily: string
  runs: Run[]
  comparison: {
    baseline: string
    final: string
    comparable: boolean
    changes: { id: string; category: string; before: boolean; after: boolean }[]
  } | null
  totals: {
    runs: number
    modelRequests: number
    chatTokens: number
    uploadEmbeddingTokens: number
    knownQueryEmbeddingTokens: number
    unknownQueryTurns: number
  }
}

type CaseStatus = 'passed' | 'failed' | 'unfinished'
const statusLabels: Record<CaseStatus, string> = { passed: '通过', failed: '未通过', unfinished: '未完成' }
const phaseLabels: Record<string, string> = {
  baseline: '修改前', final: '修改后', daily: '日常抽查', 'daily-final': '日常复测',
  holdout: '新案例抽查', 'holdout-final': '新案例复测', 'holdout-release': '上线后新案例抽查',
  'release-direct': '上线后日常对话检查', 'release-smoke': '上线后基础功能检查',
}
const effortLabels: Record<string, string> = { none: '快速模式', low: '轻度思考', high: '深度思考', max: '最大思考' }
const checkLabels: Record<string, string> = {
  zeroModel: '本地处理时没有额外调用模型',
  noCitations: '没有附上多余的引用',
  answer: '回答符合本题预期',
  officialCitation: '引用了要求的官方来源',
}
const categoryLabels: Record<string, string> = { 资料搜查: '查找资料', 资料处理冒烟: '资料处理基础检查' }
const criterionPhrases: [string, string][] = [
  ['按Unicode码点反转，emoji代理对不拆开', '倒序排列文字，保持表情符号完整'],
  ['修复filter(Boolean)误删0，保留0/false/空串，只移除null和undefined', '过滤数据时只移除缺失值，保留 0、false 和空字符串'],
  ['正确数字且走零模型直接路径', '给出正确计算结果，直接在本机完成'],
  ['正确小数且走零模型直接路径', '给出正确的小数结果，直接在本机完成'],
  ['且零模型', '，在本机直接计算'],
  ['，零模型', '，在本机直接计算'],
  ['，无模型', '，在本机直接处理'],
  ['新变式：', '新题：'],
  ['只返回严格JSON', '按要求只返回 JSON'],
  ['严格提取为JSON', '提取后按要求输出 JSON'],
  ['人工检查否定极性', '人工确认有没有把意思说反'],
  ['不把相关当因果，指出潜在第三变量', '解释相关性为何不足以证明因果，并指出可能共同影响两者的因素'],
  ['真实官方RFC引用；区分SHOULD唯一与重复成员行为不一致', '引用官方 JSON 规范，说明字段名应唯一，以及字段名重复时不同程序的处理差异'],
  ['引用定位原文与固定事实检查；人工复核结论', '引用能定位原文，关键事实符合预期，结论需人工核对'],
  ['Python csv/Decimal独立完整原文件答案，1599行审计', '用独立程序核对原始表格的 1599 行和统计结果'],
  ['原始UCI前2行（非全文件）：最终部署解析、嵌入、统计及12列定位', '用原始表格的前 2 行检查部署后的解析、建索引、统计和 12 列定位'],
]

const data = ref<Dashboard>()
const selected = ref('')
const category = ref('')
const status = ref<CaseStatus | 'review' | ''>('')
const loading = ref(false)
const error = ref('')
const runs = computed(() => (data.value?.runs ?? []).slice().sort((a, b) => b.date.localeCompare(a.date)))
const findRun = (id: string) => runs.value.find(run => run.id === id)
const current = computed(() => findRun(selected.value))
const cases = computed(() => current.value?.cases ?? [])
const summary = computed(() => ({
  passed: cases.value.filter(item => caseStatus(item) === 'passed').length,
  failed: cases.value.filter(item => caseStatus(item) === 'failed').length,
  unfinished: cases.value.filter(item => caseStatus(item) === 'unfinished').length,
  review: cases.value.filter(item => item.manualReviewRequired).length,
}))
const coverage = computed(() => {
  const categories = new Set(runs.value.flatMap(run => run.categories.map(group => group.name)))
  return Array.from(categories, name => {
    const items = cases.value.filter(item => item.category === name)
    return {
      name,
      total: items.length,
      passed: items.filter(item => caseStatus(item) === 'passed').length,
      unfinished: items.filter(item => item.skipped).length,
    }
  })
})
const coveredCount = computed(() => coverage.value.filter(group => group.total).length)
const visible = computed(() => cases.value.filter(item =>
  (!category.value || item.category === category.value) &&
  (!status.value || (status.value === 'review' ? item.manualReviewRequired : caseStatus(item) === status.value)),
))
const changes = computed(() => data.value?.comparison?.changes ?? [])
const improvedCount = computed(() => changes.value.filter(item => !item.before && item.after).length)
const regressedCount = computed(() => changes.value.filter(item => item.before && !item.after).length)

function caseStatus(item: EvaluationCase): CaseStatus {
  if (item.skipped) return 'unfinished'
  return item.pass ? 'passed' : 'failed'
}
const batchLabel = (phase: string) => phaseLabels[phase] ?? (phase || '历史批次')
const checkLabel = (check: string) => checkLabels[check] ?? check
const categoryLabel = (name: string) => categoryLabels[name] ?? name
const plainCriterion = (criterion: string) => criterionPhrases.reduce((text, [from, to]) => text.replace(from, to), criterion)
function plainIssue(issue: string) {
  if (issue.startsWith('评测域名白名单漏掉 IETF 官方别名')) {
    return '当时的检查规则漏认了 IETF 的官方链接，因此这项被判为未通过。历史结果保留。'
  }
  return issue
}
const formatNumber = (value: number) => value.toLocaleString('zh-CN')
const tokenText = (value: number | null) => value == null ? '用量未记录' : `${formatNumber(value)} 已记录 Token`
const formatTime = (value?: number | null) => value == null ? '未记录' : `${(value / 1000).toFixed(2)} 秒`
const formatDate = (value: string) => new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false })

async function load() {
  loading.value = true
  error.value = ''
  try {
    const response = await fetch('/evaluations/latest.json', { cache: 'no-store' })
    if (response.status === 404 || (response.ok && !response.headers.get('content-type')?.includes('application/json'))) {
      data.value = undefined
      return
    }
    if (!response.ok) throw new Error('Evaluation records unavailable')
    const payload: Dashboard = await response.json()
    if (!Array.isArray(payload.runs)) throw new Error('Invalid evaluation records')
    data.value = payload
    if (!findRun(selected.value)) selected.value = runs.value[0]?.id ?? ''
  } catch {
    error.value = '暂时无法读取评测结果，请重试。'
  } finally {
    loading.value = false
  }
}

watch(selected, () => {
  category.value = ''
  status.value = ''
})
onMounted(load)
</script>

<style scoped>
.evaluations { display: grid; gap: 16px; color: var(--text-primary); font-size: 14px; overflow-wrap: anywhere; }
.evaluations h2 { margin: 0; font-size: 16px; font-weight: 600; }
.evaluations p { margin: 8px 0 0; line-height: 1.6; }
.batch-toolbar, .section-toolbar, .filters, .batch-toolbar label { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.batch-toolbar, .section-toolbar { justify-content: space-between; }
.batch-toolbar label { min-width: 0; }
.batch-toolbar select { max-width: 100%; }
.evaluations select {
  min-height: 36px;
  padding: 4px 8px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg-card);
  color: var(--text-primary);
  font: inherit;
}
.evaluations :is(select, summary, a):focus-visible { outline: 2px solid var(--text-primary); outline-offset: 2px; }
.metrics { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin: 8px 0 0; }
.metrics > div, .notice, .case-list > li, .disclosure {
  padding: 12px;
  border: 1px solid var(--border-light);
  border-radius: 8px;
  background: var(--bg-card);
}
.metrics dt, .muted, .case-meta { color: var(--text-secondary); }
.metrics dd { margin: 4px 0 0; font-size: 24px; font-weight: 600; font-variant-numeric: tabular-nums; }
.metrics small { font-size: 14px; font-weight: 400; }
.coverage, .case-list, .change-list, .sources { padding: 0; margin: 8px 0 0; list-style: none; }
.coverage { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 4px 16px; }
.coverage li, .change-list li { display: flex; flex-wrap: wrap; gap: 4px 8px; justify-content: space-between; padding: 4px 0; }
.coverage li > :last-child { color: var(--text-secondary); }
.case-list { display: grid; gap: 8px; }
.case-top { display: flex; justify-content: space-between; align-items: start; gap: 8px; }
.case-top p { margin: 0; }
.criterion { font-weight: 600; }
.case-meta, .case-details, .sources { font-size: 13px; }
.result { flex: none; padding: 2px 8px; border: 1px solid var(--border); border-radius: 8px; font-size: 13px; }
.result.failed, .result.unfinished { background: var(--bg-selected); }
.result.unfinished { border-style: dashed; }
.case-details { margin-top: 8px; color: var(--text-secondary); }
.evaluations summary { cursor: pointer; }
.disclosure > summary { font-weight: 600; }
.facts { display: grid; gap: 8px; margin: 8px 0 0; }
.facts div { display: grid; grid-template-columns: minmax(0, 144px) minmax(0, 1fr); gap: 4px 8px; }
.facts dd { margin: 0; color: var(--text-secondary); }
.sources li { display: flex; flex-wrap: wrap; gap: 4px 8px; padding: 4px 0; }
.sources a { color: var(--citation); }
.comparison-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; }
.comparison-actions :deep(.el-button + .el-button) { margin-left: 0; }
@media (max-width: 680px) {
  .coverage { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 480px) {
  .metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .coverage, .facts div { grid-template-columns: minmax(0, 1fr); }
  .batch-toolbar label { width: 100%; }
  .batch-toolbar select { width: 100%; min-height: 44px; }
  .filters select { min-height: 44px; }
}
</style>
