<script setup lang="ts">
/**
 * 审批流设置（系统管理 / 审批流设置）
 * ---------------------------------------------------------------------
 * 交互模式：
 *   - 页面只展示已配置的审批流列表（行卡：菜单 + 节点 + 步骤摘要 + 状态）。
 *   - 工具栏"新增审批流" / 列表行"编辑"  →  弹出审批流弹窗。
 *   - 弹窗内编辑：基本信息（菜单/节点/作用域/数据隔离）+ 审批步骤表。
 *   - "保存"  写回后端，刷新列表。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { Teleport } from 'vue'
import {
  AlertCircle,
  Check,
  CheckCircle2,
  ClipboardCheck,
  Edit3,
  FileText,
  GitBranch,
  GitMerge,
  Layers,
  LayoutDashboard,
  ListTree,
  Plus,
  RefreshCw,
  Save,
  Search,
  Settings2,
  Trash2,
  X
} from '@lucide/vue'
import {
  createApprovalFlow,
  previewAssignments,
  applyAssignments,
  fetchApprovalFlowOptions,
  fetchApprovalFlows,
  updateApprovalFlow,
  type ApprovalFlowNodeOption,
  type ApprovalFlowOptions,
  type ApprovalFlowPayload,
  type ApprovalFlowRow,
  type ApprovalFlowStep
} from '../../api/approvalFlows'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import { useNotify } from '../../composables/useNotify'

import { useAuthStore } from '../../stores/auth'

const auth = useAuthStore()
const notify = useNotify()
const assigning = ref(false)

async function assignManagers(flowId: number) {
  if (assigning.value) return
  assigning.value = true
  try {
    const plan = await previewAssignments(flowId)
    const summary = `当前待办 ${plan.pending} 个，后续节点 ${plan.waiting} 个，跳过 ${plan.skipped} 个。`
    if (!plan.pending && !plan.waiting) {
      notify.warning(summary + '没有可补派的节点，请核对原步骤、科室和负责人权限。')
      return
    }
    if (!window.confirm([summary, ...plan.assignments,
      '仅补派本流程未办理且缺少负责人的节点，保留原审批记录。确认执行？'].join('\n'))) return
    const result = await applyAssignments(flowId, plan.version)
    notify.success(`已补派 ${result.pending + result.waiting} 个节点，跳过 ${result.skipped} 个`)
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '补派失败，请重新预览')
  } finally {
    assigning.value = false
  }
}


const scopeOptions = [
  { value: 'global',     label: '全局' },
  { value: 'department', label: '科室' },
  { value: 'warehouse',  label: '库房' },
  { value: 'role',       label: '角色' }
]

const dataScopeOptions = [
  { value: 1, label: '全部数据'   },
  { value: 2, label: '本部门数据' },
  { value: 3, label: '本部门及下级' },
  { value: 4, label: '仅本人数据' }
]

const featureNameMap: Record<string, string> = {
  'pending-product-catalog': '待审批目录',
  'purchase-management':     '采购管理',
  'receiving-acceptance':    '收货验收',
  'department-requisition':  '科室申领',
  'stocktaking-management':  '盘点管理',
  'batch-price-adjustment':  '价格调整',
  'settlement-reconciliation': '结算对账'
}

const nodeNameMap: Record<string, string> = {
  'initial-review':           '目录顺序审批',
  'demand-review':            '采购需求审核',
  'order-approval':           '采购订单审批',
  'receiving-approval':       '收货验收审批',
  'requisition-approval':     '申领审批',
  'stocktaking-approval':     '盘点审批',
  'price-adjustment-approval':'调价审批',
  'settlement-confirm':       '结算确认'
}

// ── 数据 ─────────────────────────────────────────────────────────────────────
const rows = ref<ApprovalFlowRow[]>([])
const options = ref<ApprovalFlowOptions>({
  nodes: [],
  roles: [],
  users: [],
  departments: []
})
const loading = ref(false)
const saving = ref(false)
const message = ref('')
const error = ref('')

const keyword = ref('')
const status = ref('')
const activeFeatureCode = ref('')

// ── 弹窗状态 ─────────────────────────────────────────────────────────────────
const dialogOpen = ref(false)
const dialogMode = ref<'new' | 'edit'>('new')
const editingFlowId = ref<number | null>(null)
const dialogForm = reactive<ApprovalFlowPayload>({
  featureCode: '',
  featureName: '',
  nodeCode: '',
  nodeName: '',
  scopeType: 'global',
  scopeId: 'default',
  dataScope: 1,
  status: 1,
  remark: '',
  steps: []
})

// ── 计算 ─────────────────────────────────────────────────────────────────────
const featureGroups = computed(() => {
  const map = new Map<string, { featureCode: string; featureName: string; count: number }>()
  for (const node of options.value.nodes) {
    if (!map.has(node.featureCode)) {
      map.set(node.featureCode, {
        featureCode: node.featureCode,
        featureName: featureLabel(node),
        count: 0
      })
    }
  }
  for (const row of rows.value) {
    const item = map.get(row.featureCode)
    if (item) item.count += 1
  }
  return Array.from(map.values())
})

const featureNodes = computed(() =>
  activeFeatureCode.value
    ? options.value.nodes.filter((node) => node.featureCode === activeFeatureCode.value)
    : options.value.nodes
)

const filteredRows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return rows.value
  return rows.value.filter((row) =>
    row.featureName?.toLowerCase().includes(kw) ||
    row.nodeName?.toLowerCase().includes(kw) ||
    (row.remark ?? '').toLowerCase().includes(kw) ||
    (row.scopeId ?? '').toLowerCase().includes(kw)
  )
})

// 弹窗内可用的菜单列表（按"全部菜单"或当前活动菜单过滤）
const dialogNodeOptions = computed(() => {
  // 编辑模式锁定原菜单；新增模式可切
  if (dialogMode.value === 'edit' && dialogForm.featureCode) {
    return options.value.nodes.filter(n => n.featureCode === dialogForm.featureCode)
  }
  return options.value.nodes
})

const dialogFeatureCode = computed({
  get: () => dialogForm.featureCode,
  set: (v: string) => {
    const node = options.value.nodes.find(n => n.featureCode === v)
    if (!node) return
    dialogForm.featureCode = node.featureCode
    dialogForm.featureName = featureLabel(node)
    dialogForm.nodeCode = node.nodeCode
    dialogForm.nodeName = nodeLabel(node)
  }
})

// 弹窗内步骤的若干只读统计
const stepSummary = computed(() => {
  const total = dialogForm.steps.length
  const enabled = dialogForm.steps.filter(s => s.status === 1).length
  return { total, enabled }
})

// ── 工具函数 ─────────────────────────────────────────────────────────────────
function cleanText(value: string | undefined, fallback: string) {
  if (!value || /\?{2,}|�|锟/.test(value)) {
    return fallback
  }
  return value
}

function featureLabel(item: { featureCode: string; featureName?: string }) {
  return cleanText(item.featureName, featureNameMap[item.featureCode] ?? '审批流')
}

function nodeLabel(item: { nodeCode: string; nodeName?: string }) {
  return cleanText(item.nodeName, nodeNameMap[item.nodeCode] ?? '审批节点')
}

function scopeName(value?: string) {
  return scopeOptions.find(s => s.value === value)?.label ?? value ?? '-'
}

function dataScopeName(value?: number) {
  return dataScopeOptions.find(s => s.value === value)?.label ?? '全部数据'
}

function roleName(roleId?: number) {
  return options.value.roles.find(r => r.roleId === roleId)?.roleName ?? '未指定角色'
}

function userName(userId?: number) {
  return options.value.users.find(u => u.userId === userId)?.realName ?? '未指定人员'
}

function deptName(deptId?: number) {
  return options.value.departments.find(d => d.deptId === deptId)?.deptName ?? '单据科室负责人'
}

function emptyStep(order: number): ApprovalFlowStep {
  return {
    stepOrder: order,
    stepName: `第 ${order} 级审批`,
    approverType: 'role',
    minApprovals: 1,
    allowSelfApprove: false,
    dataScope: 1,
    status: 1
  }
}

function copyStep(step: ApprovalFlowStep): ApprovalFlowStep {
  return {
    stepId: step.stepId,
    stepOrder: step.stepOrder,
    stepName: step.stepName,
    approverType: step.approverType,
    roleId: step.roleId,
    userId: step.userId,
    deptId: step.deptId,
    minApprovals: step.minApprovals,
    allowSelfApprove: step.allowSelfApprove,
    dataScope: step.dataScope,
    status: step.status
  }
}

// ── 加载 ─────────────────────────────────────────────────────────────────────
async function loadAll() {
  loading.value = true
  error.value = ''
  try {
    const [optionRows, flowRows] = await Promise.all([
      fetchApprovalFlowOptions(),
      fetchApprovalFlows({
        featureCode: activeFeatureCode.value,
        keyword: keyword.value,
        status: status.value
      })
    ])
    options.value = optionRows
    rows.value = flowRows
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '审批流配置加载失败')
  } finally {
    loading.value = false
  }
}

function selectFeature(featureCode: string) {
  activeFeatureCode.value = featureCode
  loadAll()
}

function resetQuery() {
  keyword.value = ''
  status.value = ''
  loadAll()
}

// ── 弹窗 ─────────────────────────────────────────────────────────────────────
function openCreateDialog() {
  notify.success('')
  error.value = ''
  dialogMode.value = 'new'
  editingFlowId.value = null

  // 默认选当前活动菜单的第一个节点；若无则选系统首个节点
  const targetNode = (activeFeatureCode.value
    ? options.value.nodes.find(n => n.featureCode === activeFeatureCode.value)
    : options.value.nodes[0]) ?? options.value.nodes[0]

  Object.assign(dialogForm, {
    featureCode: targetNode?.featureCode ?? '',
    featureName: targetNode ? featureLabel(targetNode) : '',
    nodeCode: targetNode?.nodeCode ?? '',
    nodeName: targetNode ? nodeLabel(targetNode) : '',
    scopeType: 'global',
    scopeId: 'default',
    dataScope: 1,
    status: 1,
    remark: '',
    deptId: undefined,
    steps: [emptyStep(1)]
  })
  dialogOpen.value = true
}

function openEditDialog(row: ApprovalFlowRow) {
  notify.success('')
  error.value = ''
  dialogMode.value = 'edit'
  editingFlowId.value = row.flowId
  Object.assign(dialogForm, {
    featureCode: row.featureCode,
    featureName: featureLabel(row),
    nodeCode: row.nodeCode,
    nodeName: nodeLabel(row),
    scopeType: row.scopeType,
    scopeId: row.scopeId,
    dataScope: row.dataScope,
    status: row.status,
    remark: row.remark ?? '',
    deptId: row.deptId,
    steps: row.steps.length ? row.steps.map(step => copyStep(step)) : [emptyStep(1)]
  })
  dialogOpen.value = true
}

function closeDialog() {
  dialogOpen.value = false
  editingFlowId.value = null
  dialogMode.value = 'new'
}

function addStep() {
  const nextOrder = Math.max(0, ...dialogForm.steps.map(s => Number(s.stepOrder) || 0)) + 1
  dialogForm.steps.push(emptyStep(nextOrder))
}

function removeStep(index: number) {
  if (dialogForm.steps.length === 1) {
    error.value = '审批流至少需要一个步骤'
    return
  }
  dialogForm.steps.splice(index, 1)
  dialogForm.steps.forEach((step, i) => { step.stepOrder = i + 1 })
}

function normalizeStepOrders() {
  dialogForm.steps.forEach((step, i) => {
    step.stepOrder = Number(step.stepOrder) || i + 1
  })
}

function validateSteps(): string {
  const orders = new Set<number>()
  for (const step of dialogForm.steps) {
    const order = Number(step.stepOrder)
    if (!Number.isInteger(order) || order < 1) return '审批顺序必须填写大于 0 的整数'
    if (orders.has(order)) return '审批顺序不能重复，请调整后再保存'
    orders.add(order)
    if (!step.stepName?.trim()) return '审批步骤名称不能为空'
    if (step.approverType === 'role' && !step.roleId) return '按角色审批时必须选择角色'
    if (step.approverType === 'user' && !step.userId) return '指定人员审批时必须选择人员'
    if (step.approverType === 'dept_manager' && step.deptId && step.userId &&
      !options.value.users.some(u => u.userId === step.userId && u.deptId === step.deptId)) return '负责人必须属于所选科室'
    if (step.approverType === 'dept_manager' && !step.userId) return '部门负责人审批必须选择负责人用户'
  }
  return ''
}

function setStepApproverType(step: ApprovalFlowStep, type: string) {
  step.approverType = type
}

async function saveDialog() {
  notify.success('')
  error.value = ''
  normalizeStepOrders()
  const validationMessage = validateSteps()
  if (validationMessage) {
    error.value = validationMessage
    return
  }
  const orderedSteps = [...dialogForm.steps]
    .map(step => copyStep(step))
    .sort((a, b) => Number(a.stepOrder) - Number(b.stepOrder))

  const payload: ApprovalFlowPayload = {
    featureCode: dialogForm.featureCode,
    featureName: dialogForm.featureName,
    nodeCode: dialogForm.nodeCode,
    nodeName: dialogForm.nodeName,
    scopeType: dialogForm.scopeType,
    scopeId: dialogForm.scopeId || 'default',
    dataScope: Number(dialogForm.dataScope),
    status: Number(dialogForm.status),
    remark: dialogForm.remark,
    deptId: dialogForm.deptId,
    steps: orderedSteps
  }

  saving.value = true
  try {
    if (editingFlowId.value) {
      await updateApprovalFlow(editingFlowId.value, payload)
      notify.success('审批流配置已更新')
    } else {
      await createApprovalFlow(payload)
      notify.success('审批流已新增')
    }
    dialogOpen.value = false
    await loadAll()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '审批流保存失败')
  } finally {
    saving.value = false
  }
}

// 状态切换（行内快捷）
async function toggleStatus(row: ApprovalFlowRow) {
  const next = row.status === 1 ? 0 : 1
  try {
    const res = await import('../../api/approvalFlows')
    await res.updateApprovalFlowStatus(row.flowId, next)
    message.value = next === 1 ? '审批流已启用' : '审批流已停用'
    await loadAll()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '状态切换失败')
  }
}

onMounted(loadAll)
</script>

<template>
  <div class="sys-page spd-unified-list">

    <MdPageHeader
      title="审批流设置"
      :loading="loading"
      :show-refresh="false"
      @refresh="loadAll"
    />

    <!-- Tab（菜单分组） -->
    <div class="sys-tabs">
      <button type="button" :class="['sys-tab', { active: activeFeatureCode === '' }]" @click="selectFeature('')">
        <Layers :size="14" /> 全部菜单
        <span class="sys-tab-count">{{ rows.length }}</span>
      </button>
      <button v-for="feature in featureGroups" :key="feature.featureCode" type="button"
        :class="['sys-tab', { active: activeFeatureCode === feature.featureCode }]"
        @click="selectFeature(feature.featureCode)">
        <ClipboardCheck :size="14" /> {{ featureLabel(feature) }}
        <span class="sys-tab-count">{{ feature.count }}</span>
      </button>
    </div>

    <!-- 工具栏 -->
    <div class="sys-toolbar-panel">
      <div class="sys-toolbar-search">
        <i class="sys-toolbar-search-icon"><Search :size="15" /></i>
        <input v-model.trim="keyword" placeholder="菜单 / 节点 / 备注 / 作用对象" @keyup.enter="loadAll" />
        <select v-model="status" class="sys-toolbar-status">
          <option value="">全部状态</option>
          <option value="1">启用</option>
          <option value="0">停用</option>
        </select>
      </div>
      <div class="sys-toolbar-actions">
        <SpdButton label="重置" tone="neutral" @click="resetQuery">
          <template #icon><RefreshCw :size="15" /></template>
        </SpdButton>
        <i class="sys-toolbar-sep"></i>
        <SpdButton v-if="auth.canWrite('approval-flow-settings')" label="新增审批流" tone="primary" @click="openCreateDialog">
          <template #icon><Plus :size="15" /></template>
        </SpdButton>
      </div>
    </div>

    <!-- 消息 -->
    <!-- 消息：操作反馈统一走顶部 ElMessage 弹层；
         这里只保留表单校验提示，请求失败由通用消息接口抛出。 -->
    <div v-if="error" class="sys-error" role="alert">{{ error }}</div>

    <!-- 列表：每一项是一张"行卡" -->
    <div v-if="loading" class="sys-loading-card">
      <i class="sys-loading-icon"><RefreshCw :size="20" /></i>
      <p>正在加载审批流...</p>
    </div>
    <div v-else-if="!filteredRows.length" class="sys-empty">
      <i class="sys-empty-icon"><GitBranch :size="36" /></i>
      <p>当前筛选下暂无审批流配置</p>
      <SpdButton v-if="auth.canWrite('approval-flow-settings')" label="新增审批流" tone="primary" @click="openCreateDialog">
          <template #icon><Plus :size="15" /></template>
        </SpdButton>
    </div>
    <div v-else class="sys-flow-list">
      <article
        v-for="row in filteredRows"
        :key="row.flowId"
        class="sys-flow-card"
        :class="{ 'is-stopped': row.status === 0 }"
      >
        <div class="sys-flow-card-head">
          <div class="sys-flow-card-title">
            <span class="sys-tag is-menu">{{ row.featureName || featureLabel(row) }}</span>
            <i class="sys-flow-card-arrow"><GitMerge :size="13" /></i>
            <span class="sys-tag is-node">{{ row.nodeName || nodeLabel(row) }}</span>
            <SpdStatusChip
              :tone="row.status === 1 ? 'success' : 'danger'"
              :label="row.status === 1 ? '启用' : '停用'"
              size="sm"
            />
            <span class="sys-tag is-scope">{{ scopeName(row.scopeType) }} · {{ row.scopeId }}</span>
          </div>
          <div class="sys-flow-card-actions" v-if="auth.canWrite('approval-flow-settings')">
            <!-- 停用 / 启用：走全站按钮注册表（停用=danger 实心描边，启用=success 实心描边），
                 不再使用 text 形态，避免渲染成没有边框的裸文字。
                 两个分支各写静态 label，色调由注册表唯一决定（全站同文本按钮一致）。 -->
            <SpdButton v-if="row.status === 1" label="停用" @click="toggleStatus(row)"></SpdButton>
            <SpdButton v-else label="启用" @click="toggleStatus(row)"></SpdButton>
            <SpdButton v-if="auth.hasRole('ROLE_ADMIN') && row.status === 1 && ['pending-product-catalog', 'batch-price-adjustment'].includes(row.featureCode)"
              label="补派负责人" :disabled="assigning" @click="assignManagers(row.flowId)" />
            <SpdButton label="编辑" @click="openEditDialog(row)">
              <template #icon><Edit3 :size="13" /></template>
            </SpdButton>
          </div>
        </div>
        <div class="sys-flow-card-meta">
          <span><i class="sys-flow-card-meta-icon"><Layers :size="12" /></i> {{ row.steps.length }} 级审批</span>
          <span><i class="sys-flow-card-meta-icon"><Settings2 :size="12" /></i> 数据隔离 {{ dataScopeName(row.dataScope) }}</span>
          <span>创建时间 {{ row.createTime || '-' }}</span>
          <span>修改时间 {{ row.updateTime || '-' }}</span>
          <span v-if="row.remark"><i class="sys-flow-card-meta-icon"><FileText :size="12" /></i> {{ row.remark }}</span>
        </div>
        <ol class="sys-flow-steps">
          <li v-for="(step, i) in row.steps" :key="i" class="sys-flow-step">
            <span class="sys-flow-step-num">{{ step.stepOrder }}</span>
            <span class="sys-flow-step-name">{{ step.stepName }}</span>
            <span class="sys-flow-step-approver">
              <template v-if="step.approverType === 'role'">角色：{{ roleName(step.roleId) }}</template>
              <template v-else-if="step.approverType === 'user'">人员：{{ userName(step.userId) }}</template>
              <template v-else>部门：{{ deptName(step.deptId) }}</template>
            </span>
            <span class="sys-flow-step-stat">
              最少 {{ step.minApprovals }} 通过 · {{ dataScopeName(step.dataScope) }}
            </span>
            <SpdStatusChip
              :tone="step.status === 1 ? 'success' : 'danger'"
              :label="step.status === 1 ? '启用' : '停用'"
              size="sm"
            />
          </li>
        </ol>
      </article>
    </div>

    <!-- 新增 / 编辑 弹窗 -->
    <Teleport to="body">
    <div v-if="dialogOpen" class="sys-dialog-mask" @click.self="closeDialog">
      <div class="sys-dialog sys-dialog-xl" role="dialog" aria-modal="true">
        <div class="sys-dialog-header">
          <div>
            <h3>{{ dialogMode === 'edit' ? '编辑审批流' : '新增审批流' }}</h3>
            <p>绑定菜单与作用域，并配置多级审批步骤</p>
          </div>
          <SpdButton icon-only variant="ghost" tone="neutral" type="button" @click="closeDialog">
          <template #icon><X :size="16" /></template>
        </SpdButton>
        </div>
        <div class="sys-dialog-body">

          <!-- 弹窗第 1 段：基本信息 -->
          <section class="sys-dialog-section">
            <div class="sys-dialog-section-title">
              <i class="sys-dialog-section-icon is-green"><GitMerge :size="13" /></i>
              <h4>基本信息</h4>
            </div>
            <div class="sys-form-grid">
              <label><span>菜单界面</span>
                <select v-model="dialogFeatureCode" :disabled="dialogMode === 'edit'" class="sys-select">
                  <option v-for="node in dialogNodeOptions" :key="node.featureCode" :value="node.featureCode">
                    {{ featureLabel(node) }}
                  </option>
                </select>
              </label>
              <label><span>审批节点</span>
                <input :value="dialogForm.nodeName" readonly class="sys-input" />
              </label>
              <label><span>适用范围</span>
                <select v-model="dialogForm.scopeType" class="sys-select">
                  <option v-for="scope in scopeOptions.filter(item => dialogForm.featureCode !== 'pending-product-catalog' || item.value !== 'warehouse')"
                    :key="scope.value" :value="scope.value">{{ scope.label }}</option>
                </select>
              </label>
              <label><span>适用对象</span>
                <input v-model.trim="dialogForm.scopeId" class="sys-input" placeholder="default" />
              </label>
              <label><span>流程数据隔离</span>
                <select v-model.number="dialogForm.dataScope" class="sys-select">
                  <option v-for="scope in dataScopeOptions" :key="scope.value" :value="scope.value">{{ scope.label }}</option>
                </select>
              </label>
              <label><span>流程状态</span>
                <select v-model.number="dialogForm.status" class="sys-select">
                  <option :value="1">启用</option>
                  <option :value="0">停用</option>
                </select>
              </label>
              <label class="sys-form-wide"><span>备注</span>
                <input v-model.trim="dialogForm.remark" class="sys-input" placeholder="可填写该流程的用途、触发条件等" />
              </label>
            </div>
          </section>

          <!-- 弹窗第 2 段：审批步骤 -->
          <section class="sys-dialog-section">
            <div class="sys-dialog-section-title">
              <i class="sys-dialog-section-icon is-blue"><ListTree :size="13" /></i>
              <h4>审批步骤</h4>
              <span class="sys-dialog-section-meta">
                共 <strong>{{ stepSummary.total }}</strong> 级 ·
                启用 <strong>{{ stepSummary.enabled }}</strong> 级
              </span>
              <SpdButton label="新增步骤" variant="text" tone="primary" @click="addStep">
                <template #icon><Plus :size="13" /></template>
              </SpdButton>
            </div>
            <div class="sys-table-scroll">
              <table class="sys-table is-compact">
                <thead>
                  <tr>
                    <th style="width:80px">顺序</th>
                    <th>步骤名称</th>
                    <th>角色参与</th>
                    <th>人员参与</th>
                    <th>部门参与</th>
                    <th style="width:80px">最少通过</th>
                    <th>数据隔离</th>
                    <th style="width:80px">状态</th>
                    <th style="width:80px">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(step, index) in dialogForm.steps" :key="index">
                    <td><input v-model.number="step.stepOrder" min="1" type="number" class="sys-input is-tiny" /></td>
                    <td><input v-model.trim="step.stepName" class="sys-input" /></td>
                    <td>
                      <select v-model.number="step.roleId" class="sys-select" @change="setStepApproverType(step, 'role')">
                        <option :value="undefined">不指定角色</option>
                        <option v-for="r in options.roles" :key="r.roleId" :value="r.roleId">{{ r.roleName }}</option>
                      </select>
                    </td>
                    <td>
                      <select v-model.number="step.userId" class="sys-select" @change="setStepApproverType(step, step.approverType === 'dept_manager' ? 'dept_manager' : 'user')">
                        <option :value="undefined">不指定人员</option>
                        <option v-for="u in options.users" :key="u.userId" :value="u.userId"
                          :disabled="step.approverType === 'dept_manager' && !!step.deptId && u.deptId !== step.deptId">
                          {{ u.realName }}（{{ u.username }}）
                        </option>
                      </select>
                    </td>
                    <td>
                      <select v-model.number="step.deptId" class="sys-select" @change="setStepApproverType(step, 'dept_manager')">
                        <option :value="undefined">按单据科室（需指定负责人）</option>
                        <option v-for="d in options.departments" :key="d.deptId" :value="d.deptId">{{ d.deptName }}</option>
                      </select>
                    </td>
                    <td><input v-model.number="step.minApprovals" min="1" type="number" class="sys-input is-tiny" /></td>
                    <td>
                      <select v-model.number="step.dataScope" class="sys-select">
                        <option v-for="scope in dataScopeOptions" :key="scope.value" :value="scope.value">{{ scope.label }}</option>
                      </select>
                    </td>
                    <td>
                      <SpdStatusChip
                        :tone="step.status === 1 ? 'success' : 'danger'"
                        :label="step.status === 1 ? '启用' : '停用'"
                        size="sm"
                      />
                    </td>
                    <td>
                      <!-- 与行卡「停用 / 启用」保持同一套注册表样式（全站同文本按钮一致） -->
                      <SpdButton v-if="step.status === 1" label="停用" @click="step.status = 0"></SpdButton>
                      <SpdButton v-else label="启用" @click="step.status = 1"></SpdButton>
                      <SpdButton label="删除" @click="removeStep(index)" />
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>

        </div>
        <div class="sys-dialog-footer">
          <SpdButton label="取消" tone="neutral" :disabled="saving" @click="closeDialog"></SpdButton>
          <SpdButton tone="primary" :disabled="saving" @click="saveDialog">
          <template #icon><Save :size="15" /></template>
          {{ saving ? '保存中...' : (dialogMode === 'edit' ? '保存修改' : '保存并新增') }}
        </SpdButton>
        </div>
      </div>
    </div>
    </Teleport>

  </div>
</template>

<style scoped>
.sys-kpi-card { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }

.sys-kpi-item {
  display: flex; align-items: center; gap: 12px;
  padding: 14px 18px;
  border: 1px solid;
  border-radius: var(--spd-radius-md, 10px);
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-1);
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}

.sys-kpi-item:hover { transform: translateY(-1px); box-shadow: var(--spd-p-shadow-2); }

.sys-kpi-item.is-blue   { background: linear-gradient(180deg, var(--spd-p-border) 0%, var(--spd-p-info-border) 100%); border-color: var(--spd-p-info-border); }
.sys-kpi-item.is-green  { background: linear-gradient(180deg, var(--spd-p-success-bg) 0%, var(--spd-p-success-border) 100%); border-color: var(--spd-p-success); }
.sys-kpi-item.is-orange { background: linear-gradient(180deg, var(--spd-p-warning-bg) 0%, var(--spd-p-warning-border) 100%); border-color: var(--spd-p-warning-border); }
.sys-kpi-item.is-purple { background: linear-gradient(180deg, var(--spd-p-info-bg) 0%, var(--spd-p-info-bg) 100%); border-color: var(--spd-p-info-border); }

.sys-kpi-icon {
  display: inline-flex; align-items: center; justify-content: center;
  width: 36px; height: 36px;
  border-radius: 8px;
  background: color-mix(in srgb, var(--spd-p-bg) 65%, transparent);
  flex-shrink: 0;
  border: 1px solid color-mix(in srgb, var(--spd-p-bg) 90%, transparent);
}

.sys-kpi-item.is-blue   .sys-kpi-icon { color: var(--spd-p-info-strong); }
.sys-kpi-item.is-green  .sys-kpi-icon { color: var(--spd-p-success-strong); }
.sys-kpi-item.is-orange .sys-kpi-icon { color: var(--spd-p-warning-text); }
.sys-kpi-item.is-purple .sys-kpi-icon { color: var(--spd-p-primary); }

.sys-kpi-item > div { display: grid; gap: 2px; min-width: 0; flex: 1; }
.sys-kpi-label { font-size: var(--spd-font-size-sm); font-weight: 500; opacity: 0.85; }
.sys-kpi-value { font-size: var(--spd-font-size-2xl); font-weight: 700; line-height: var(--spd-lh-tight); font-variant-numeric: tabular-nums; }
.sys-kpi-hint  { font-size: var(--spd-font-size-xs); font-weight: 400; line-height: var(--spd-lh-tight); opacity: 0.75; }

.sys-kpi-item.is-blue   .sys-kpi-label, .sys-kpi-item.is-blue   .sys-kpi-value, .sys-kpi-item.is-blue   .sys-kpi-hint { color: var(--spd-p-info-strong); }
.sys-kpi-item.is-green  .sys-kpi-label, .sys-kpi-item.is-green  .sys-kpi-value, .sys-kpi-item.is-green  .sys-kpi-hint { color: var(--spd-p-primary-strong); }
.sys-kpi-item.is-orange .sys-kpi-label, .sys-kpi-item.is-orange .sys-kpi-value, .sys-kpi-item.is-orange .sys-kpi-hint { color: var(--spd-p-warning-strong); }
.sys-kpi-item.is-purple .sys-kpi-label, .sys-kpi-item.is-purple .sys-kpi-value, .sys-kpi-item.is-purple .sys-kpi-hint { color: var(--spd-p-primary-strong); }
.sys-toolbar-panel {
  display: flex; align-items: center; gap: 12px;
  padding: 12px 16px;
  background: var(--spd-p-bg); border: 1px solid var(--spd-p-border); border-radius: var(--spd-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
  flex-wrap: wrap;
}

.sys-toolbar-search {
  display: flex; align-items: center;
  border: 1px solid var(--spd-p-border-strong); border-radius: 7px; background: var(--spd-p-bg);
  overflow: hidden;
  flex: 0 0 360px; min-width: 0;
}

.sys-toolbar-search-icon {
  display: flex; align-items: center; justify-content: center;
  width: 34px; height: 34px; color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted); border-right: 1px solid var(--spd-p-border); flex-shrink: 0;
}

.sys-toolbar-search input {
  flex: 1; min-width: 0; height: 34px;
  border: none; background: transparent; color: var(--spd-p-text);
  padding: 0 10px; font-size: var(--spd-font-size-base); font-weight: 500;
}
.sys-toolbar-search input::placeholder { color: var(--spd-p-text-muted); }
.sys-toolbar-search input:focus { outline: none; }

.sys-toolbar-status {
  border: none; border-left: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg-muted); color: var(--spd-p-text);
  height: 34px; padding: 0 8px; font-size: var(--spd-font-size-base); font-weight: 500;
  flex-shrink: 0;
  cursor: pointer;
}

.sys-toolbar-actions { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.sys-toolbar-sep { width: 1px; height: 22px; background: var(--spd-p-border); margin: 0 4px; }
.sys-dialog-mask {
  position: fixed; inset: 0; z-index: 1000;
  display: flex; align-items: center; justify-content: center;
  background: color-mix(in srgb, var(--spd-p-text-strong) 50%, transparent); backdrop-filter: blur(2px);
}

.sys-dialog {
  background: var(--spd-p-bg); border-radius: var(--spd-radius-lg, 14px);
  box-shadow: var(--spd-p-shadow-dialog);
  width: 100%; max-width: 720px; max-height: 90vh;
  display: flex; flex-direction: column; overflow: hidden;
  animation: dialog-in 0.2s ease;
}
.sys-dialog.sys-dialog-xl { max-width: 960px; }
@keyframes dialog-in { from { opacity: 0; transform: scale(0.95) translateY(-8px); } to { opacity: 1; transform: scale(1) translateY(0); } }

.sys-dialog-header {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 16px 20px; border-bottom: 1px solid var(--spd-p-border);
}
.sys-dialog-header h3 { margin: 0; font-size: var(--spd-font-size-lg); font-weight: 700; color: var(--spd-text-heading); }
.sys-dialog-header p  { margin: 3px 0 0; font-size: var(--spd-font-size-sm); color: var(--spd-text-tertiary); }

.sys-dialog-body {
  padding: 16px 20px;
  overflow-y: auto; flex: 1; min-height: 0;
  display: flex; flex-direction: column; gap: 16px;
}

.sys-input, .sys-select {
  width: 100%; min-height: 32px; height: 32px;
  border: 1px solid var(--spd-p-border-strong); border-radius: 6px;
  background: var(--spd-p-bg); color: var(--spd-p-text);
  padding: 0 10px; font-size: var(--spd-font-size-base); font-weight: 500;
  transition: border-color 0.15s;
}
.sys-input:focus, .sys-select:focus { outline: none; border-color: var(--spd-p-text-muted); }
.sys-input:read-only, .sys-select:disabled { background: var(--spd-p-bg-muted); color: var(--spd-p-text-muted); cursor: not-allowed; }

.sys-dialog-footer {
  display: flex; align-items: center; justify-content: flex-end; gap: 8px;
  padding: 14px 20px; border-top: 1px solid var(--spd-p-border); background: var(--spd-p-bg);
}
.sys-table.is-compact th, .sys-table.is-compact td {
  padding: 6px 8px; font-size: var(--spd-font-size-sm);
}

.sys-table { width: 100%; border-collapse: collapse; font-size: var(--spd-font-size-base); }
.sys-table thead tr {
  background: linear-gradient(180deg, var(--spd-p-primary-bg) 0%, var(--spd-p-success-bg) 100%);
  border-bottom: 1px solid var(--spd-p-success);
}
.sys-table th {
  color: var(--spd-p-primary-strong); font-weight: 700; font-size: var(--spd-font-size-table-head);
  text-align: left; padding: 10px 12px; white-space: nowrap; letter-spacing: 0.3px;
}
.sys-table td {
  padding: 8px 12px; border-bottom: 1px solid var(--spd-p-text-strong);
  color: var(--spd-p-text-secondary); vertical-align: middle;
}
.sys-table tbody tr:hover td { background: var(--spd-p-bg-muted); }
.sys-table tbody tr:last-child td { border-bottom: none; }

</style>

<style scoped>
/* =====================================================================
   系统管理 · 审批流设置
   ---------------------------------------------------------------------
   设计目标（统一列表页标准）：
   1. 无页面标题、无 KPI 概览卡片：筛选区（SpdFilterBar）→ 列表（MdDataTableCard）。
   2. Tab：菜单分组（绿色 underline 激活态）。
   3. 动作按钮统一放在列表卡片工具栏。
   4. 列表：行卡（菜单/节点 pill + 状态 badge + 步骤时间线）。
   5. 弹窗：统一使用全站标准组件 BaseModal。
   ===================================================================== */
