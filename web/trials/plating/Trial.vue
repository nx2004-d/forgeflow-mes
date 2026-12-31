<script setup>
import { ref, computed, nextTick, reactive } from 'vue'
import {
  Search, Close, FullScreen, RefreshLeft, Camera, Picture, ArrowRight, Check, ZoomIn,
  SuccessFilled, Warning, Clock, ArrowDown, Tickets, Van, Box, Plus
} from '@element-plus/icons-vue'
import { readQrPayload } from '../../src/mould-intake.js'
import { validCount } from '../../src/plating-mobile.js'
import { commit, findLots, problem, restore, sampleLots, snapshot } from './model.js'
import artwork from './summit.svg?inline'

const props = defineProps({ serial:String, sampleCode:String })
const lots = sampleLots(props.serial)
const log = ref([]), lot = ref(lots[0]), saved = ref(''), damaged = ref(false)
const key = 'forgeflow-plating-demo-v1-' + props.serial
try {
  const text = sessionStorage.getItem(key)
  try { log.value = restore(lots, text) }
  catch { damaged.value = true }
} catch { saved.value = '浏览器不支持保存，刷新后将重新开始。' }

const state = computed(() => snapshot(lot.value, log.value))
const suppliers = ['云川电镀', '锦禾电镀']
const form = reactive({ mode:'all', supplier:'', qty:'', reason:'' })
const custom = ref(false), receipt = ref(null), version = ref(log.value.length)
const query = ref(''), searchError = ref(''), loading = ref(false), searchBox = ref(null)
const busy = computed(() => !!query.value.trim() || !!searchError.value || loading.value)
const sheet = ref(''), dialog = ref(null), camera = ref(null), album = ref(null)
const cause = ref(''), comment = ref(''), issue = ref('')
const options = computed(() => {
  const modes = [{ id:'all', name:'全部外发' }]
  if (state.value.remaining > 1) modes.push({ id:'partial', name:'部分外发' })
  if (!state.value.accepted) modes.push({ id:'receive', name:'仅接收' })
  return modes
})
const draft = computed(() => ({ ...form, supplier:state.value.supplier || form.supplier }))
const warning = computed(() => problem(lot.value, state.value, draft.value))
const partial = computed(() => form.mode === 'partial')
const receiveOnly = computed(() => form.mode === 'receive')
const count = computed(() => partial.value
  ? validCount(form.qty, state.value.remaining - 1) ? Number(form.qty) : 0
  : state.value.remaining)
const label = computed(() => {
  if (receiveOnly.value) return '确认接收 ' + lot.value.qty + ' 件'
  const action = state.value.accepted ? '确认外发' : '确认接收并外发'
  return action + (count.value ? ' ' + count.value + ' 件' : '')
})
const status = data => data.hold ? '已暂扣' : !data.remaining ? '待回货' : data.accepted ? '待外发' : '待接收'
const title = entry => entry.reason ? '已暂扣' : entry.accepted && entry.sent ? '已接收并外发' : entry.sent ? '已外发' : '已接收'
const localTime = time => new Date(time).toLocaleTimeString('zh-CN', {hour12:false, hour:'2-digit',minute:'2-digit',second:'2-digit'})
const details = entry => [
  entry.accepted ? '接收 ' + entry.accepted + ' 件' : '',
  entry.sent ? '外发 ' + entry.sent + ' 件到' + entry.supplier : '',
  entry.reason ? '暂扣 · ' + entry.reason : ''
].filter(Boolean).join('，')

