<template>
  <el-form
    ref="form"
    :model="model"
    size="small"
    :inline="true"
    :label-width="labelWidth"
    v-show="showSearch"
    @submit.native.prevent
  >
    <slot />
    <el-form-item>
      <slot name="buttons">
        <el-button class="mes-action--query" type="primary" icon="el-icon-search" size="mini" @click="$emit('query')">查询</el-button>
        <el-button icon="el-icon-refresh" size="mini" @click="$emit('reset')">重置</el-button>
      </slot>
    </el-form-item>
  </el-form>
</template>

<script>
/**
 * 列表页统一查询表单（COMP-06）。
 *
 * 用法：
 * <mes-search-form ref="queryForm" :model="queryParams" :show-search="showSearch" @query="handleQuery" @reset="resetQuery">
 *   <el-form-item label="编码" prop="code"><el-input v-model="queryParams.code" /></el-form-item>
 * </mes-search-form>
 *
 * 说明：暴露 resetFields()，可直接配合全局 resetForm('queryForm') 使用。
 */
export default {
  name: 'MesSearchForm',
  props: {
    model: {
      type: Object,
      required: true
    },
    showSearch: {
      type: Boolean,
      default: true
    },
    labelWidth: {
      type: String,
      default: '68px'
    }
  },
  methods: {
    resetFields() {
      if (this.$refs.form) {
        this.$refs.form.resetFields()
      }
    }
  }
}
</script>