.sys-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  min-width: 0;
  padding: 16px 20px 24px;
  box-sizing: border-box;
  flex: 1 1 0%;
  min-height: 0;
}

/* 筛选区与列表之间留出略大的纵向间距；列表占满剩余高度 */
.sys-page > .spd-filter-bar {
  margin-bottom: 6px;
}


/* ── Tab 高度：固定不被内容压缩 ────────────────────────────────────────────
   BUG：切到「全部菜单」时 Tab 条高度变小（实测 39px → 17px，标签被裁切）。
   原因：.sys-page 是 flex 列容器，.sys-tabs 作为 flex item 默认 flex-shrink: 1；
        且 overflow-x: auto 会把 min-height 解析为 0，于是列表变高时
        Tab 条被压缩。
   修法：Tab 条 flex: 0 0 auto + 固定 min-height，永不参与压缩；
        高度富余交给下方列表卡片内部滚动。 */
.sys-tabs {
  display: flex; align-items: center; gap: 4px;
  overflow-x: auto; overflow-y: hidden;
  padding: 0 4px;
  flex: 0 0 auto;
  min-height: 40px;
  box-sizing: border-box;
}
.sys-tab {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 8px 14px;
  border: none; border-bottom: 2px solid transparent; background: transparent;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-base); font-weight: 500; cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background 0.15s;
  border-radius: 6px 6px 0 0; white-space: nowrap;
  flex: 0 0 auto;
}
.sys-tab:hover { color: var(--spd-primary); background: var(--spd-p-primary-bg); }
.sys-tab.active { color: var(--spd-primary); border-bottom-color: var(--spd-primary); background: var(--spd-p-primary-bg); font-weight: 600; }
.sys-tab-count {
  display: inline-flex; align-items: center; justify-content: center;
  min-width: 20px; height: 20px;
  border-radius: 999px; padding: 0 6px;
  background: var(--spd-primary); color: var(--spd-p-bg);
  font-size: var(--spd-font-size-xs); font-weight: 700; line-height: 1;
}


