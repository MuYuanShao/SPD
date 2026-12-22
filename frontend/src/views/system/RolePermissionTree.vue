<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ChevronRight, Search } from '@lucide/vue'
import type { PermissionRow } from '../../api/foundation'
import { buildPermissionTree, menuLeaves, toggleMenus, type PermissionNode } from './rolePermissionTree'

const props = defineProps<{ permissions: PermissionRow[] }>()
const selected = defineModel<number[]>({ required: true })
const tree = computed(() => buildPermissionTree(props.permissions))
const ids = computed(() => new Set(selected.value))
const keyword = ref('')
const query = computed(() => keyword.value.trim().toLowerCase())
const collapsed = ref(new Set<number>())
const counts = computed(() => {
  const granted = props.permissions.filter(p => ids.value.has(p.permissionId))
  const menus = granted.filter(p => p.permissionType === 1).length
  return { menus, actions: granted.length - menus }
})
function matches(p: PermissionRow) {
  return [p.permissionName, p.permissionCode].some(text => text.toLowerCase().includes(query.value))
}
function filterTree(nodes: PermissionNode[]): PermissionNode[] {
  return nodes.flatMap(node => {
    if (matches(node.menu)) return [node]
    const children = filterTree(node.children)
    const actions = node.actions.filter(matches)
    return children.length || actions.length ? [{ ...node, children, actions }] : []
  })
}
const visible = computed(() => filterTree(tree.value.roots))
const standalone = computed(() => tree.value.standalone.filter(matches))
const rows = computed(() => {
  function flatten(nodes: PermissionNode[], depth: number): { node: PermissionNode; depth: number }[] {
    return nodes.flatMap(node => [
      { node, depth },
      ...(collapsed.value.has(node.menu.permissionId) ? [] : flatten(node.children, depth + 1))
    ])
  }
  return flatten(visible.value, 0).map(({ node, depth }) => {
    const id = node.menu.permissionId
    const original = tree.value.nodes.get(id)!
    const leaves = menuLeaves(original)
    const count = leaves.filter(key => ids.value.has(key)).length
    const group = original.children.length > 0
    return { id, node, depth, count, group, total: leaves.length,
      filtered: group && menuLeaves(node).length < leaves.length,
      parentOnly: group && !count && ids.value.has(id) }
  })
})
watch(query, () => collapsed.value.clear())
function foldAll() {
  collapsed.value = new Set([...tree.value.nodes.values()]
    .filter(n => n.children.length).map(n => n.menu.permissionId))
}
function toggleFold(id: number) {
  if (collapsed.value.has(id)) collapsed.value.delete(id)
  else collapsed.value.add(id)
}
function checkMenu(id: number, event: Event) {
  selected.value = toggleMenus(tree.value.nodes.get(id)!, (event.target as HTMLInputElement).checked,
    selected.value, tree.value.parents)
}
</script>

