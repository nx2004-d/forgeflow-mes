<script setup>
import { useMobile } from '../use-mobile'
import { useSession } from '../session'
import OrderArtworkCell from './OrderArtworkCell.vue'

defineProps({ orderId:Number, serialNo:[Number,String], galleryKey:[Number,String], galleryLabel:String, orders:Array })
const emit=defineEmits(['gallery-open','order-change','gallery-close'])
const mobile=useMobile()
const session=useSession()
</script>

<template>
  <OrderArtworkCell v-if="mobile && orderId && session.can('mes:order:artwork:read') &&
      session.can('mes:pro:workorder:list','mes:pro:workorder:query','badge:progress:board')"
    :key="galleryKey??orderId" :order-id="orderId" :serial-no="serialNo" :gallery-key="galleryKey" :gallery-label="galleryLabel" :orders="orders" compact discover @gallery-open="emit('gallery-open')" @order-change="emit('order-change',$event)" @gallery-close="emit('gallery-close',$event)" />
</template>
