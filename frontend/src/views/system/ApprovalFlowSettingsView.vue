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
  ClipboardCheck,
  Edit3,
  FileText,
  GitBranch,
  GitMerge,
  Layers,
  ListTree,
  Plus,
  RefreshCw,
  Save,
  Settings2,
  Trash2
} from '@lucide/vue'
import {
  createApprovalFlow,
  fetchApprovalFlowOptions,
  fetchApprovalFlows,
  updateApprovalFlow,
  type ApprovalFlowNodeOption,
  type ApprovalFlowOptions,
  type ApprovalFlowPayload,
  type ApprovalFlowRow,
  type ApprovalFlowStep
} from '../../api/approvalFlows'
import BaseModal from '../../components/common/BaseModal.vue'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import { useNotify } from '../../composables/useNotify'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'

const notify = useNotify()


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
  'plan-approval':            '采购计划审批',
  'order-approval':           '采购订单审批',
  'receiving-approval':       '收货验收审批',
  'requisition-approval':     '申领审批',
  'stocktaking-approval':     '盘点审批',
  'price-adjustment-approval':'调价审批',
  'settlement-confirm':       '结算确认'
}

// ── 数据 ─────────────────────────────────────────────────────────────────────
/**
 * 【Tab 数据隔离】
 * allRows 保存「不带任何筛选」的完整审批流集合：
 *   - Tab 徽标数量一律由 allRows 统计，
 *     避免切换 Tab 后其它 Tab 的计数被当前筛选结果带成 0（数据联动 Bug）。
 * tabRowsByCode 保存「每个 Tab 各自查回来的行」，
 *   - 避免不同 Tab 共用同一份 rows，切 Tab 时旧数据串味。
 */
const allRows = ref<ApprovalFlowRow[]>([])
/** 当前 Tab 实际展示的行（按 Tab 各自独立保存） */
const rows = ref<ApprovalFlowRow[]>([])
/** 每个 Tab 的筛选条件（按 featureCode 隔离，'' 表示全部菜单） */
const tabFilters = reactive<Record<string, { keyword: string; status: string }>>({})
/** 每个 Tab 的分页/数据缓存（按 featureCode 隔离） */
const tabRowsByCode = reactive<Record<string, ApprovalFlowRow[]>>({})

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

const activeFeatureCode = ref('')

/** 取当前 Tab 的筛选状态（不存在则惰性创建） */
function tabFilterOf(featureCode: string) {
  const key = featureCode || '__all__'
  if (!tabFilters[key]) tabFilters[key] = { keyword: '', status: '' }
  return tabFilters[key]
}