.btn {
  display: inline-flex; align-items: center; justify-content: center; gap: 4px;
  min-height: 32px; height: 32px; padding: 0 14px;
  border: 1px solid var(--spd-p-border-strong); border-radius: 6px; background: var(--spd-p-bg); color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base); font-weight: 600; cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}
.btn:hover:not(:disabled) { background: var(--spd-p-bg-muted); border-color: var(--spd-p-text-muted); color: var(--spd-p-text-strong); }
.btn:disabled { opacity: 0.55; cursor: not-allowed; }
.btn-primary {
  background: linear-gradient(180deg, var(--spd-p-success) 0%, var(--spd-p-success) 100%);
  border-color: var(--spd-p-success-strong); color: var(--spd-p-bg);
}
.btn-primary:hover:not(:disabled) { background: linear-gradient(180deg, var(--spd-p-success) 0%, var(--spd-p-success-strong) 100%); border-color: var(--spd-p-primary-strong); }

.btn-text {
  display: inline-flex; align-items: center; gap: 3px;
  border: none; background: transparent; color: var(--spd-p-success);
  font-size: var(--spd-font-size-base); font-weight: 600; cursor: pointer;
  padding: 2px 6px; border-radius: 4px; transition: background 0.15s;
}
.btn-text:hover { background: var(--spd-p-success-bg); }
.btn-text-primary { color: var(--spd-p-success); }
.btn-text-danger { color: var(--spd-p-danger-strong); }
.btn-text-danger:hover { background: var(--spd-p-danger-bg); color: var(--spd-p-danger-strong); }

