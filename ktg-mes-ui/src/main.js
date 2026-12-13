import Vue from 'vue'

import Cookies from 'js-cookie'

import Element from 'element-ui'
import './assets/styles/element-variables.scss'

import '@/assets/styles/index.scss' // global css
import '@/assets/styles/ruoyi.scss' // ruoyi css
import '@/assets/styles/mes-theme.scss' // 红外测温枪MES 主题（最后引入，覆盖默认样式）
import '@/assets/styles/zen.scss' // 日式禅意主题（仅 .zen-page / .zen-login 生效）
import '@/assets/styles/mes-buttons.scss'
import '../public/print-lock.css'

import App from './App'
import store from './store'
import router from './router'
import directive from './directive' // directive
import plugins from './plugins' // plugins
import { download } from '@/utils/request'

import './assets/icons' // icon
import './permission' // permission control
import { getDicts } from "@/api/system/dict/data";
import { getConfigKey } from "@/api/system/config";
import { parseTime, resetForm, addDateRange, selectDictLabel, selectDictLabels, handleTree } from "@/utils/ruoyi";
import { checkPermi } from './utils/permission';
import { formatDate} from './utils/dateUtils';
// 分页组件
import Pagination from "@/components/Pagination";
// 自定义表格工具组件
import RightToolbar from "@/components/RightToolbar"
// 列表页统一查询区
import QueryBar from "@/components/QueryBar"
// COMP-06：列表页通用查询表单与表格容器
import MesSearchForm from "@/components/MesSearchForm"
import MesProTable from "@/components/MesProTable"
// UI-04：富文本 Editor（含 quill）改为使用页按需引入，避免进入首屏 app chunk
// 文件上传组件
import FileUpload from "@/components/FileUpload"
// 图片上传组件
import ImageUpload from "@/components/ImageUpload"
// 图片预览组件
import ImagePreview from "@/components/ImagePreview"
// 字典标签组件
import DictTag from '@/components/DictTag'
// 头部标签组件
import VueMeta from 'vue-meta'
// 字典数据组件
import DictData from '@/components/DictData'
import webSite from '@/config/website'
Vue.prototype.website = webSite
// 可选打印插件按需加载：未配置打印服务时不引入 hiprint，避免自动连接 17521。
if (process.env.VUE_APP_PRINT_TRANSFER_URL) {
  import(/* webpackChunkName: "chunk-hiprint" */ 'vue-plugin-hiprint')
    .then(({ hiPrintPlugin }) => { if (hiPrintPlugin) Vue.use(hiPrintPlugin) })
    .catch(e => console.warn('[print] 打印插件加载失败：' + e.message))
}

// 全局方法挂载
Vue.prototype.getDicts = getDicts
Vue.prototype.getConfigKey = getConfigKey
Vue.prototype.parseTime = parseTime
Vue.prototype.resetForm = resetForm
Vue.prototype.addDateRange = addDateRange
Vue.prototype.selectDictLabel = selectDictLabel
Vue.prototype.selectDictLabels = selectDictLabels
Vue.prototype.download = download
Vue.prototype.handleTree = handleTree
Vue.prototype.checkPermission = checkPermi
Vue.prototype.formatDate = formatDate

// 全局组件挂载
Vue.component('DictTag', DictTag)
Vue.component('Pagination', Pagination)
Vue.component('RightToolbar', RightToolbar)
Vue.component('QueryBar', QueryBar)
Vue.component('MesSearchForm', MesSearchForm)
Vue.component('MesProTable', MesProTable)
Vue.component('FileUpload', FileUpload)
Vue.component('ImageUpload', ImageUpload)
Vue.component('ImagePreview', ImagePreview)

Vue.use(directive)
Vue.use(plugins)
Vue.use(VueMeta)
DictData.install()

/**
 * If you don't want to use mock-server
 * you want to use MockJs for mock api
 * you can execute: mockXHR()
 *
 * Currently MockJs will be used in the production environment,
 * please remove it before going online! ! !
 */

// 拖动选择文字时鼠标可能在遮罩层释放，避免误关闭表单并丢失输入。
Element.Dialog.props.closeOnClickModal.default = false

Vue.use(Element, {
  size: Cookies.get('size') || 'medium' // set element-ui default size
})

Vue.config.productionTip = false

new Vue({
  el: '#app',
  router,
  store,
  render: h => h(App)
})