/** 当前 Tab 的关键字 / 状态（与筛选条 v-model 双向绑定） */
const currentKeyword = computed({
  get: () => tabFilterOf(activeFeatureCode.value).keyword,
  set: (value: string) => {
    tabFilterOf(activeFeatureCode.value).keyword = value
  }
})
const currentStatus = computed({
  get: () => tabFilterOf(activeFeatureCode.value).status,
  set: (value: string) => {
    tabFilterOf(activeFeatureCode.value).status = value
  }
})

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
/**
 * Tab 分组与计数。
 * 计数一律来自 allRows（未筛选全集），
 * 保证切换 Tab / 输入关键字时其它 Tab 的徽标数量不会跟着变。
 */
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
  for (const row of allRows.value) {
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

/**
 * 当前 Tab 展示的行：直接使用「当前 Tab 自己的数据缓存」。
 * 不再在前端做二次关键字过滤 —— 后端已按关键字/状态过滤，
 * 前端再过滤一遍会与后端分页口径不一致。
 */
const filteredRows = computed(() => rows.value)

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

/* =====================================================================
 * 弹窗内「审批步骤」列表的列宽配置
 * ---------------------------------------------------------------------
 * 【为什么弹窗内的列表也需要列宽拖拽】
 *   用户诉求：「弹窗的列表除了没有列设置，都要有调节宽度的功能」。
 *   即：列显隐设置（列设置面板）可以不做，但**列宽拖拽必须有**。
 *   审批步骤表的「步骤名称」「角色 / 人员 / 部门参与」三列内容长短差异极大，
 *   固定列宽必然出现「有的列挤成一团、有的列大片留白」。
 *
 * 【复用全站既有能力，不自造一套】
 *   直接复用 composables/useListColumns.ts：
 *   - Element Plus 原生的表头边框拖拽（resizable + @header-dragend）；
 *   - 拖拽结果写回本地列配置并持久化到 localStorage；
 *   - 拖拽某一列时冻结其它列的当前宽度（拖一列不影响其它列）。
 *   该 composable 是全站 26 个列表页共用的唯一来源，本页不新增样式逻辑。
 *
 * 【本表与页面级列表分开配置】
 *   页面级列表是「行卡」形态，没有列宽概念；
 *   这里只针对弹窗内的审批步骤表建立一套独立的列配置。
 * ===================================================================== */
const STEP_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'order', label: '顺序', width: 90, visible: true, minWidth: 70, maxWidth: 160 },
  { key: 'name', label: '步骤名称', width: 180, visible: true, minWidth: 130, maxWidth: 360 },
  { key: 'role', label: '角色参与', width: 150, visible: true, minWidth: 120, maxWidth: 260 },
  { key: 'user', label: '人员参与', width: 150, visible: true, minWidth: 120, maxWidth: 260 },
  { key: 'dept', label: '部门参与', width: 170, visible: true, minWidth: 130, maxWidth: 300 },
  { key: 'minApprovals', label: '最少通过', width: 100, visible: true, minWidth: 85, maxWidth: 180 },
  { key: 'dataScope', label: '数据隔离', width: 140, visible: true, minWidth: 110, maxWidth: 240 },
  { key: 'status', label: '状态', width: 90, visible: true, minWidth: 75, maxWidth: 160 },
  /**
   * 【操作列 —— 宽度放大】
   *   旧实现是原生 <table> 的 `style="width:80px"`，两个按钮（停用/启用 + 删除）
   *   挤在 80px 里，文字被挤压换行、几乎点不准。
   *   现在给到 180px：足以横排「停用 / 启用」+「删除」两个语义按钮（含图标与间距），
   *   并且**可以继续拖拽放大**（上限 360px），按钮再多也不至于被裁切。
   */
  { key: 'actions', label: '操作', width: 180, visible: true, minWidth: 150, maxWidth: 360 }
]

const stepCols = useListColumns({
  storageKey: 'spd-approval-flow-steps-cols-v1',
  defaults: STEP_COL_DEFAULTS,
  // fixed 模式：列宽恒等于用户设定值，拖拽结果稳定，不会被自适应改写
  fitMode: 'fixed',
  minWidth: 70,
  maxWidth: 360
})

/** 取列宽绑定（width + minWidth），供 el-table-column 使用 */
function stepColBinding(key: string) {
  return { width: stepCols.columnWidth(key) }
}

/** 表头拖拽结束：把新宽度写回列配置（复用全站统一实现） */
function onStepHeaderDragEnd(width: number, oldWidth: number, column: any) {
  stepCols.handleHeaderDragEnd(width, oldWidth, column)
}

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
/**
 * 加载数据。
 *  - allRows：不带筛选的完整集合（用于 Tab 徽标计数），只在首次进入时拉一次；
 *  - rows   ：当前 Tab 的数据（带当前 Tab 自己的关键字/状态筛选），存入 tabRowsByCode。
 * 这样「切换 Tab」不会影响其它 Tab 的计数，「输入关键字」也只影响当前 Tab。
 */
async function loadAll() {
  loading.value = true
  error.value = ''
  const featureCode = activeFeatureCode.value
  const filter = tabFilterOf(featureCode)
  try {
    const [optionRows, flowRows] = await Promise.all([
      fetchApprovalFlowOptions(),
      fetchApprovalFlows({
        featureCode,
        keyword: filter.keyword,
        status: filter.status
      })
    ])
    options.value = optionRows
    rows.value = flowRows
    tabRowsByCode[featureCode || '__all__'] = flowRows

    // 首次进入时补一份不带筛选的全集，用于 Tab 徽标计数
    if (!allRows.value.length) {
      try {
        allRows.value = await fetchApprovalFlows({})
      } catch {
        // 全集拉取失败不影响主流程，退化用当前 Tab 数据
        allRows.value = flowRows
      }
    }
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '审批流配置加载失败')
  } finally {
    loading.value = false
  }
}

function selectFeature(featureCode: string) {
  if (activeFeatureCode.value === featureCode) return
  activeFeatureCode.value = featureCode
  // 切换 Tab：恢复该 Tab 自己的筛选条件，并加载该 Tab 自己的数据
  loadAll()
}