.btn-icon {
  display: inline-flex; align-items: center; justify-content: center;
  width: 30px; height: 30px; border: none; border-radius: 6px;
  background: transparent; color: var(--spd-p-text-secondary); cursor: pointer;
  transition: background 0.15s, color 0.15s;
}
/* 浅底深字（此前误用近黑底配深灰字，几乎不可见） */
.btn-icon:hover { background: var(--spd-p-bg-muted); color: var(--spd-p-text-strong); }

/* ---------- 消息 / 错误 ---------- */
.sys-msg, .sys-error {
  display: flex; align-items: center; padding: 8px 14px;
  border-radius: 8px; font-size: var(--spd-font-size-sm);
  box-shadow: var(--spd-p-shadow-1);
}
.sys-msg   { background: var(--spd-p-primary-bg); border: 1px solid var(--spd-p-success); color: var(--spd-p-primary-strong); }
.sys-error { background: var(--spd-p-danger-bg); border: 1px solid var(--spd-p-danger-border); color: var(--spd-p-danger-strong); }

/* ---------- 加载 / 空状态 ---------- */
.sys-loading-card {
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  gap: 10px; padding: 48px;
  background: var(--spd-p-bg); border: 1px solid var(--spd-p-border); border-radius: var(--spd-radius-md, 10px);
  color: var(--spd-p-text-secondary);
}
.sys-loading-icon { display: inline-flex; color: var(--spd-p-success); animation: spin 1.2s linear infinite; }
@keyframes spin { from { transform: rotate(0deg); } to { transform: rotate(360deg); } }

