<script setup>
import { defineAsyncComponent } from 'vue'
import { useSession } from '../session'

const session = useSession()
const StaffEmployees = defineAsyncComponent(() => import('./StaffEmployees.vue'))
const LegacyUsers = defineAsyncComponent(() => import('./Users.vue'))
</script>
<template>
  <StaffEmployees v-if="Number(session.user?.userId) === 1" />
  <LegacyUsers v-else />
</template>
