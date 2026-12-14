import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import fs from 'node:fs'
import path from 'path'
import { createSvgIconsPlugin } from 'vite-plugin-svg-icons'
import viteCompression from 'vite-plugin-compression'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

// 按需引入的组件样式在模板里才出现，Vite 首次访问时才发现，会触发依赖重优化并白屏一次。
// 启动时把全部组件样式登记进预构建，避免开发环境反复 reload。
const elementPlusStyleEntries = (() => {
  const componentDir = path.resolve(__dirname, 'node_modules/element-plus/es/components')
  if (!fs.existsSync(componentDir)) return []
  return fs.readdirSync(componentDir)
    .filter((name) => fs.existsSync(path.join(componentDir, name, 'style', 'css.mjs')))
    .map((name) => `element-plus/es/components/${name}/style/css`)
})()

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd())

  return {
    plugins: [
      vue(),
      Components({
        dirs: [],
        resolvers: [ElementPlusResolver()],
        dts: false,
      }),
      createSvgIconsPlugin({
        iconDirs: [path.resolve(process.cwd(), 'src/assets/icons')],
        symbolId: 'icon-[dir]-[name]',
      }),
      (viteCompression as any)({
        verbose: false,
        disable: mode === 'development',
        threshold: 10240,
        algorithm: 'gzip',
        ext: '.gz',
      }),
    ],
    resolve: {
      alias: {
        '@': path.resolve(__dirname, 'src'),
        '~': path.resolve(__dirname, 'src'),
      },
    },
    define: {
      'process.env.VUE_APP_BASE_API': JSON.stringify(env.VITE_APP_BASE_API),
    },
    optimizeDeps: {
      include: elementPlusStyleEntries,
    },
    server: {
      host: '0.0.0.0',
      port: 88,
      proxy: {
        '/api': {
          target: env.VITE_APP_BASE_API || 'http://localhost:8088',
          changeOrigin: true,
        },
      },
    },
    css: {
      preprocessorOptions: {
        scss: {},
      },
    },

  }
})
