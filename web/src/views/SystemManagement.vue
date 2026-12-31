<script setup>
import { computed } from 'vue'
import { User, CircleCheck, Lock, Operation, Collection, ArrowRight } from '@element-plus/icons-vue'
import { useSession } from '../session'
import { navigation } from '../router'

const session = useSession()
const entries = [
  { name:'users', title:'部门与员工', description:'新增员工、分配岗位、调整个人权限；维护部门资料。', icon:User },
  { name:'staff-positions', title:'岗位默认权限', description:'设置新员工自动获得的权限和可操作工序。', icon:CircleCheck },
  { name:'roles', title:'角色权限', description:'编辑共享角色的业务操作权限与完整权限树。', icon:Lock },
  { name:'departments', title:'生产工序', description:'维护工序名称、顺序、启停状态及关联部门。', icon:Operation },
  { name:'order-dict', title:'开单词典', description:'维护客户、材料、工艺等开单词条及下拉选项。', icon:Collection }
]
const visibleEntries = computed(() => {
  const allowed = new Set(navigation(session).map(route => route.name))
  return entries.filter(entry => allowed.has(entry.name))
})
</script>
<template>
  <div class="management-page system-management">
    <Teleport defer to="#management-header"><div class="management-heading"><h1>系统管理</h1></div></Teleport>
    <p class="management-intro">选择需要维护的内容，直接进入对应设置。</p>
    <div class="system-entry-grid">
      <router-link v-for="item in visibleEntries" :key="item.name" :to="{name:item.name}" class="system-entry">
        <span class="system-entry-icon"><component :is="item.icon" /></span>
        <span class="system-entry-copy"><strong>{{item.title}}</strong><span>{{item.description}}</span></span>
        <ArrowRight class="system-entry-arrow" />
      </router-link>
    </div>
  </div>
</template>
<style scoped>
.system-entry-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px;max-width:1120px}
.system-entry{display:flex;align-items:center;gap:16px;min-height:126px;padding:20px;border:1px solid #dce5dd;border-radius:10px;background:#fff;text-decoration:none;color:#063c31}
.system-entry:hover{border-color:#8eb9a5;background:#f7faf7}
.system-entry:focus-visible{outline:2px solid #006047;outline-offset:2px}
.system-entry-icon{width:53px;height:53px;border-radius:10px;background:#e7f2e9;color:#005f48;display:grid;place-items:center;flex:none}
.system-entry-icon svg{width:26px;height:26px}
.system-entry-copy{display:grid;gap:5px;min-width:0}
.system-entry-copy strong{font-size:19px;line-height:1.4}
.system-entry-copy>span{font-size:13px;line-height:1.6;color:#65786e}
.system-entry-arrow{width:17px;height:17px;flex:none;margin-left:auto;color:#005f48}
@media(max-width:900px){.system-entry-grid{grid-template-columns:1fr;gap:10px}.system-entry{min-height:86px;gap:11px;padding:13px 12px}.system-entry-icon{width:43px;height:43px}.system-entry-copy strong{font-size:16px}.system-entry-copy>span{font-size:12px}}
</style>
