<script setup>
import { computed } from 'vue'
import { useSession } from '../session'
import LegacyRoles from './LegacyRoles.vue'
import RolePermissions from './RolePermissions.vue'
const session = useSession()
const administrator = computed(() => String(session.user?.userId) === '1' && session.can('system:role:list'))
</script>
<template><RolePermissions v-if="administrator" /><LegacyRoles v-else /></template>
