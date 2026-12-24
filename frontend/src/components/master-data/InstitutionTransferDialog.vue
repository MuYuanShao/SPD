<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { authorizeTransfer, bindInstitution, transferData, transferDecision, type TransferData } from '../../api/institutionTransfer'

const visible = ref(false)
const busy = ref(false)
const data = ref<TransferData>({ userId: 0, admin: false, rows: [] })
const campus = ref<number>()
const org = ref('')
const form = reactive({sourceId: undefined as number | undefined, targetId: undefined as number | undefined,
  productCode: '', quantity: 1, validUntil: ''})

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
      <el-table :data="data.rows" border max-height="420">
        <el-table-column prop="id" label="单号" width="76" />
        <el-table-column label="调出"><template #default="{row}">{{ row.sourceOrg }} / {{ row.sourceName }}</template></el-table-column>
        <el-table-column label="调入"><template #default="{row}">{{ row.targetOrg }} / {{ row.targetName }}</template></el-table-column>
        <el-table-column label="耗材"><template #default="{row}">{{ row.productCode }} / {{ row.productName }}</template></el-table-column>
        <el-table-column label="唯一码" min-width="160">
          <template #default="{row}"><div style="overflow-wrap:anywhere">{{ row.uniqueCodes?.length ? row.uniqueCodes.join('、') : '低值散货' }}</div></template>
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
