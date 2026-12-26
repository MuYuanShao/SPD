<script setup lang="ts">
import { ElCollapse, ElCollapseItem } from 'element-plus'
import 'element-plus/es/components/collapse/style/css'
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { publishTransferTerms, authorizeTransfer, bindInstitution, transferData, transferDecision, type TransferData } from '../../api/institutionTransfer'

const visible = ref(false)
const busy = ref(false)
const data = ref<TransferData>({ userId: 0, admin: false, rows: [] })
const campus = ref<number>()
const org = ref('')
const form = reactive({sourceId: undefined as number | undefined, targetId: undefined as number | undefined,
  productCode: '', quantity: 1, validUntil: ''})

const terms = reactive({ org: '', productCode: '', price: undefined as number | undefined, scope: '' })
const orgs = computed(() => [...new Set(data.value.campuses?.map(c => c.org))])
const scopeLabel = (scope: string) => scope === 'campus' ? '按院区' : '机构汇总'
async function publish() {
  if (!terms.org || !terms.productCode || !terms.price || !terms.scope) {
    ElMessage.warning('请填写机构、耗材编码、最小单位单价及结算范围')
    return
  }
  const body = { ...terms }
  if (await ElMessageBox.confirm(`确认发布 ${body.org} / ${body.productCode} 的调拨单价 ${body.price} 元，${scopeLabel(body.scope)}结算？相关未执行单需撤销后重新授权。`).catch(() => false))
    await update(() => publishTransferTerms(body))
}

