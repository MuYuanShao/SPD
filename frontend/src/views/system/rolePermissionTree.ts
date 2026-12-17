import type { PermissionRow } from '../../api/foundation'
import { findFeature, menuGroupFeatureCodes } from '../../config/featureCatalog'

export interface PermissionNode {
  menu: PermissionRow
  children: PermissionNode[]
  actions: PermissionRow[]
}

// These pages share a navigation entry or a permission with another page.
const navigationCodes: Record<string, string[]> = {
  'supplier-manufacturer-management': ['supplier-management', 'manufacturer-management'],
  'picking-records': ['picking-delivery']
}

const actionOwners: Record<string, string> = {
  'quota-packing-task': 'packing-task-confirmation',
  'quota-package-label': 'quota-package-template',
  'product-catalog': 'hospital-product-catalog',
  role: 'role-permission',
  user: 'user-management'
}

export function buildPermissionTree(permissions: PermissionRow[]) {
  const menus = permissions.filter(p => p.permissionType === 1)
  const nodes = new Map<number, PermissionNode>()
  const byCode = new Map<string, PermissionNode>()
  for (const menu of menus) {
    const node: PermissionNode = { menu, children: [], actions: [] }
    nodes.set(menu.permissionId, node)
    byCode.set(menu.permissionCode, node)
  }

  // Most historical menu rows have parent_id=0. Use the actual navigation order
  // and keep uncatalogued permissions editable, including legacy grants.
  const parents = new Map<number, PermissionNode>()
  const groups: PermissionNode[] = []
  function attach(parent: PermissionNode | undefined, child: PermissionNode | undefined) {
    if (!parent || !child || parents.has(child.menu.permissionId)) return
    for (let p: PermissionNode | undefined = parent; p; p = parents.get(p.menu.permissionId)) {
      if (p === child) return
    }
    parents.set(child.menu.permissionId, parent)
    parent.children.push(child)
  }
  for (const code of menuGroupFeatureCodes) {
    const group = byCode.get(code)
    if (!group) continue
    groups.push(group)
    for (const child of findFeature(code)?.children ?? []) {
      for (const key of navigationCodes[child] ?? [child]) attach(group, byCode.get(key))
    }
  }
  for (const node of nodes.values()) {
    if (!groups.includes(node)) attach(nodes.get(node.menu.parentId), node)
  }
  const roots = [...groups, ...Array.from(nodes.values()).filter(node =>
    !groups.includes(node) && !parents.has(node.menu.permissionId))]
  const standalone: PermissionRow[] = []
  for (const action of permissions.filter(p => p.permissionType !== 1)) {
    const prefix = action.permissionCode.split(':')[0]
    const owner = nodes.get(action.parentId) ?? byCode.get(actionOwners[prefix] ?? prefix)
    if (owner) owner.actions.push(action)
    else standalone.push(action)
  }
  return { roots, standalone, parents, nodes }
}

export function menuLeaves(node: PermissionNode): number[] {
  return node.children.length ? node.children.flatMap(menuLeaves) : [node.menu.permissionId]
}

export function toggleMenus(node: PermissionNode, checked: boolean, current: number[],
                            parents: Map<number, PermissionNode>) {
  const ids = new Set(current)
  function setBranch(branch: PermissionNode) {
    if (checked) ids.add(branch.menu.permissionId)
    else ids.delete(branch.menu.permissionId)
    branch.children.forEach(setBranch)
  }
  setBranch(node)
  for (let parent = parents.get(node.menu.permissionId); parent; parent = parents.get(parent.menu.permissionId)) {
    if (parent.children.some(child => ids.has(child.menu.permissionId))) ids.add(parent.menu.permissionId)
    else ids.delete(parent.menu.permissionId)
  }
  return [...ids]
}
