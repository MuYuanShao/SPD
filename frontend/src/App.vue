<script setup lang="ts">
import { RouterView, useRoute } from 'vue-router'
import AppMain from './layout/AppMain.vue'
import LoginNoticeDialog from './components/business/LoginNoticeDialog.vue'
import { ElConfigProvider } from 'element-plus/es/components/config-provider/index.mjs'
import zhCn from 'element-plus/es/locale/lang/zh-cn.mjs'
const route = useRoute()
</script>
<template>
  <el-config-provider :locale="zhCn">
    <RouterView v-if="route.name === 'login' || route.name === 'operation-display'" />
    <AppMain v-else-if="route.matched.length" />
    <LoginNoticeDialog v-if="route.name !== 'operation-display'" />
  </el-config-provider>
</template>