function open(name) {
  sheet.value = name
  if (name === 'hold') { cause.value = ''; comment.value = '' }
  nextTick(() => { if (!dialog.value.open) dialog.value.showModal() })
}
function close() {
  dialog.value.close()
  sheet.value = ''
}
function start(item) {
  close()
  lot.value = item
  receipt.value = null
  custom.value = false
  Object.assign(form, {mode:'all',supplier:'',qty:'',reason:''})
  version.value = log.value.length
  query.value = searchError.value = issue.value = ''
  window.scrollTo(0, 0)
}
function search(text) {
  const matches = findLots(lots, text)
  if (!matches.length) {
    searchError.value = '未找到试用批次，请核对流水号或选择下方试用单。'
  } else if (matches.length > 1) {
    query.value = matches[0].serial
    open('batches')
  } else {
    start(matches[0])
    searchBox.value.blur()
  }
}
async function scan(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  close()
  loading.value = true
  query.value = searchError.value = ''
  try {
    if (!/^image\/(png|jpe?g|webp|bmp|heic|heif)$/i.test(file.type) || file.size > 16 * 1024 * 1024)
      throw Error()
    const text = await readQrPayload(file)
    if (!text) throw Error()
    search(text)
  } catch { searchError.value = '未识别到工单码，请重新拍摄清晰的二维码或输入流水号。' }
  finally { loading.value = false }
}
function save(next) {
  log.value = next
  try { sessionStorage.setItem(key, JSON.stringify(next)) }
  catch { saved.value = '试用记录暂时无法保存，刷新后可能丢失。' }
}
function reset() {
  save([])
  damaged.value = false
  start(lots[0])
}
function submit(hold = false) {
  if (busy.value || damaged.value || receipt.value || (hold ? sheet.value !== 'hold' : sheet.value !== '')) return
  const reason = cause.value === '其他' ? comment.value.trim() : cause.value
  try {
    const next = commit(lot.value, log.value, hold ? {mode:'hold',reason} : draft.value, version.value)
    save(next)
    receipt.value = next.at(-1)
    issue.value = ''
    close()
    nextTick(() => document.getElementById('result')?.focus({preventScroll:true}))
  } catch (error) { issue.value = error.message }
}
function chooseSupplier(name) {
  custom.value = name === ''
  form.supplier = name
  if (custom.value) nextTick(() => document.getElementById('other')?.focus())
}
</script>

