import { ref, watch } from 'vue'

/**
 * AI 医护助手悬浮球的显示开关。
 *
 * 设计要点：
 *   1. 模块级单例 —— 顶部导航的开关与悬浮球组件共享同一份状态，无需 props 透传；
 *   2. 持久化到 localStorage，刷新/重新登录后保持上次选择；
 *   3. 默认开启，读取失败（隐私模式等）时也回退为开启，避免误伤。
 */
const STORAGE_KEY = 'spd.aiAssistant.visible'

function readStored(): boolean {
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY)
    return raw === null ? true : raw !== '0'
  } catch {
    return true
  }
}

const visible = ref(readStored())

watch(visible, value => {
  try {
    window.localStorage.setItem(STORAGE_KEY, value ? '1' : '0')
  } catch {
    /* localStorage 不可用时只影响持久化，不影响本次会话 */
  }
})

export function useAiAssistantVisibility() {
  function show() { visible.value = true }
  function hide() { visible.value = false }
  function toggle() { visible.value = !visible.value }
  return { visible, show, hide, toggle }
}