<template>
  <div class="permission-editor">
    <div class="tools">
      <label class="search">
        <Search :size="16" />
        <input v-model="keyword" type="search" aria-label="搜索权限" placeholder="搜索菜单、按钮或权限编码" />
      </label>
      <SpdButton label="全部展开" tone="neutral" type="button" @click="collapsed.clear()" />
      <SpdButton label="全部收起" tone="neutral" type="button" @click="foldAll" />
    </div>
    <div class="summary">
      <span>勾选菜单会联动下级菜单，按钮权限单独设置。</span>
      <strong aria-live="polite">已选 {{ counts.menus }} 项菜单 · {{ counts.actions }} 项按钮</strong>
    </div>
    <div class="grid" role="group" aria-label="菜单和按钮权限">
      <div class="row heading"><span>菜单权限</span><span>按钮权限</span></div>
      <div v-for="row in rows" :key="row.id" class="row" :class="{ group: row.group }">
        <div class="menu" :style="{ paddingLeft: 10 + row.depth * 20 + 'px' }">
          <button v-if="row.node.children.length" class="fold" type="button"
            :aria-label="(collapsed.has(row.id) ? '展开' : '收起') + row.node.menu.permissionName"
            :aria-expanded="!collapsed.has(row.id)" @click="toggleFold(row.id)">
            <ChevronRight :size="16" />
          </button>
          <label :class="{ leaf: !row.node.children.length }"
            :title="row.filtered ? '清空搜索后可批量选择整个菜单' : row.node.menu.permissionCode">
            <input type="checkbox" :checked="row.count === row.total"
              :indeterminate="row.count > 0 && row.count < row.total"
              :disabled="row.filtered" @change="checkMenu(row.id, $event)" />
            {{ row.node.menu.permissionName }}
          </label>
          <small v-if="row.group">{{ row.count }}/{{ row.total }}</small>
          <button v-if="row.parentOnly" type="button" class="orphan"
            title="仅授权父级不会显示菜单，点击移除父级授权"
            @click="selected = selected.filter(id => id !== row.id)">仅父级 · 移除</button>
        </div>
        <div class="actions">
          <label v-for="action in row.node.actions" :key="action.permissionId" :title="action.permissionCode">
            <input v-model="selected" type="checkbox" :value="action.permissionId" />
            {{ action.permissionName }}
          </label>
        </div>
      </div>
      <div v-if="standalone.length" class="row">
        <div class="menu">其他操作权限</div>
        <div class="actions">
          <label v-for="action in standalone" :key="action.permissionId" :title="action.permissionCode">
            <input v-model="selected" type="checkbox" :value="action.permissionId" />
            {{ action.permissionName }}
          </label>
        </div>
      </div>
      <p v-if="!rows.length && !standalone.length" class="empty">
        未找到匹配权限 <button type="button" @click="keyword = ''">清空搜索</button>
      </p>
    </div>
  </div>
</template>

<style scoped>
.permission-editor { display: flex; flex-direction: column; gap: 10px; height: 100%; min-height: 0; }
.tools, .summary, .menu, .actions, label { display: flex; align-items: center; gap: 8px; }
.tools, .summary, .menu, .actions { flex-wrap: wrap; }
.search { flex: 1; min-width: 175px; border: 1px solid var(--spd-p-border-strong); border-radius: var(--spd-p-field-radius); background: var(--spd-p-field-bg); min-height:var(--spd-p-field-height); padding: 0 var(--spd-p-field-padding-x); }
.search:focus-within { border-color: var(--spd-p-primary-strong); }
.search input { min-width: 0; width: 100%; font: inherit; height:auto; min-height:0; padding:0; background: transparent; color: inherit; border: none; outline: none; }
button:not(.spd-btn) { cursor: pointer; background: transparent; color: var(--spd-p-primary-strong); border: 0; font: inherit; padding: 4px; }
button:not(.spd-btn):hover { background: var(--spd-p-primary-bg); border-radius: 4px; }
.summary, small { font-size: var(--spd-font-size-sm); color: var(--spd-p-text-muted); }
.summary { justify-content: space-between; }
strong { color: var(--spd-p-primary-strong); }
.grid { flex: 1 1 auto; max-height:52vh; background:var(--spd-p-bg); font-size:var(--spd-font-size-base); overflow: auto; border: 1px solid var(--spd-p-border); border-radius: 8px; }
.row { display: grid; grid-template-columns: minmax(285px, 35%) 1fr; min-width: 540px; border-bottom: 1px solid var(--spd-p-border); }
.row:last-child { border-bottom: 0; }
.row:hover, .group { background: var(--spd-p-bg-muted); }
.heading { position: sticky; top: 0; z-index: 1; background: var(--spd-p-primary-bg); color: var(--spd-text-heading); font-weight: 600; }
.heading span { padding: 10px 14px; }
.menu, .actions { padding: 9px 12px; }
.menu { border-right: 1px solid var(--spd-p-border); gap: 4px; }
.actions { gap: 8px 18px; }
.group .menu label { font-weight: 600; }
.fold { display: grid; place-items: center; width: 24px; }
.fold[aria-expanded="true"] svg { transform: rotate(90deg); }
.leaf { margin-left: 28px; }
.grid label { cursor: pointer; gap: 6px; }
.grid input { margin: 0; width: 16px; height: 16px; accent-color: var(--spd-p-primary-strong); flex: none; }
.orphan { font-size: var(--spd-font-size-sm); color: var(--spd-p-warning-text); }
.empty { padding: 24px; text-align: center; }
</style>
