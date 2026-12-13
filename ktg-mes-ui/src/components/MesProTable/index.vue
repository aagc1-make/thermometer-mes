<template>
  <div class="mes-pro-table">
    <el-table
      ref="table"
      v-loading="loading"
      :data="data"
      v-bind="$attrs"
      v-on="$listeners"
    >
      <slot />
    </el-table>
    <pagination
      v-show="total > 0"
      :total="total"
      :page.sync="currentPage"
      :limit.sync="currentLimit"
      @pagination="$emit('pagination')"
    />
  </div>
</template>

<script>
import Pagination from '@/components/Pagination'

/**
 * 列表页表格 + 分页通用容器（COMP-06）。
 *
 * 用法：
 * <mes-pro-table :data="list" :loading="loading" :total="total"
 *   :page.sync="queryParams.pageNum" :limit.sync="queryParams.pageSize"
 *   @selection-change="handleSelectionChange" @pagination="getList">
 *   <el-table-column ... />
 * </mes-pro-table>
 *
 * el-table 的其余属性/事件（border、stripe、row-key、sort-change 等）自动透传。
 */
export default {
  name: 'MesProTable',
  components: { Pagination },
  inheritAttrs: false,
  props: {
    data: {
      type: Array,
      default: () => []
    },
    loading: {
      type: Boolean,
      default: false
    },
    total: {
      type: Number,
      default: 0
    },
    page: {
      type: Number,
      default: 1
    },
    limit: {
      type: Number,
      default: 10
    }
  },
  computed: {
    currentPage: {
      get() {
        return this.page
      },
      set(val) {
        this.$emit('update:page', val)
      }
    },
    currentLimit: {
      get() {
        return this.limit
      },
      set(val) {
        this.$emit('update:limit', val)
      }
    }
  },
  methods: {
    clearSelection() {
      if (this.$refs.table) {
        this.$refs.table.clearSelection()
      }
    },
    toggleRowSelection(row, selected) {
      if (this.$refs.table) {
        this.$refs.table.toggleRowSelection(row, selected)
      }
    }
  }
}
</script>