.sys-empty {
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  gap: 12px; padding: 56px 16px;
  background: var(--spd-p-bg); border: 1px dashed var(--spd-p-border-strong); border-radius: var(--spd-radius-md, 10px);
  color: var(--spd-p-text-secondary);
}
.sys-empty-icon { color: var(--spd-p-text-muted); }
.sys-empty p { margin: 0; font-size: var(--spd-font-size-base); }

/* ---------- 列表行卡 ---------- */
/**
 * 【Tab 面板高度一致】
 * 列表卡片占满 .sys-page 剩余高度（flex: 1 1 0% + min-height: 0），
 * 卡片内部（.md-table-wrap）负责滚动，列表自身也允许内部滚动。
 * 这样「全部菜单」(9 条) 与「采购管理」(3 条) 切换时，
 * Tab 条与列表面板高度完全一致，不再跳变。
 */
.sys-page > .sys-flow-table-card {
  flex: 1 1 0%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.sys-page > .sys-flow-table-card :deep(.md-table-wrap) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.sys-flow-list {
  display: flex; flex-direction: column; gap: 10px;
  flex: 1 1 auto;
  min-height: 0;
}

.sys-flow-card {
  background: var(--spd-p-bg); border: 1px solid var(--spd-p-border); border-radius: var(--spd-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
  padding: 14px 16px;
  transition: border-color 0.15s, box-shadow 0.15s;
}
.sys-flow-card:hover { border-color: var(--spd-p-success); box-shadow: var(--spd-p-shadow-1); }
.sys-flow-card.is-stopped { background: var(--spd-p-bg-muted); opacity: 0.78; }

.sys-flow-card-head {
  display: flex; align-items: center; justify-content: space-between;
  gap: 12px; flex-wrap: wrap;
}

.sys-flow-card-title {
  display: flex; align-items: center; gap: 6px;
  flex-wrap: wrap; min-width: 0;
}

.sys-flow-card-arrow { color: var(--spd-p-text-muted); display: inline-flex; }

.sys-flow-card-actions { display: flex; align-items: center; gap: 8px; flex-shrink: 0; }

.sys-flow-card-meta {
  display: flex; align-items: center; gap: 14px;
  flex-wrap: wrap;
  margin: 8px 0 10px;
  font-size: var(--spd-font-size-sm); color: var(--spd-p-text-secondary);
}
.sys-flow-card-meta > span { display: inline-flex; align-items: center; gap: 4px; }
.sys-flow-card-meta-icon { display: inline-flex; color: var(--spd-p-text-muted); }

/* 步骤时间线 */
.sys-flow-steps {
  list-style: none; padding: 0; margin: 0;
  display: flex; flex-direction: column; gap: 4px;
  border-left: 2px solid var(--spd-p-success-bg);
  padding-left: 12px;
}

.sys-flow-step {
  display: flex; align-items: center; gap: 8px;
  padding: 6px 10px;
  background: var(--spd-p-bg); border: 1px solid var(--spd-p-border); border-radius: 6px;
  font-size: var(--spd-font-size-base); color: var(--spd-p-text-secondary);
  flex-wrap: wrap;
  position: relative;
}
.sys-flow-step::before {
  content: '';
  position: absolute; left: -16px; top: 50%;
  transform: translateY(-50%);
  width: 8px; height: 8px; border-radius: 50%;
  background: var(--spd-p-success); border: 2px solid var(--spd-p-bg); box-shadow: var(--spd-p-shadow-1);
}

.sys-flow-step-num {
  display: inline-flex; align-items: center; justify-content: center;
  width: 22px; height: 22px; border-radius: 999px;
  background: linear-gradient(180deg, var(--spd-p-success) 0%, var(--spd-p-success) 100%);
  color: var(--spd-p-bg); font-size: var(--spd-font-size-xs); font-weight: 700; flex-shrink: 0;
}

.sys-flow-step-name { font-weight: 600; color: var(--spd-p-text); }
.sys-flow-step-approver { color: var(--spd-p-text-secondary); }
.sys-flow-step-stat { color: var(--spd-p-text-muted); margin-left: auto; font-size: var(--spd-font-size-sm); }

/* ---------- 通用 tag / badge ---------- */
.sys-tag {
  display: inline-flex; align-items: center;
  border: 1px solid; border-radius: 6px; padding: 1px 8px;
  font-size: var(--spd-font-size-base); font-weight: 600; white-space: nowrap;
}.sys-tag.is-menu  { color: var(--spd-p-info-strong); background: var(--spd-p-border); border-color: var(--spd-p-info-border); }
.sys-tag.is-node  { color: var(--spd-p-primary); background: var(--spd-p-info-bg); border-color: var(--spd-p-info-border); }
.sys-tag.is-scope { color: var(--spd-p-warning-text); background: var(--spd-p-warning-bg); border-color: var(--spd-p-warning-border); }

/* 状态条统一走全站通用组件 <SpdStatusChip>（浅色底 + 深色字），
   本页不再保留自绘 badge，避免与按钮混淆。 */

/* ---------- 弹窗内容（BaseModal body 内） ---------- */
.sys-dialog-section {
  border: 1px solid var(--spd-p-border); border-radius: 10px;
  background: var(--spd-p-bg);
  overflow: hidden;
}
.sys-dialog-section + .sys-dialog-section { margin-top: 12px; }

.sys-dialog-section-title {
  display: flex; align-items: center; gap: 8px;
  padding: 10px 14px;
  background: var(--spd-p-bg);
  border-bottom: 1px solid var(--spd-p-border);
}
.sys-dialog-section-title h4 {
  margin: 0; font-size: var(--spd-font-size-base); font-weight: 700; color: var(--spd-text-heading);
}
.sys-dialog-section-icon {
  display: inline-flex; align-items: center; justify-content: center;
  width: 24px; height: 24px; border-radius: 6px;
}
.sys-dialog-section-icon.is-green { background: var(--spd-p-success-bg); color: var(--spd-p-success-strong); }
.sys-dialog-section-icon.is-blue  { background: var(--spd-p-border); color: var(--spd-p-info-strong); }
.sys-dialog-section-meta {
  margin-left: auto;
  font-size: var(--spd-font-size-sm); color: var(--spd-p-text-secondary);
}
.sys-dialog-section-meta strong { color: var(--spd-p-success-strong); font-weight: 700; }
.sys-dialog-section .sys-form-grid { padding: 14px; }

/* ---------- 表单控件（与全站字段令牌同高同形，单边框） ---------- */
.sys-form-grid {
  display: grid; grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px 14px;
}
.sys-form-grid label { display: grid; gap: 5px; font-size: var(--spd-font-size-sm); font-weight: 600; color: var(--spd-p-text-secondary); }
.sys-form-grid label.sys-form-wide { grid-column: 1 / -1; }

.sys-input {
  width: 100%; min-height: 32px; height: 32px;
  border: 1px solid var(--spd-p-border-strong); border-radius: 6px;
  background: var(--spd-p-bg); color: var(--spd-p-text);
  padding: 0 10px; font-size: var(--spd-font-size-base); font-weight: 500;
}
.sys-input:focus { outline: none; border-color: var(--spd-p-text-muted); }
.sys-input:read-only, .sys-input:disabled { background: var(--spd-p-bg-muted); color: var(--spd-p-text-muted); cursor: not-allowed; }
.sys-input.is-tiny { min-width: 60px; }

/* ---------- 弹窗内步骤表（el-table 变体） ---------- */
.sys-table-scroll { overflow-x: auto; }

/*
 * 【弹窗内 el-table 的局部补充】
 *   表格本体规格（浅灰表头 + 700 加粗 + 纯白行底 + 无斑马纹 + Hover 高亮）
 *   全部由全局 .base-modal .spd-modal-el-table 提供，这里不重复定义。
 *   本节只补两处本页特有需求：
 *     1. 表格内容不换行（列宽由用户拖拽决定，不因内容自动撑开）；
 *     2. 单元格内的控件与全站字段令牌同高（--spd-p-field-height = 34px）。
 */
.sys-step-table :deep(.el-table__cell) {
  padding: 8px 10px;
}
.sys-step-table :deep(.cell) {
  white-space: nowrap;
  overflow: visible;
  text-overflow: clip;
}
/* 单元格内的输入框 / 下拉：单层描边、与全站字段同高 */
.sys-step-table :deep(.sys-input),
.sys-step-table :deep(.el-select__wrapper),
.sys-step-table :deep(.el-input__wrapper) {
  width: 100%;
  min-height: var(--spd-p-field-height, 34px);
  height: var(--spd-p-field-height, 34px);
  box-sizing: border-box;
}
.sys-step-table :deep(.el-select__wrapper) {
  padding: 0 8px;
}

/*
 * 【操作列 · 按钮排布】
 *   照抄样板间 WarehouseLocationDialog 的 .warehouse-action-cell /
 *   .warehouse-action-inner 写法：
 *   **td 保持默认的 table-cell 布局**（不能改成 inline-flex）——
 *   td 一旦脱离表格行的匿名单元格布局，行高就不再由它参与计算，
 *   兄弟列文字换行变高时，操作列的高度不会跟着变高，
 *   按钮会被挤到上一行 / 下一行之间。
 *   这里用内部 flex 容器把按钮排成一行并垂直居中。
 */
.sys-step-action {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  flex-wrap: nowrap;
  min-height: 28px;
}

/*
 * 【操作列 · 语义分色】
 *   「停用 / 启用」走全站按钮注册表 SpdButton（启用=success 绿 / 停用=danger 红），
 *   「删除」是本页新增的独立 danger 描边按钮：
 *   停用用实心红、删除用**描边红** —— 同一色系但形态不同，
 *   既能一眼区分「可逆的停用」与「不可逆的删除」，又不会引入第四种色相。
 */
.sys-step-action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 28px;
  padding: 0 12px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  font-family: inherit;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  cursor: pointer;
  transition: background 0.18s, border-color 0.18s, color 0.18s;
}
.sys-step-action-btn.is-danger {
  background: color-mix(in srgb, var(--spd-p-danger) 10%, transparent);
  border-color: color-mix(in srgb, var(--spd-p-danger) 28%, transparent);
  color: var(--spd-p-danger);
}
.sys-step-action-btn.is-danger:hover {
  background: color-mix(in srgb, var(--spd-p-danger) 20%, transparent);
  border-color: var(--spd-p-danger);
}

@media (max-width: 1200px) {
  .sys-form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 800px) {
  .sys-flow-card-head { flex-direction: column; align-items: flex-start; }
  .sys-flow-step-stat { margin-left: 0; }
}
@media (max-width: 640px) {
  .sys-form-grid { grid-template-columns: 1fr; }
  .sys-page { padding: 12px; }
}
</style>