const high = ref(false)
const scan = ref('')
const codes = computed(() => scan.value.split(/\r?\n/).map(v => v.trim()).filter(Boolean))
function authorize() {
  const uniqueCodes = high.value ? codes.value : []
  if (high.value && (!uniqueCodes.length || new Set(uniqueCodes).size !== uniqueCodes.length)) {
    ElMessage.warning('请逐件扫码，唯一码不能为空或重复')
    return
  }
  const payload = { ...form, uniqueCodes, quantity: high.value ? uniqueCodes.length : form.quantity }
  void update(async () => {
    await authorizeTransfer(payload)
    scan.value = ''
  })
}
async function update(action?: () => Promise<unknown>) {
  if (busy.value) return
  busy.value = true
  try {
    if (action) {
      await action()
      ElMessage.success('操作成功')
    }
    data.value = await transferData()
    visible.value = true
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '调拨操作失败')
  } finally { busy.value = false }
}
async function assign() {
  const id = campus.value
  const code = org.value.trim()
  if (!id || !code) return
  if (await ElMessageBox.confirm('变更院区机构会改变调拨权限，已授权单据将重新校验。确认变更？').catch(() => false))
    await update(() => bindInstitution(id,code))
}
async function decide(id: number, action: string) {
  if (await ElMessageBox.confirm('确认操作调拨单 ' + id + '？双方确认齐全将立即调拨库存。').catch(() => false))
    await update(() => transferDecision(id,action))
}
</script>
<template>
  <el-button @click="update()">跨机构调拨</el-button>
  <el-dialog v-model="visible" title="跨机构调拨" width="90%" append-to-body>
    <div v-loading="busy">
      <p>默认所有院区属于 HOSPITAL。低值散货和高值耗材均需逐单授权，由另一名管理员审批后，双方仓库负责人分别确认。</p>
      <template v-if="data.admin">
        <el-form inline>
          <el-form-item label="所属机构">
            <el-select v-model="campus" style="width: 240px" placeholder="选择院区">
              <el-option v-for="c in data.campuses" :key="c.id" :value="c.id" :label="c.name + ' / ' + c.org" />
            </el-select>
          </el-form-item>
          <el-form-item><el-input v-model.trim="org" placeholder="机构编码" maxlength="48" /></el-form-item>
          <el-button @click="assign">变更机构</el-button>
        </el-form>
        <el-collapse>
          <el-collapse-item title="机构调拨单价与结算范围（双方均须配置）">
            <p>同一机构各院区共用一份配置。调拨金额供双方核对，不修改医院采购价，不自动生成应付。</p>
            <el-form inline>
              <el-form-item label="机构">
                <el-select v-model="terms.org" filterable style="width:160px">
                  <el-option v-for="o in orgs" :key="o" :value="o" :label="o" />
                </el-select>
              </el-form-item>
              <el-form-item><el-input v-model.trim="terms.productCode" placeholder="医院耗材编码" /></el-form-item>
              <el-form-item label="最小单位单价"><el-input-number v-model="terms.price" :precision="6" :min="0.000001" :controls="false" /></el-form-item>
              <el-form-item label="结算范围">
                <el-select v-model="terms.scope" style="width:130px">
                  <el-option label="按院区" value="campus" />
                  <el-option label="机构汇总" value="institution" />
                </el-select>
              </el-form-item>
              <el-button @click="publish">发布配置</el-button>
            </el-form>
            <el-table :data="data.terms" border max-height="180">
              <el-table-column prop="org" label="机构" />
              <el-table-column prop="productCode" label="编码" />
              <el-table-column prop="price" label="调拨单价" />
              <el-table-column label="结算范围"><template #default="{ row }">{{ scopeLabel(row.scope) }}</template></el-table-column>
              <el-table-column label="操作"><template #default="{ row }"><el-button link @click="Object.assign(terms,row)">编辑</el-button></template></el-table-column>
            </el-table>
          </el-collapse-item>
        </el-collapse>
        <el-form inline>
          <el-form-item v-for="side in (['sourceId','targetId'] as const)" :key="side" :label="side === 'sourceId' ? '调出' : '调入'">
            <el-select v-model="form[side]" filterable style="width:220px" placeholder="已设负责人的仓库">
              <el-option v-for="w in data.warehouses" :key="w.id" :value="w.id" :label="[w.org,w.campus,w.name].join(' / ')" />
            </el-select>
          </el-form-item>
          <el-form-item><el-input v-model.trim="form.productCode" placeholder="医院耗材编码" /></el-form-item>
          <el-form-item label="耗材类型">
            <el-switch v-model="high" inactive-text="低值散货" active-text="高值耗材" @change="scan = ''" />
          </el-form-item>
          <el-form-item v-if="high" :label="'唯一码（' + codes.length + ' 件）'">
            <el-input v-model="scan" type="textarea" :rows="3" placeholder="逐件扫码，每行一个唯一码" style="width:300px" />
          </el-form-item>
          <el-form-item v-else label="数量"><el-input-number v-model="form.quantity" :min="1" :precision="0" /></el-form-item>
          <el-form-item><el-date-picker v-model="form.validUntil" value-format="YYYY-MM-DD" placeholder="授权有效期至" /></el-form-item>
          <el-button type="primary" :disabled="!form.sourceId || !form.targetId || !form.productCode || !form.validUntil || busy || (high && !codes.length)" @click="authorize">单次授权</el-button>
        </el-form>
      </template>
      <el-button @click="update()">刷新进度</el-button>
      <el-collapse v-if="data.settlements?.length">
        <el-collapse-item title="调拨结算汇总（当前权限范围内的已执行单据）">
          <el-table :data="data.settlements" border max-height="200">
            <el-table-column prop="org" label="机构" />
            <el-table-column label="方向"><template #default="{ row }">{{ row.direction === 'out' ? '调出' : '调入' }}</template></el-table-column>
            <el-table-column label="结算范围"><template #default="{ row }">{{ row.campus || '机构汇总' }}</template></el-table-column>
            <el-table-column prop="lineCount" label="单数" />
            <el-table-column label="金额（元）"><template #default="{ row }">{{ Number(row.amount).toFixed(2) }}</template></el-table-column>
          </el-table>
        </el-collapse-item>
      </el-collapse>
      <el-table :data="data.rows" border max-height="420">
        <el-table-column prop="id" label="单号" width="76" />
        <el-table-column label="调出"><template #default="{row}">{{ row.sourceOrg }} / {{ row.sourceName }}</template></el-table-column>
        <el-table-column label="调入"><template #default="{row}">{{ row.targetOrg }} / {{ row.targetName }}</template></el-table-column>
        <el-table-column label="耗材"><template #default="{row}">{{ row.productCode }} / {{ row.productName }}</template></el-table-column>
        <el-table-column label="唯一码" min-width="160">
          <template #default="{row}"><div style="overflow-wrap:anywhere">{{ row.uniqueCodes?.length ? row.uniqueCodes.join('、') : '低值散货' }}</div></template>
        </el-table-column>
        <el-table-column label="授权单价 / 金额（元） / 结算范围" min-width="260">
          <template #default="{row}">
            <div v-if="row.sourceScope">调出 {{ row.sourcePrice }} / {{ row.sourceAmount }} / {{ scopeLabel(row.sourceScope) }}</div>
            <div v-if="row.targetScope">调入 {{ row.targetPrice }} / {{ row.targetAmount }} / {{ scopeLabel(row.targetScope) }}</div>
            <span v-if="!row.sourceScope && !row.targetScope">历史单据无配置</span>
          </template>
        </el-table-column>
        <el-table-column prop="quantity" label="数量" width="90" />
        <el-table-column prop="validUntil" label="有效期至" width="120" />
        <el-table-column label="进度与操作" width="310">
          <template #default="{row}">
            <span v-if="row.executed || row.cancelled || row.expired">{{ row.executed ? '已调拨' : row.cancelled ? '已撤销' : '已过期' }}</span>
            <template v-else>
              {{ !row.approver ? '待审批' : row.sent ? '待调入确认' : row.accepted ? '待调出确认' : '待双方确认' }}
              <el-button v-if="data.admin && !row.approver && row.author !== data.userId" link type="primary" @click="decide(row.id,'approve')">审批通过</el-button>
              <el-button v-if="row.approver && !row.sent && row.sourceManager === data.userId" link type="primary" @click="decide(row.id,'send')">确认调出</el-button>
              <el-button v-if="row.approver && !row.accepted && row.targetManager === data.userId" link type="primary" @click="decide(row.id,'receive')">确认调入</el-button>
              <el-button v-if="data.admin" link type="danger" @click="decide(row.id,'cancel')">撤销</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
    </div>
  </el-dialog>
</template>
