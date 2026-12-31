<script setup>
import { ref } from 'vue'
import RouteEditor from './RouteEditor.vue'
import { coreNames, templateExtras } from '../route-model'

const props = defineProps({config:Object})
const emit = defineEmits(['submit'])
const editor = ref(null), draft = ref(null), error = ref(''), preset = ref('')
function edit(item, copy = false) {
  const source = item || { name:'', craft:'烤漆', method:'压模', print:false, enabled:false }
  error.value = ''
  draft.value = {...source, extras:templateExtras(source,false)}
  if (copy) {
    delete draft.value.id
    delete draft.value.version
    draft.value.enabled = false
    draft.value.name = source.name + ' 副本'
  }
}
function save(item) {
  try {
    const body = item ? {...item, enabled:!item.enabled} : editor.value.value()
    body.name = body.name.trim()
    if (!body.name) throw Error('请填写模板名称。')
    if (body.enabled && props.config.templates.some(t => t.id !== body.id && t.enabled &&
      t.craft === body.craft && t.method === body.method && t.print === body.print)) {
      throw Error('同一组合只能启用一份模板，请先停用原模板。')
    }
    emit('submit','templates', body)
  } catch(e) { error.value = e.message }
}
function addPreset() {
  const name = preset.value.trim()
  if (!name || coreNames.includes(name) || props.config.presets.includes(name)) {
    error.value = '请填写新的自定义工序名称。'
    return
  }
  emit('submit','presets',{name})
}
</script>

<template>
<article class="rt-panel">
  <form v-if="draft" @submit.prevent="save()">
    <label>模板名称<input v-model="draft.name" maxlength="80" required></label>
    <RouteEditor ref="editor" v-model="draft" :config="config" template/>
    <label v-if="draft.id"><input type="checkbox" v-model="draft.enabled">启用此模板</label>
    <p v-else>新模板先保存为停用。核对后再启用。</p>
    <div class="rt-buttons"><button class="primary">保存模板</button><button type="button" @click="draft=null; error=''">取消</button></div>
  </form>
  <template v-else>
    <div class="rt-line"><h2>路线模板</h2><button type="button" class="primary" @click="edit()">新增模板</button></div>
    <p>修改只影响后续匹配的订单。每个工艺、制胚方式和印刷组合只启用一份。</p>
    <div v-for="item in config.templates" :key="item.id" class="rt-line rt-record">
      <div><strong>{{ item.name }}</strong> · {{ item.enabled?'已启用':'停用' }}
        <p>{{ item.craft }} · {{ item.method }} · {{ item.print?'印刷':'无印刷' }} · 版本 {{ item.version }}</p>
      </div>
      <div class="rt-buttons">
        <button type="button" @click="edit(item,true)">复制</button>
        <button type="button" @click="edit(item)">编辑</button>
        <button type="button" @click="save(item)">{{ item.enabled?'停用':'启用' }}</button>
      </div>
    </div>
    <h3>常用工序</h3>
    <p>{{ config.presets.join('、') || '暂未添加' }}</p>
    <form class="rt-search" @submit.prevent="addPreset">
      <input v-model="preset" aria-label="常用工序名称" placeholder="填写常用工序名称" maxlength="40" required>
      <button>添加常用工序</button>
    </form>
  </template>
  <p v-if="error" role="alert" class="rt-note">{{ error }}</p>
</article>
</template>
