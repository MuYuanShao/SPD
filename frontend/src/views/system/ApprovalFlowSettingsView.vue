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
import {
  Ban,
  ClipboardCheck,
  FileText,
  GitBranch,
  GitMerge,
  Layers,
  ListTree,
  Pencil,
  Plus,
  Power,
  RefreshCw,
  Save,
  Settings2,
  Trash2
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
import BaseModal from '../../components/common/BaseModal.vue'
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

/** 适用对象展示名：全局范围的存储值为 default，界面统一显示「全院」 */
function scopeTargetName(scopeType?: string, scopeId?: string) {
  if (!scopeId) return '-'
  if (scopeType === 'global' && scopeId === 'default') return '全院'
  return scopeId
}

/** 弹窗「适用对象」输入框：显示中文，写回时仍保存后端的标准值 */
const scopeIdInput = computed({
  get: () => scopeTargetName(dialogForm.scopeType, dialogForm.scopeId),
  set: (value: string) => {
    const text = value.trim()
    dialogForm.scopeId = text === '全院' ? 'default' : text
  }
})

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
      </button>
      <button v-for="feature in featureGroups" :key="feature.featureCode" type="button"
        :class="['sys-tab', { active: activeFeatureCode === feature.featureCode }]"
        @click="selectFeature(feature.featureCode)">
        <ClipboardCheck :size="14" /> {{ featureLabel(feature) }}
      </button>
    </div>

    <!-- 筛选区 -->
    <SpdFilterBar :loading="loading" @submit="loadAll" @reset="resetQuery">
      <label>
        <span>关键字</span>
        <input v-model.trim="keyword" class="md-input" type="search" placeholder="菜单 / 节点 / 备注 / 作用对象" autocomplete="off" @keyup.enter="loadAll" />
      </label>
      <label>
        <span>状态</span>
        <el-select v-model="status" popper-class="spd-select-popper" placeholder="全部状态">
          <el-option label="全部状态" value="" />
          <el-option label="启用" value="1" />
          <el-option label="停用" value="0" />
        </el-select>
      </label>
    </SpdFilterBar>

    <!-- 列表工具栏：动作左对齐 -->
    <div class="sys-list-toolbar">
      <SpdButton v-if="auth.canWrite('approval-flow-settings')" label="新增审批流" tone="primary" @click="openCreateDialog">
        <template #icon><Plus :size="16" /></template>
      </SpdButton>
      <SpdButton label="刷新" tone="neutral" :loading="loading" @click="loadAll">
        <template #icon><RefreshCw :size="16" /></template>
      </SpdButton>
    </div>

    <!-- 表单校验提示 -->
    <div v-if="error && !dialogOpen" class="sys-error" role="alert">{{ error }}</div>

    <!-- 列表：每一项是一张"行卡" -->
    <div v-if="loading" class="sys-loading-card">
      <i class="sys-loading-icon"><RefreshCw :size="20" /></i>
      <p>正在加载审批流...</p>
    </div>
    <div v-else-if="!filteredRows.length" class="sys-empty">
      <i class="sys-empty-icon"><GitBranch :size="36" /></i>
      <p>当前筛选下暂无审批流配置</p>
      <SpdButton v-if="auth.canWrite('approval-flow-settings')" label="新增审批流" tone="primary" @click="openCreateDialog">
        <template #icon><Plus :size="16" /></template>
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
            <span class="sys-tag is-scope">{{ scopeName(row.scopeType) }} · {{ scopeTargetName(row.scopeType, row.scopeId) }}</span>
          </div>
          <div class="sys-flow-card-actions" v-if="auth.canWrite('approval-flow-settings')">
            <SpdButton v-if="row.status === 1" label="停用" @click="toggleStatus(row)">
              <template #icon><Ban :size="14" /></template>
            </SpdButton>
            <SpdButton v-else label="启用" @click="toggleStatus(row)">
              <template #icon><Power :size="14" /></template>
            </SpdButton>
            <SpdButton v-if="auth.hasRole('ROLE_ADMIN') && row.status === 1 && ['pending-product-catalog', 'batch-price-adjustment'].includes(row.featureCode)"
              label="补派负责人" :disabled="assigning" @click="assignManagers(row.flowId)" />
            <SpdButton label="编辑" @click="openEditDialog(row)">
              <template #icon><Pencil :size="14" /></template>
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
    <BaseModal
      :open="dialogOpen"
      :title="dialogMode === 'edit' ? '编辑审批流' : '新增审批流'"
      subtitle="系统管理"
      width="1100px"
      body-flex
      @close="closeDialog"
    >
      <template #body>

        <div v-if="error" class="sys-error" role="alert">{{ error }}</div>

        <!-- 基本信息 -->
        <div class="sys-form-grid">
          <label><span>菜单界面</span>
            <el-select v-model="dialogFeatureCode" :disabled="dialogMode === 'edit'" popper-class="spd-select-popper" placeholder="请选择菜单界面">
              <el-option v-for="node in dialogNodeOptions" :key="node.featureCode" :label="featureLabel(node)" :value="node.featureCode" />
            </el-select>
          </label>
          <label><span>审批节点</span>
            <input :value="dialogForm.nodeName" readonly class="md-input" />
          </label>
          <label><span>适用范围</span>
            <el-select v-model="dialogForm.scopeType" popper-class="spd-select-popper" placeholder="请选择适用范围">
              <el-option v-for="scope in scopeOptions.filter(item => dialogForm.featureCode !== 'pending-product-catalog' || item.value !== 'warehouse')"
                :key="scope.value" :label="scope.label" :value="scope.value" />
            </el-select>
          </label>
          <label><span>适用对象</span>
            <input v-model.trim="scopeIdInput" class="md-input" placeholder="留空默认为全院" />
          </label>
          <label><span>流程数据隔离</span>
            <el-select v-model="dialogForm.dataScope" popper-class="spd-select-popper" placeholder="请选择数据隔离">
              <el-option v-for="scope in dataScopeOptions" :key="scope.value" :label="scope.label" :value="scope.value" />
            </el-select>
          </label>
          <label><span>流程状态</span>
            <el-select v-model="dialogForm.status" popper-class="spd-select-popper" placeholder="请选择流程状态">
              <el-option label="启用" :value="1" />
              <el-option label="停用" :value="0" />
            </el-select>
          </label>
          <label class="sys-form-wide"><span>备注</span>
            <input v-model.trim="dialogForm.remark" class="md-input" placeholder="可填写该流程的用途、触发条件等" />
          </label>
        </div>

        <!-- 审批步骤 -->
        <div class="sys-step-section">
          <div class="sys-step-head">
            <span class="sys-step-title"><ListTree :size="14" /> 审批步骤</span>
            <span class="sys-step-meta">共 <strong>{{ stepSummary.total }}</strong> 级 · 启用 <strong>{{ stepSummary.enabled }}</strong> 级</span>
            <SpdButton label="新增步骤" tone="primary" variant="text" @click="addStep">
              <template #icon><Plus :size="14" /></template>
            </SpdButton>
          </div>
          <div class="sys-table-scroll">
            <table class="sys-table is-compact">
              <thead>
                <tr>
                  <th style="width:90px; min-width:90px">顺序</th>
                  <th style="min-width:200px">步骤名称</th>
                  <th style="min-width:190px">角色参与</th>
                  <th style="min-width:190px">人员参与</th>
                  <th style="min-width:220px">部门参与</th>
                  <th style="width:100px; min-width:100px">最少通过</th>
                  <th style="min-width:150px">数据隔离</th>
                  <th style="width:90px; min-width:90px">状态</th>
                  <th style="width:180px; min-width:180px">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(step, index) in dialogForm.steps" :key="index">
                  <td><input v-model.number="step.stepOrder" min="1" type="number" class="md-input is-tiny" /></td>
                  <td><input v-model.trim="step.stepName" class="md-input" /></td>
                  <td>
                    <el-select v-model="step.roleId" popper-class="spd-select-popper" placeholder="不指定角色" @change="setStepApproverType(step, 'role')">
                      <el-option label="不指定角色" :value="undefined" />
                      <el-option v-for="r in options.roles" :key="r.roleId" :label="r.roleName" :value="r.roleId" />
                    </el-select>
                  </td>
                  <td>
                    <el-select v-model="step.userId" popper-class="spd-select-popper" placeholder="不指定人员" @change="setStepApproverType(step, step.approverType === 'dept_manager' ? 'dept_manager' : 'user')">
                      <el-option label="不指定人员" :value="undefined" />
                      <el-option v-for="u in options.users" :key="u.userId" :label="u.realName + '（' + u.username + '）'" :value="u.userId" :disabled="step.approverType === 'dept_manager' && !!step.deptId && u.deptId !== step.deptId" />
                    </el-select>
                  </td>
                  <td>
                    <el-select v-model="step.deptId" popper-class="spd-select-popper" placeholder="按单据科室（需指定负责人）" @change="setStepApproverType(step, 'dept_manager')">
                      <el-option label="按单据科室（需指定负责人）" :value="undefined" />
                      <el-option v-for="d in options.departments" :key="d.deptId" :label="d.deptName" :value="d.deptId" />
                    </el-select>
                  </td>
                  <td><input v-model.number="step.minApprovals" min="1" type="number" class="md-input is-tiny" /></td>
                  <td>
                    <el-select v-model="step.dataScope" popper-class="spd-select-popper" placeholder="请选择数据隔离">
                      <el-option v-for="scope in dataScopeOptions" :key="scope.value" :label="scope.label" :value="scope.value" />
                    </el-select>
                  </td>
                  <td>
                    <SpdStatusChip
                      :tone="step.status === 1 ? 'success' : 'danger'"
                      :label="step.status === 1 ? '启用' : '停用'"
                      size="sm"
                    />
                  </td>
                  <td>
                    <div class="sys-step-action">
                      <SpdButton v-if="step.status === 1" label="停用" @click="step.status = 0">
                        <template #icon><Ban :size="13" /></template>
                      </SpdButton>
                      <SpdButton v-else label="启用" @click="step.status = 1">
                        <template #icon><Power :size="13" /></template>
                      </SpdButton>
                      <SpdButton label="删除" @click="removeStep(index)">
                        <template #icon><Trash2 :size="13" /></template>
                      </SpdButton>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="saving" @click="closeDialog" />
        <SpdButton tone="primary" :disabled="saving" @click="saveDialog">
          <template #icon><Save :size="15" /></template>
          {{ saving ? '保存中...' : (dialogMode === 'edit' ? '保存修改' : '保存并新增') }}
        </SpdButton>
      </template>
    </BaseModal>

  </div>
</template>

<style scoped>
/* =====================================================================
   系统管理 · 审批流设置
   ---------------------------------------------------------------------
   紧凑白底：筛选区（SpdFilterBar）→ 动作条 → 行卡列表。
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

/* ── Tab ─────────────────────────────────────────────────────────────── */
.sys-tabs {
  display: flex;
  align-items: center;
  gap: 4px;
  overflow-x: auto;
  overflow-y: hidden;
  padding: 0 4px;
  flex: 0 0 auto;
  min-height: 40px;
  box-sizing: border-box;
}

.sys-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background 0.15s;
  border-radius: 6px 6px 0 0;
  white-space: nowrap;
  flex: 0 0 auto;
}

