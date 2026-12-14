<template>
  <div :class="classObj" class="app-wrapper">
    <div v-if="device === 'mobile' && sidebar.opened" class="drawer-bg" @click="handleClickOutside" />
    <sidebar class="sidebar-container" />
    <div :class="{ hasTagsView: settingsStore.tagsView }" class="main-container">
      <button class="ai-lazy-trigger" type="button" aria-label="打开 AI 助手" @click="chatLoaded = true" v-if="!chatLoaded">
        <span>AI</span>
      </button>
      <div :class="{ 'fixed-header': settingsStore.fixedHeader }">
        <navbar />
        <tags-view v-if="settingsStore.tagsView" />
      </div>
      <app-main />
      <ChatWidget v-if="chatLoaded" :initial-open="true" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref } from 'vue'
import { useAppStore } from '@/store/modules/app'
import { useSettingsStore } from '@/store/modules/settings'
import Sidebar from './components/Sidebar.vue'
import Navbar from './components/Navbar.vue'
import TagsView from './components/TagsView.vue'
import AppMain from './components/AppMain.vue'
const ChatWidget = defineAsyncComponent(() => import('@/components/ChatWidget/index.vue'))

const appStore = useAppStore()
const settingsStore = useSettingsStore()
const chatLoaded = ref(false)
const mobileQuery = window.matchMedia('(max-width: 991px)')

function syncDevice() {
  const isMobile = mobileQuery.matches
  appStore.toggleDevice(isMobile ? 'mobile' : 'desktop')
  if (isMobile) appStore.closeSidebar(true)
}

onMounted(() => {
  syncDevice()
  mobileQuery.addEventListener('change', syncDevice)
})
onBeforeUnmount(() => mobileQuery.removeEventListener('change', syncDevice))

const sidebar = computed(() => appStore.sidebar)
const device = computed(() => appStore.device)

const classObj = computed(() => ({
  hideSidebar: !sidebar.value.opened,
  openSidebar: sidebar.value.opened,
  withoutAnimation: sidebar.value.withoutAnimation,
  mobile: device.value === 'mobile',
}))

function handleClickOutside() {
  appStore.closeSidebar(false)
}
</script>

<style lang="scss" scoped>
@use '@/styles/variables' as *;
.app-wrapper {
  position: relative;
  height: 100%;
  width: 100%;

  &.mobile.openSidebar {
    position: fixed;
    top: 0;
  }
}

.drawer-bg {
  background: #000;
  opacity: 0.3;
  width: 100%;
  top: 0;
  height: 100%;
  position: absolute;
  z-index: 999;
}

.main-container {
  min-height: 100%;
  transition: margin-left 0.28s;
  margin-left: $base-sidebar-width;
  position: relative;
}

.hideSidebar .main-container {
  margin-left: 54px;
}

.mobile .main-container {
  margin-left: 0;
}

.ai-lazy-trigger {
  position: fixed;
  right: 24px;
  bottom: 24px;
  z-index: 2000;
  width: 56px;
  height: 56px;
  border: 0;
  border-radius: 50%;
  color: #fff;
  background: #409eff;
  box-shadow: 0 4px 12px rgba(0, 0, 0, .15);
  cursor: pointer;
}

.fixed-header {
  position: fixed;
  top: 0;
  right: 0;
  z-index: 9;
  width: calc(100% - #{$base-sidebar-width});
  transition: width 0.28s;
}

.hideSidebar .fixed-header {
  width: calc(100% - 54px);
}

.mobile .fixed-header {
  width: 100%;
}
</style>