function resetQuery() {
  const filter = tabFilterOf(activeFeatureCode.value)
  filter.keyword = ''
  filter.status = ''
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

    <!-- Tab（菜单分组） -->
    <div class="sys-tabs">
      <button type="button" :class="['sys-tab', { active: activeFeatureCode === '' }]" @click="selectFeature('')">
        <Layers :size="14" /> 全部菜单
        <span class="sys-tab-count">{{ allRows.length }}</span>
      </button>
      <button v-for="feature in featureGroups" :key="feature.featureCode" type="button"
        :class="['sys-tab', { active: activeFeatureCode === feature.featureCode }]"
        @click="selectFeature(feature.featureCode)">
        <ClipboardCheck :size="14" /> {{ featureLabel(feature) }}
        <span class="sys-tab-count">{{ feature.count }}</span>
      </button>
    </div>

    <!-- 筛选区：统一使用 SpdFilterBar（按钮顺序「重置 → 查询」） -->
    <SpdFilterBar :loading="loading" @submit="loadAll" @reset="resetQuery">
      <label>
        <span>菜单 / 节点 / 备注 / 作用对象</span>
        <input
          v-model.trim="currentKeyword"
          class="md-input"
          placeholder="搜索菜单 / 节点 / 备注 / 作用对象"
          aria-label="菜单、节点、备注或作用对象关键字"
          @keyup.enter="loadAll"
        />
      </label>
      <label>
        <span>状态</span>
        <el-select v-model="currentStatus" class="md-select" popper-class="spd-select-popper" placeholder="全部状态">
          <el-option label="全部状态" value="" />
          <el-option label="启用" value="1" />
          <el-option label="停用" value="0" />
        </el-select>
      </label>
    </SpdFilterBar>

    <!-- 消息 -->
    <!-- 消息：操作反馈统一走顶部 ElMessage 弹层；
         这里只保留表单校验提示，请求失败由通用消息接口抛出。 -->
    <div v-if="error" class="sys-error" role="alert">{{ error }}</div>

    <!-- 列表：每一项是一张"行卡"；动作按钮排在列表卡片工具栏首位 -->
    <MdDataTableCard class="master-table-card sys-flow-table-card">
      <template #toolbar>
        <SpdButton label="新增审批流" tone="primary" @click="openCreateDialog">
          <template #icon><Plus :size="15" /></template>
        </SpdButton>
      </template>
      <template #meta-extra>
        <span class="md-chip primary">共 {{ filteredRows.length }} 条</span>
      </template>
      <div v-if="loading" class="sys-loading-card">
        <i class="sys-loading-icon"><RefreshCw :size="20" /></i>
        <p>正在加载审批流...</p>
      </div>
      <div v-else-if="!filteredRows.length" class="sys-empty">
        <i class="sys-empty-icon"><GitBranch :size="36" /></i>
        <p>当前筛选下暂无审批流配置</p>
        <SpdButton label="新增审批流" tone="primary" @click="openCreateDialog">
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
          <div class="sys-flow-card-actions">
            <!--
              【操作列配色 · 全站标准】
                用户诉求：「外面的列表的操作列的按钮要用不同颜色去区分不同功能」。
                本页是**行卡**形态（不是 el-table），因此没有 .ulc-action 可复用，
                但语义色**必须**与全站页面级列表一致：
                  编辑   → 主色青（primary）：常规业务动作
                  停用   → 警告色（warning）：可逆但需注意，不与「删除」同色
                  启用   → 成功绿（success）：正向结果
                配色来源统一走 SpdButton 的 tone（全局按钮注册表 config/buttonStyle.ts），
                不自创色值；形态统一用 ghost（描边），三者在密集行卡里一眼可分。
              -->
            <SpdButton
              v-if="row.status === 1"
              label="停用"
              variant="ghost"
              tone="warning"
              @click="toggleStatus(row)"
            ></SpdButton>
            <SpdButton
              v-else
              label="启用"
              variant="ghost"
              tone="success"
              @click="toggleStatus(row)"
            ></SpdButton>
            <SpdButton label="编辑" variant="ghost" tone="primary" @click="openEditDialog(row)">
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
    </MdDataTableCard>

    <!-- 新增 / 编辑 弹窗：统一使用全站标准弹窗组件 BaseModal -->
    <BaseModal
      :open="dialogOpen"
      :title="dialogMode === 'edit' ? '编辑审批流' : '新增审批流'"
      subtitle="绑定菜单与作用域，并配置多级审批步骤"
      size="xl"
      @close="closeDialog"
    >
      <template #body>

          <!-- 弹窗第 1 段：基本信息 -->
          <section class="sys-dialog-section">
            <div class="sys-dialog-section-title">
              <i class="sys-dialog-section-icon is-green"><GitMerge :size="13" /></i>
              <h4>基本信息</h4>
            </div>
            <div class="sys-form-grid">
              <label><span>菜单界面</span>
                <el-select v-model="dialogFeatureCode" :disabled="dialogMode === 'edit'" popper-class="spd-select-popper" placeholder="请选择菜单界面">
                  <el-option v-for="node in dialogNodeOptions" :key="node.featureCode" :label="featureLabel(node)" :value="node.featureCode" />
                </el-select>
              </label>
              <label><span>审批节点</span>
                <input :value="dialogForm.nodeName" readonly class="sys-input" />
              </label>
              <label><span>适用范围</span>
                <el-select v-model="dialogForm.scopeType" popper-class="spd-select-popper" placeholder="请选择适用范围">
                  <el-option v-for="scope in scopeOptions.filter(item => dialogForm.featureCode !== 'pending-product-catalog' || item.value !== 'warehouse')"
                    :key="scope.value" :label="scope.label" :value="scope.value" />
                </el-select>
              </label>
              <label><span>适用对象</span>
                <input v-model.trim="dialogForm.scopeId" class="sys-input" placeholder="default" />
              </label>
              <label><span>流程数据隔离</span>
                <el-select v-model.number="dialogForm.dataScope" popper-class="spd-select-popper" placeholder="请选择数据隔离">
                  <el-option v-for="scope in dataScopeOptions" :key="scope.value" :label="scope.label" :value="scope.value" />
                </el-select>
              </label>
              <label><span>流程状态</span>
                <el-select v-model.number="dialogForm.status" popper-class="spd-select-popper" placeholder="请选择流程状态">
                  <el-option label="启用" :value="1" />
                  <el-option label="停用" :value="0" />
                </el-select>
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
              <!--
                【弹窗内列表标准】改用标准 <el-table>（.spd-modal-el-table 变体）：
                  浅灰表头 + 700 加粗 + 深色字、行底纯白、无斑马纹、保留 Hover 高亮。
                之所以从原生 <table class="spd-modal-table"> 换成 el-table：
                  el-table **原生支持 resizable + @header-dragend**，
                  用户可以直接拖拽表头边框调节列宽 —— 这正是
                  「弹窗的列表除了没有列设置，都要有调节宽度的功能」的要求。
                  原生 <table> 无法提供这套拖拽能力。
                列宽由 composables/useListColumns.ts 统一管理
                （拖拽结果写回配置并持久化，拖一列不影响其它列）。

                ⚠️ border 属性**不能省**：
                  Element Plus 的表头拖拽手柄只在表格启用 border 时才渲染
                  （table-header/event-helper.mjs 的 handleMouseDown 里
                  判断 `props.border`，没有 border 就不会挂 mousemove 拖拽），
                  于是 @header-dragend 永远不触发 —— 表现就是
                  「表头拖不动、列宽调不了」。
                  全站其它带列宽拖拽的列表（待审批目录 / 证照管理 / 主数据列表）
                  都同时带 border。 -->
              -->
              <el-table
                class="spd-modal-el-table sys-step-table"
                :data="dialogForm.steps"
                style="width: 100%"
                row-key="stepOrder"
                border
                @header-dragend="onStepHeaderDragEnd"
              >
                <el-table-column
                  column-key="order"
                  label="顺序"
                  align="center"
                  resizable
                  v-bind="stepColBinding('order')"
                >
                  <template #default="{ row }">
                    <input v-model.number="row.stepOrder" min="1" type="number" class="sys-input is-tiny" />
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="name"
                  label="步骤名称"
                  resizable
                  v-bind="stepColBinding('name')"
                >
                  <template #default="{ row }">
                    <input v-model.trim="row.stepName" class="sys-input" />
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="role"
                  label="角色参与"
                  resizable
                  v-bind="stepColBinding('role')"
                >
                  <template #default="{ row }">
                    <el-select v-model.number="row.roleId" popper-class="spd-select-popper" placeholder="不指定角色" @change="setStepApproverType(row, 'role')">
                      <el-option label="不指定角色" :value="undefined" />
                      <el-option v-for="r in options.roles" :key="r.roleId" :label="r.roleName" :value="r.roleId" />
                    </el-select>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="user"
                  label="人员参与"
                  resizable
                  v-bind="stepColBinding('user')"
                >
                  <template #default="{ row }">
                    <el-select v-model.number="row.userId" popper-class="spd-select-popper" placeholder="不指定人员" @change="setStepApproverType(row, row.approverType === 'dept_manager' ? 'dept_manager' : 'user')">
                      <el-option label="不指定人员" :value="undefined" />
                      <el-option v-for="u in options.users" :key="u.userId" :label="u.realName" :value="u.userId" />
                    </el-select>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="dept"
                  label="部门参与"
                  resizable
                  v-bind="stepColBinding('dept')"
                >
                  <template #default="{ row }">
                    <el-select v-model.number="row.deptId" popper-class="spd-select-popper" placeholder="按单据科室（需指定负责人）" @change="setStepApproverType(row, 'dept_manager')">
                      <el-option label="按单据科室（需指定负责人）" :value="undefined" />
                      <el-option v-for="d in options.departments" :key="d.deptId" :label="d.deptName" :value="d.deptId" />
                    </el-select>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="minApprovals"
                  label="最少通过"
                  align="center"
                  resizable
                  v-bind="stepColBinding('minApprovals')"
                >
                  <template #default="{ row }">
                    <input v-model.number="row.minApprovals" min="1" type="number" class="sys-input is-tiny" />
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="dataScope"
                  label="数据隔离"
                  resizable
                  v-bind="stepColBinding('dataScope')"
                >
                  <template #default="{ row }">
                    <el-select v-model.number="row.dataScope" popper-class="spd-select-popper" placeholder="请选择数据隔离">
                      <el-option v-for="scope in dataScopeOptions" :key="scope.value" :label="scope.label" :value="scope.value" />
                    </el-select>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="status"
                  label="状态"
                  align="center"
                  resizable
                  v-bind="stepColBinding('status')"
                >
                  <template #default="{ row }">
                    <SpdStatusChip
                      :tone="row.status === 1 ? 'success' : 'danger'"
                      :label="row.status === 1 ? '启用' : '停用'"
                      size="sm"
                    />
                  </template>
                </el-table-column>
                <!--
                  【操作列 · 宽度放大 + 语义分色】
                    · 宽度：180px（可继续拖到 360px），旧实现只有 80px，两个按钮挤成一团；
                    · 排布：td 保持 table-cell，内部用 flex 容器横排并垂直居中
                      （照抄样板间 WarehouseLocationDialog 的 .warehouse-action-cell /
                       .warehouse-action-inner 写法：td 绝不能改成 inline-flex，
                       否则行高不再由它参与计算，按钮会被挤到上下行之间）；
                    · 配色：「停用 / 启用」与「删除」用不同语义色区分
                      （停用=危险红、启用=成功绿、删除=危险红但形态不同 →
                       这里停用/启用走 SpdButton 注册表，删除额外加 danger 描边区分）。
                -->
                <el-table-column
                  column-key="actions"
                  label="操作"
                  align="center"
                  resizable
                  v-bind="stepColBinding('actions')"
                >
                  <template #default="{ row, $index }">
                    <div class="sys-step-action">
                      <!-- 启用 / 停用：可逆操作 → 走全站按钮注册表（启用=success 绿、停用=danger 红） -->
                      <SpdButton
                        v-if="row.status === 1"
                        label="停用"
                        variant="ghost"
                        tone="danger"
                        @click="row.status = 0"
                      ></SpdButton>
                      <SpdButton
                        v-else
                        label="启用"
                        variant="ghost"
                        tone="success"
                        @click="row.status = 1"
                      ></SpdButton>
                      <!-- 删除：不可逆操作 → 独立 danger 描边按钮，与停用/启用区分 -->
                      <button
                        type="button"
                        class="sys-step-action-btn is-danger"
                        @click="removeStep($index)"
                      >
                        <Trash2 :size="13" />
                        删除
                      </button>
                    </div>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </section>

      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="saving" @click="closeDialog"></SpdButton>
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