.sys-tab:hover { color: var(--spd-primary); background: var(--spd-p-primary-bg); }

.sys-tab.active {
  color: var(--spd-primary);
  border-bottom-color: var(--spd-primary);
  background: var(--spd-p-primary-bg);
  font-weight: 600;
}

/* ── 动作条：左对齐 ───────────────────────────────────────────────────── */
.sys-list-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

/* ── 错误提示 ─────────────────────────────────────────────────────────── */
.sys-error {
  display: flex;
  align-items: center;
  padding: 8px 14px;
  border-radius: 8px;
  font-size: var(--spd-font-size-sm);
  background: var(--spd-p-danger-bg);
  border: 1px solid var(--spd-p-danger-border);
  color: var(--spd-p-danger-strong);
}

/* ── 加载 / 空状态 ────────────────────────────────────────────────────── */
.sys-loading-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 48px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-radius-md, 10px);
  color: var(--spd-p-text-secondary);
}

.sys-loading-icon {
  display: inline-flex;
  color: var(--spd-p-primary);
  animation: spin 1.2s linear infinite;
}

@keyframes spin { from { transform: rotate(0deg); } to { transform: rotate(360deg); } }

.sys-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 56px 16px;
  background: var(--spd-p-bg);
  border: 1px dashed var(--spd-p-border-strong);
  border-radius: var(--spd-radius-md, 10px);
  color: var(--spd-p-text-secondary);
}

