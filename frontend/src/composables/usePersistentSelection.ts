/**
 * 跨分页勾选状态保持（纯状态逻辑，不改动任何表格样式/属性）。
 *
 * 用法：
 *   const selection = usePersistentSelection<string>()
 *   // 把 @selection-change 收到的当前页勾选传进去：
 *   selection.syncVisible(visibleRows.map(r => r.code), true)
 *   // 查询/重置/删除后清空：
 *   selection.clear()
 *   // 渲染复选框 :checked="selection.has(row.code)"
 *
 * 翻页时 Element Plus 的 @selection-change 会先上报空数组（旧页行被清掉），
 * 这里只在「显式同步本页」时更新本页集合，不会把其它页已勾选的记录抹掉。
 */
import { computed, ref } from 'vue'

export function usePersistentSelection<T extends string | number>() {
  const codes = ref<string[]>([])

  function has(code: T | null | undefined): boolean {
    return code != null && codes.value.includes(String(code))
  }

  function add(code: T | null | undefined) {
    if (code == null || codes.value.includes(String(code))) return
    codes.value = [...codes.value, String(code)]
  }

  function remove(code: T | null | undefined) {
    if (code == null) return
    codes.value = codes.value.filter((item) => item !== String(code))
  }

  function toggle(code: T | null | undefined, checked: boolean) {
    if (checked) add(code)
    else remove(code)
  }

  /** 用当前页可见行与勾选结果同步本页记录，保留其它页勾选 */
  function syncVisible(visibleCodes: T[], checkedCodes: T[]) {
    const visible = new Set(visibleCodes)
    const checked = new Set(checkedCodes)
    const kept = codes.value.filter((code) => !visible.has(code as T))
    codes.value = [...kept, ...visibleCodes.filter((code) => checked.has(code)).map(String)]
  }

  function clear() {
    codes.value = []
  }

  return {
    codes,
    count: computed(() => codes.value.length),
    has,
    add,
    remove,
    toggle,
    syncVisible,
    clear
  }
}
