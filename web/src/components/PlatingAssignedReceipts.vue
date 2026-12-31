<script setup>
import {useSession} from '../session'
import PlatingReceipts from './PlatingReceipts.vue'
const session=useSession()
const emit=defineEmits(['changed'])
</script>
<template>
  <PlatingReceipts v-if="session.can('badge:flow:receive')" assigned @received="emit('changed')"/>
</template>
