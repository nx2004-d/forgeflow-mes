import { mkdir, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { createHash } from 'node:crypto'
import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import QRCode from 'qrcode'

// 独立入口。静态文件可直接离线打开，不加载 MES 配置、路由或登录状态。
const serial = process.argv[2] ?? '490001'
if (!/^\d{6}$/.test(serial)) throw Error('请输入六位试用流水号')
const path = name => fileURLToPath(new URL(name, import.meta.url))
const bundle = await build({
  root:path('.'), configFile:false, envFile:false, publicDir:false, plugins:[vue()],
  define:{ 'process.env.NODE_ENV':'"production"' },
  build:{
    write:false, target:'es2020', cssCodeSplit:false,
    lib:{ entry:path('main.js'), name:'PlatingTrial', formats:['iife'] },
    rollupOptions:{ output:{ inlineDynamicImports:true } }
  }
})
const output = (Array.isArray(bundle) ? bundle[0] : bundle).output
const js = output.find(asset => asset.type === 'chunk').code.replace(/<\/script/gi, '<\\/script')
const css = output.find(asset => asset.fileName.endsWith('.css')).source
const fingerprint = text => "'sha256-" + createHash('sha256').update(text).digest('base64') + "'"
const policy = [
  "default-src 'none'", "base-uri 'none'", "form-action 'none'", "connect-src 'none'",
  "img-src data: blob:", 'style-src ' + fingerprint(css), 'script-src ' + fingerprint(js)
].join('; ')
const sampleCode = await QRCode.toDataURL(serial, { width:420, margin:4, errorCorrectionLevel:'M' })
const html = [
  '<!doctype html><html lang="zh-CN"><head><meta charset="UTF-8">',
  '<meta http-equiv="Content-Security-Policy" content="' + policy + '">',
  '<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">',
  '<meta name="theme-color" content="#064f46">',
  '<title>电镀收发 · FORGEFLOW 试用版</title><link rel="icon" href="data:,">',
  '<style>' + css + '</style></head>',
  '<body><div id="app" data-serial="' + serial + '" data-code="' + sampleCode + '"></div><script>' + js + '</script></body></html>'
].join('\n')
await mkdir(path('dist'), { recursive:true })
await writeFile(path('dist/index.html'), html)
console.log('试用页已生成 trials/plating/dist/index.html')