.sys-empty-icon { color: var(--spd-p-text-muted); }
.sys-empty p { margin: 0; font-size: var(--spd-font-size-base); }

/* ── 行卡列表 ────────────────────────────────────────────────────────── */
.sys-flow-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.sys-flow-card {
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
  padding: 14px 16px;
  transition: border-color 0.15s, box-shadow 0.15s;
}

.sys-flow-card:hover { border-color: var(--spd-p-primary); }
.sys-flow-card.is-stopped { background: var(--spd-p-bg-muted); opacity: 0.78; }

.sys-flow-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.sys-flow-card-title {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  min-width: 0;
}

.sys-flow-card-arrow { color: var(--spd-p-text-muted); display: inline-flex; }

.sys-flow-card-actions { display: flex; align-items: center; gap: 8px; flex-shrink: 0; }

.sys-flow-card-meta {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  margin: 8px 0 10px;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-secondary);
}

.sys-flow-card-meta > span { display: inline-flex; align-items: center; gap: 4px; }
.sys-flow-card-meta-icon { display: inline-flex; color: var(--spd-p-text-muted); }

/* 步骤时间线 */
.sys-flow-steps {
  list-style: none;
  padding: 0 0 0 12px;
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
  border-left: 2px solid var(--spd-p-border);
}

