import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import './style.css'
import './styles/order-interactions.css'
import './styles/brand.css'
import './styles/orders-theme.css'
import './styles/floor-theme.css'
import App from './App.vue'
import { makeRouter } from './router'
const pinia=createPinia()
createApp(App).use(pinia).use(makeRouter(pinia)).use(ElementPlus,{locale:zhCn}).mount('#app')
