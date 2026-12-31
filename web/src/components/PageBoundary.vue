<script setup>
import { computed } from 'vue'

const props = defineProps({ page:Number, size:Number, total:Number, loading:Boolean, failed:Boolean })
const pages = computed(() => Math.ceil(props.total / props.size))
</script>

<template>
  <small v-if="page <= 1 || page >= pages" class="action-reason page-boundary" role="status">
    {{ loading ? '正在读取列表，请等加载完成再翻页。'
      : failed && !total ? '列表读取失败，请刷新页面后重试。'
      : !total ? '暂无记录，无法翻页。请刷新列表或调整查询条件。'
      : pages === 1 ? '只有一页，全部记录已在本页显示。'
        : page <= 1 ? '已是第一页，请点右箭头查看下一页。' : '已是最后一页，请点左箭头查看上一页。' }}
  </small>
</template>