.sys-flow-step {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-secondary);
  flex-wrap: wrap;
  position: relative;
}

.sys-flow-step::before {
  content: '';
  position: absolute;
  left: -16px;
  top: 50%;
  transform: translateY(-50%);
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--spd-p-primary);
  border: 2px solid var(--spd-p-bg);
}

.sys-flow-step-num {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 999px;
  background: var(--spd-p-primary);
  color: var(--spd-p-bg);
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
  flex-shrink: 0;
}

.sys-flow-step-name { font-weight: 600; color: var(--spd-p-text); }
.sys-flow-step-approver { color: var(--spd-p-text-secondary); }
.sys-flow-step-stat { color: var(--spd-p-text-muted); margin-left: auto; font-size: var(--spd-font-size-sm); }

/* ── 通用 tag ────────────────────────────────────────────────────────── */
.sys-tag {
  display: inline-flex;
  align-items: center;
  border: 1px solid;
  border-radius: 6px;
  padding: 1px 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  white-space: nowrap;
}

.sys-tag.is-menu  { color: var(--spd-p-info-strong); background: var(--spd-p-bg-muted); border-color: var(--spd-p-info-border); }
.sys-tag.is-node  { color: var(--spd-p-primary); background: var(--spd-p-info-bg); border-color: var(--spd-p-info-border); }
.sys-tag.is-scope { color: var(--spd-p-warning-text); background: var(--spd-p-warning-bg); border-color: var(--spd-p-warning-border); }

/* ── 弹窗内容 ────────────────────────────────────────────────────────── */
.sys-form-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px 14px;
}

.sys-form-grid label {
  display: grid;
  gap: 5px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  color: var(--spd-p-text-secondary);
}

.sys-form-grid label.sys-form-wide { grid-column: 1 / -1; }

.md-input.is-tiny { min-width: 60px; }

/* 审批步骤 */
.sys-step-section {
  margin-top: 16px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  flex: 1 1 auto;
}

.sys-step-head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px solid var(--spd-p-border);
  margin-bottom: 8px;
}

.sys-step-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  color: var(--spd-p-text-strong);
}

.sys-step-meta {
  margin-left: auto;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-secondary);
}

.sys-step-meta strong { color: var(--spd-p-primary); font-weight: 700; }

/* 步骤表：列宽加大后横向滚动，避免弹窗内列被挤压 */
.sys-table-scroll {
  overflow-x: auto;
  overflow-y: visible;
  overscroll-behavior-x: contain;
  padding-bottom: 4px;
}

.sys-table-scroll::-webkit-scrollbar { height: 10px; }
.sys-table-scroll::-webkit-scrollbar-thumb {
  background: var(--spd-p-border-strong);
  border-radius: 999px;
}
.sys-table-scroll::-webkit-scrollbar-track { background: transparent; }

.sys-table {
  width: 100%;
  min-width: 1420px;
  border-collapse: collapse;
  font-size: var(--spd-font-size-base);
}

.sys-table thead tr {
  background: var(--spd-p-bg-muted);
  border-bottom: 1px solid var(--spd-p-border);
}

.sys-table th {
  color: var(--spd-p-text-secondary);
  font-weight: 700;
  font-size: var(--spd-font-size-table-head);
  text-align: left;
  padding: 10px 12px;
  white-space: nowrap;
}

.sys-table td {
  padding: 8px 12px;
  border-bottom: 1px solid var(--spd-p-border);
  color: var(--spd-p-text-secondary);
  vertical-align: middle;
}

.sys-table tbody tr:hover td { background: var(--spd-p-bg-muted); }
.sys-table tbody tr:last-child td { border-bottom: none; }

.sys-table.is-compact th,
.sys-table.is-compact td { padding: 6px 8px; font-size: var(--spd-font-size-sm); }

.sys-table :deep(.el-select) { width: 100%; min-width: 120px; }

.sys-step-action {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  flex-wrap: nowrap;
}

/* ── 响应式 ──────────────────────────────────────────────────────────── */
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
