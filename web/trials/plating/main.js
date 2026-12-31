import { createApp } from 'vue'
import Trial from './Trial.vue'
import './trial.css'

const app = document.getElementById('app')
createApp(Trial, { serial:app.dataset.serial, sampleCode:app.dataset.code }).mount(app)