<template>
  <header>
    <div class="top">
      <div class="brand" aria-label="FORGEFLOW">
        <svg viewBox="0 0 30 30" fill="none" aria-hidden="true">
          <path d="m2 8 13-6 13 6-13 6z" fill="#a7e9c6"/>
          <path d="m2 14 13 6 13-6M2 20l13 6 13-6" stroke="currentColor" stroke-width="3.5" stroke-linejoin="round"/>
        </svg>FORGEFLOW
      </div>
      <h1>电镀收发</h1><span class="trial">试用版</span>
      <button class="reset" @click="open('reset')" :disabled="loading"><RefreshLeft/>重置</button>
    </div>
  </header>

  <main>
    <div class="bar">
      <div class="find">
        <button class="small" aria-label="查找" @click="query.trim()?search(query):searchBox.focus()" :disabled="loading"><Search/></button>
        <input ref="searchBox" v-model="query" type="text" inputmode="search" enterkeyhint="search" aria-label="流水号或批次号"
          maxlength="120" placeholder="输入流水号或批次号" :disabled="loading" @input="searchError=''"
          @keydown.enter.prevent="!$event.isComposing && query.trim() && search(query)">
        <button v-if="query || searchError" class="small" aria-label="清空搜索" @click="query=searchError=''"><Close/></button>
        <button v-else class="samples" @click="open('samples')" :disabled="loading">试用单<ArrowDown/></button>
      </div>
      <button class="scan" :disabled="loading" @click="open('scan')"><FullScreen/>扫码</button>
    </div>
    <input hidden ref="camera" type="file" accept="image/*" capture="environment" aria-label="拍摄二维码" @change="scan">
    <input hidden ref="album" type="file" accept="image/*" aria-label="从相册选码" @change="scan">

    <section v-if="damaged" class="notice panel">
      <h2>试用记录无法读取</h2><p>请重置试用后再操作。</p>
      <button class="primary" @click="open('reset')">重置试用</button>
    </section>
    <section v-else-if="busy" class="notice panel">
      <h2 v-if="loading" role="status">正在识别二维码…</h2>
      <template v-else>
        <p v-if="searchError" class="error" role="alert">{{searchError}}</p>
        <button v-else class="primary" @click="search(query)">查找 {{query.trim()}}</button>
        <button class="pick-row" v-for="item in [lots[0],lots[1]]" :key="item.serial" @click="search(item.serial)">
          <strong>{{item.serial}}</strong>{{item.color}} · {{item === lots[0] ? '单批' : '两批'}}<ArrowRight/>
        </button>
        <button class="quiet" @click="query=searchError=''">返回当前试用单</button>
      </template>
    </section>

    <div v-else class="station">
      <section class="order panel" aria-label="核对订单">
        <div class="hero">
          <button class="picture" aria-label="放大模拟图稿" @click="open('art')">
            <img :src="artwork" :class="{silver:lot.color==='银色'}" alt="山湖徽章模拟图稿">
            <span><ZoomIn/></span>
          </button>
          <div class="summary">
            <div class="heading">
              <h2>{{lot.serial}}</h2>
              <span class="state" :class="{hold:state.hold}">{{status(state)}}</span>
            </div>
            <div class="spec">
              <div><small>电镀颜色</small><b><i :class="{silver:lot.color==='银色'}"></i>{{lot.color}}</b></div>
              <div><small>本批数量</small><b>{{lot.qty}}<em>件</em></b></div>
            </div>
          </div>
        </div>
        <div class="source">
          <span><SuccessFilled/>冲压品检通过</span>
          <button @click="open('history')" aria-label="查看批次记录">第 {{lot.number}} 批 · 已关联<ArrowRight/></button>
        </div>
        <div v-if="state.accepted" class="totals">
          <span>已接收 <b>{{state.accepted}}</b></span>
          <span>已外发 <b>{{state.sent}}</b></span>
          <span>待外发 <b>{{state.remaining}}</b></span>
        </div>
      </section>

      <section v-if="receipt || state.hold || !state.remaining" id="result" class="outcome panel" tabindex="-1" role="status">
        <div class="result-icon" :class="{held:state.hold}"><Warning v-if="state.hold"/><Check v-else/></div>
        <h2>{{state.hold ? '本批已暂扣' : receipt ? title(receipt) : '本批已全部外发'}}</h2>
        <template v-if="state.hold">
          <p>原因 · {{state.hold}}</p>
          <p>等待电镀主管核对，本批未接收、未外发。</p>
        </template>
        <template v-else>
          <p>{{details(receipt || state.records.at(-1))}}</p>
          <p v-if="state.remaining">还有 {{state.remaining}} 件待外发，无需再次接收。</p>
          <p v-else>本批 {{lot.qty}} 件已全部发出，等待回货。</p>
        </template>
        <button v-if="state.remaining && !state.hold" class="primary" @click="start(lot)">继续外发 {{state.remaining}} 件</button>
        <button v-else class="primary" @click="open('reset')"><RefreshLeft/>再试一次</button>
        <button class="quiet" @click="open('history')"><Clock/>查看批次记录</button>
      </section>

      <section v-else class="work panel" aria-label="接收与外发">
        <div class="line">
          <h2>{{state.accepted ? '继续外发' : '本次操作'}}</h2>
          <button v-if="!state.accepted" class="exception" @click="open('hold')"><Warning/>实物不符</button>
          <span v-else class="locked">已接收整批</span>
        </div>
        <div class="modes" role="group" aria-label="操作方式">
          <button v-for="opt in options" :key="opt.id" :aria-pressed="form.mode===opt.id"
            @click="form.mode=opt.id;issue=''">{{opt.name}}</button>
        </div>

        <div v-if="partial" class="amount">
          <label for="qty">本次外发</label>
          <input id="qty" type="text" inputmode="numeric" v-model="form.qty" placeholder="输入件数" maxlength="6" autocomplete="off">
          <span>件</span>
          <small v-if="count">余 {{state.remaining-count}} 件</small>
        </div>
        <template v-if="!receiveOnly">
          <h3>电镀厂</h3>
          <p class="fixed" v-if="state.supplier">{{state.supplier}}<small>沿用首次外发</small></p>
          <template v-else>
            <div class="suppliers" role="group" aria-label="选择电镀厂">
              <button v-for="name in suppliers" :key="name" :aria-pressed="!custom && form.supplier===name"
                @click="chooseSupplier(name)">{{name}}<Check v-if="!custom && form.supplier===name"/></button>
              <button :aria-pressed="custom" @click="chooseSupplier('')"><Plus/>其他</button>
            </div>
            <input id="other" v-if="custom" v-model="form.supplier" type="text" maxlength="32"
              aria-label="其他电镀厂" placeholder="输入模拟电镀厂名称" autocomplete="off">
          </template>
        </template>
        <div class="preview">
          <div v-if="!state.accepted"><Box/>整批接收 <b>{{lot.qty}} 件</b></div>
          <div v-if="!receiveOnly"><Van/>本次外发 <b>{{count || '—'}} 件</b></div>
          <div v-else>稍后再发 <b>{{lot.qty}} 件</b></div>
        </div>
        <p v-if="issue || warning" class="error" role="status">{{issue || warning}}</p>
        <p v-else class="tip">{{state.accepted ? '请核对电镀厂和本次外发件数。' : '图案、颜色和实物件数相符后再确认。'}}</p>
        <button class="primary" :disabled="!!warning" @click="submit()"><Check/>{{label}}</button>
      </section>
    </div>
    <footer>
      <span>模拟数据，仅在此页面试用</span>
      <button @click="open('samples')" :disabled="loading"><Tickets/>切换试用单</button>
    </footer>
    <p v-if="saved" class="error" role="alert">{{saved}}</p>
  </main>

  <dialog ref="dialog" aria-labelledby="sheet-title" @cancel.prevent="close" @click.self="close">
    <section class="sheet">
      <div class="line">
        <h2 id="sheet-title">{{({scan:'识别工单码',samples:'切换试用单',batches:'请选择实物批次',hold:'实物不符',history:'批次记录',art:'模拟图稿',reset:'重置试用记录？'})[sheet]}}</h2>
        <button class="small" aria-label="关闭" @click="close"><Close/></button>
      </div>
      <template v-if="sheet==='scan'">
        <p>扫描工单上的二维码，图片只在本机识别。</p>
        <button class="primary" @click="camera.click()"><Camera/>拍摄二维码</button>
        <button class="outline" @click="album.click()"><Picture/>从相册选择</button>
        <div class="qr"><img :src="sampleCode" alt="模拟工单二维码"><p>试用单 {{serial}}<br>长按保存或截屏后，可从相册识别。</p></div>
      </template>
      <template v-else-if="sheet==='samples'">
        <button class="pick-row" @click="start(lots[0])"><strong>{{serial}}</strong>金色 · 40 件<ArrowRight/></button>
        <button class="pick-row" @click="search(lots[1].serial)"><strong>{{lots[1].serial}}</strong>银色 · 两批到货<ArrowRight/></button>
      </template>
      <template v-else-if="sheet==='batches'">
        <p>流水号 {{lots[1].serial}} 有两批货，请按实物选一批。</p>
        <button v-for="item in lots.slice(1)" :key="item.source" class="pick-row" @click="start(item)">
          <strong>第 {{item.number}} 批 · {{item.qty}} 件</strong>
          {{status(snapshot(item,log))}}<ArrowRight/>
        </button>
      </template>
      <template v-else-if="sheet==='hold'">
        <p>请选择不符原因。暂扣后，这批货将等待主管核对。</p>
        <div class="reasons">
          <button v-for="name in ['件数不对','颜色不对','图案不对','其他']" :key="name"
            :aria-pressed="cause===name" @click="cause=name">{{name}}</button>
        </div>
        <textarea v-if="cause==='其他'" maxlength="100" v-model="comment" rows="3" aria-label="暂扣原因" placeholder="填写不符情况"></textarea>
        <p v-if="!cause || (cause==='其他' && !comment.trim())" class="error">{{cause?'请填写暂扣原因。':'请先选择不符原因。'}}</p>
        <button class="primary caution" :disabled="!cause || (cause==='其他' && !comment.trim())" @click="submit(true)">确认暂扣 {{lot.qty}} 件</button>
      </template>
      <template v-else-if="sheet==='history'">
        <p>{{lot.serial}} · 第 {{lot.number}} 批 · {{lot.color}} · {{lot.qty}} 件</p>
        <p>已关联冲压品检批次 {{lot.source}}</p>
        <ol>
          <li v-for="(entry,n) in state.records" :key="n"><time>{{localTime(entry.time)}}</time>{{details(entry)}}</li>
          <li v-if="!state.records.length">待电镀接收，尚无操作记录。</li>
        </ol>
        <p>记录仅保存在当前标签页，重置后可重新试用。</p>
      </template>
      <template v-else-if="sheet==='art'">
        <img class="big-art" :class="{silver:lot.color==='银色'}" :src="artwork" alt="山湖徽章放大图">
        <p>{{lot.serial}} · {{lot.color}} · {{lot.qty}} 件，图案仅作试用示意。</p>
      </template>
      <template v-else-if="sheet==='reset'">
        <p>清空当前标签页的全部试用记录，回到 {{serial}} 待接收。正式订单不受影响。</p>
        <button class="primary" @click="reset">确认重置</button>
        <button class="quiet" @click="close">取消</button>
      </template>
    </section>
  </dialog>
</template>
