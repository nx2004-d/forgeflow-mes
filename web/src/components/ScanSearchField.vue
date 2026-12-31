<script setup>
import { ref, useId } from 'vue'
import { Camera, FullScreen, Picture, VideoCamera } from '@element-plus/icons-vue'

const props = defineProps({
  label: { type: String, default: '扫码' },
  cameraLabel: { type: String, default: '拍摄二维码' },
  albumLabel: { type: String, default: '二维码图片' },
  enabled: { type: Boolean, default: true },
  disabled: Boolean,
  live: Boolean
})
const emit = defineEmits(['open', 'select', 'live'])
const sheet = ref(null)
const camera = ref(null)
const album = ref(null)
const reasonId = useId()

function open() {
  emit('open')
  sheet.value?.showModal()
}

function dismiss(event) {
  if (event.target === sheet.value) sheet.value.close()
}

function chooseFile(input) {
  sheet.value.close()
  input?.click()
}

function chooseLive() {
  sheet.value.close()
  emit('live')
}

function readFile(event) {
  const { files } = event.target
  const file = files?.[0]
  event.target.value = ''
  if (file && !props.disabled) emit('select', file)
}
</script>

<template>
  <div class="scan-search-field" :class="{ 'has-scan': enabled }">
    <slot />
    <template v-if="enabled">
      <button class="scan-search-trigger" type="button" :aria-label="label" :title="label"
        aria-haspopup="dialog" :aria-describedby="disabled ? reasonId : undefined" :disabled="disabled" @click="open">
        <FullScreen aria-hidden="true" />
      </button>
      <small v-if="disabled" :id="reasonId" class="action-reason scan-search-description">正在处理，请稍候再扫码。</small>
    </template>
    <Teleport v-if="enabled" to="body">
      <input ref="camera" type="file" accept="image/*" capture="environment" :aria-label="cameraLabel" hidden @change="readFile">
      <input ref="album" type="file" accept="image/*" :aria-label="albumLabel" hidden @change="readFile">
      <dialog ref="sheet" class="scan-source-sheet" aria-label="扫码方式" @click="dismiss">
        <section class="scan-source-options">
          <h2>扫码方式</h2>
          <small v-if="disabled" class="action-reason" role="status">正在处理，请稍候再扫码。</small>
          <div class="scan-source-actions">
            <button type="button" :disabled="disabled" @click="chooseFile(camera)">
              <Camera aria-hidden="true" />拍照
            </button>
            <button type="button" :disabled="disabled" @click="chooseFile(album)">
              <Picture aria-hidden="true" />从相册选择
            </button>
            <button v-if="live" type="button" :disabled="disabled" @click="chooseLive">
              <VideoCamera aria-hidden="true" />实时扫码
            </button>
          </div>
          <button class="scan-source-cancel" type="button" @click="sheet.close()">取消</button>
        </section>
      </dialog>
    </Teleport>
  </div>
</template>

<style scoped>
.scan-search-field { position:relative; min-width:0; --scan-search-target:44px; }
.scan-search-description { position:absolute; width:1px; height:1px; overflow:hidden; clip-path:inset(50%); }
.scan-search-field.has-scan :deep(input:not([type=file])) {
  padding-inline-end:calc(var(--scan-search-target) + var(--scan-search-extra-space,0px) + 4px);
}
.scan-search-field button.scan-search-trigger {
  position:absolute; inset:0 1px 0 auto; margin:auto 0; display:grid; place-items:center;
  width:var(--scan-search-target); min-width:0; height:min(var(--scan-search-target),100%);
  min-height:0; padding:0; border:0; border-radius:8px; color:#165943;
  background:transparent; cursor:pointer;
}
.scan-search-trigger svg,.scan-source-sheet svg { width:21px; height:21px; }
.scan-search-field button.scan-search-trigger:active,.scan-source-sheet button:active { background:#e5efe9; }
.scan-search-field button.scan-search-trigger:disabled,.scan-source-sheet button:disabled { opacity:.45; cursor:default; }
.scan-search-field button.scan-search-trigger:focus-visible,.scan-source-sheet button:focus-visible {
  outline:2px solid #23785e; outline-offset:-3px;
}
.scan-source-sheet {
  position:fixed; inset:auto 0 0; box-sizing:border-box; width:min(100% - 20px,400px);
  max-width:none; max-height:calc(100dvh - 16px); margin:0 auto 12px; padding:0;
  border:0; border-radius:20px; background:#f2f5f3; color:#173c32;
  overscroll-behavior:contain;
}
.scan-source-sheet::backdrop { background:rgba(15,29,24,.48); }
.scan-source-options { padding:14px 12px max(12px,env(safe-area-inset-bottom)); }
.scan-source-options h2 { margin:0 0 10px; color:#48665a; font-size:14px; text-align:center; }
.scan-source-actions { overflow:hidden; border-radius:13px; background:white; }
.scan-source-sheet button {
  display:flex; align-items:center; justify-content:center; gap:10px; width:100%; min-height:50px;
  padding:8px 12px; border:0; color:inherit; background:white; font:inherit; font-weight:550; cursor:pointer;
}
.scan-source-actions button + button { border-top:1px solid #e7ede9; }
.scan-source-sheet svg { flex:none; color:#176c51; }
.scan-source-sheet .scan-source-cancel { margin-top:8px; border-radius:13px; }
@media(max-width:700px) {
  .scan-source-sheet { width:100%; margin-bottom:0; border-radius:20px 20px 0 0; }
}
</style>
