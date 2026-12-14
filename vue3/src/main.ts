import { createApp } from 'vue'
import { ElLoading } from 'element-plus'
import 'virtual:svg-icons-register'

// Element Plus 组件样式由 unplugin-vue-components 按需注入；
// 服务式组件和指令不经过模板解析，这里显式引入所需样式。
import 'element-plus/theme-chalk/base.css'
import 'element-plus/theme-chalk/el-overlay.css'
import 'element-plus/theme-chalk/el-popper.css'
import 'element-plus/theme-chalk/el-scrollbar.css'
import 'element-plus/theme-chalk/el-loading.css'
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
import 'element-plus/theme-chalk/el-notification.css'

import '@/styles/index.scss'
import App from './App.vue'
import router from './router'
import { setupStore } from './store'
import './permission'
import { setupPermissionDirective } from '@/directive/hasPermi'
import { setupRoleDirective } from '@/directive/hasRole'
import DictTag from '@/components/DictTag/index.vue'

const app = createApp(App)

setupStore(app)
setupPermissionDirective(app)
setupRoleDirective(app)
app.component('DictTag', DictTag)
app.use(ElLoading)
app.use(router)
app.mount('#app')
