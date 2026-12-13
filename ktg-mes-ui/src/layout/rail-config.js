/**
 * 左栏「总」导航配置（严格对标需求书 §2.3–2.9）
 *
 * 8 个域 = 首页 + 7 个需求域；每个域下按 path 前缀把现有菜单重组成「母目录」。
 * 说明：只做前端展示分组，不改 sys_menu 数据、不改权限标识，
 *      删掉本文件即可回到原始的平铺菜单。
 *
 * 字段：
 *   key      唯一标识（用于选中态）
 *   title    左栏文字
 *   icon     导航 SVG 名称
 *   roots    归属该域的顶级路由 path 前缀（对应 sys_menu 顶级目录的 path）
 *   groups   右栏母目录分组：[组名, 该组包含的路由 path 片段]
 */
// 仅控制导航显示；不修改路由、权限或业务数据。
const hiddenMenuPaths = new Set([
  '/mes/wm/package', '/mes/wm/barcode', '/mes/wm/sn',
  '/mes/wm/outsourceissue', '/mes/wm/outsourcerecpt',
  '/mes/wm/stocktaking/stocktaking', '/mes/wm/stocktaking/stocktakingplan',
  '/mes/pro/andonrecord', '/mes/pro/procard', '/tm/tooltype', '/tm/tool',
  '/tool/build', '/tool/gen', '/tool/swagger', '/iot/model',
  '/report/tablereport/report', '/report/tablereport/designer',
  '/print/printerconfig', '/print/printtemplate'
])

export function isMenuHidden(path) {
  return hiddenMenuPaths.has(String(path || '').replace(/\/+$/, '') || '/')
}

export const railDomains = [
  {
    key: 'home',
    title: '首页',
    icon: 'nav-home',
    roots: ['/index'],
    groups: []
  },
  {
    key: 'order',
    title: '订单',
    icon: 'nav-file-description',
    roots: ['/order'],
    // 销售履约页在 sys_menu 中挂在「仓储管理」下，这里跨域归入「订单」域展示
    extraPaths: ['/mes/wm/salesnotice', '/mes/wm/productsales'],
    groups: [
      ['客户订单', ['salesorder']],
      ['销售履约', ['salesnotice', 'productsales']]
    ]
  },
  {
    key: 'md',
    title: '主数据',
    icon: 'nav-database',
    roots: ['/mes/md'],
    groups: [
      ['物料资料', ['mditem', 'itemtype', 'unitmeasure']],
      ['业务档案', ['client', 'vendor']],
      ['生产基础', ['workshop', 'workstation']]
    ]
  },
  {
    key: 'wm',
    title: '仓储',
    icon: 'nav-building-warehouse',
    roots: ['/mes/wm'],
    groups: [
      ['库存管理', ['wmstock', 'transaction', 'batch']],
      ['入库管理', ['itemrecpt', 'arrivalnotice', 'productrecpt', 'miscrecpt']],
      ['出库管理', ['issue', 'miscissue', 'transfer']],
      ['退料退货', ['rtissue', 'rtvendor', 'rtsales']],
      ['其他业务', ['stocktaking', 'package', 'barcode', 'sn', 'outsourceissue', 'outsourcerecpt']]
    ]
  },
  {
    key: 'pro',
    title: '生产',
    icon: 'nav-building-factory-2',
    roots: ['/mes/pro'],
    groups: [
      ['驾驶舱', ['dashboard']],
      ['计划', ['workorder', 'proschedule', 'schedule', 'andonrecord']],
      ['工艺', ['process', 'proroute']],
      ['执行', ['feedback', 'procard']]
    ]
  },
  {
    key: 'qc',
    title: '质量',
    icon: 'nav-shield-check',
    roots: ['/mes/qc'],
    groups: [
      ['质量基础', ['qcindex', 'qctemplate', 'qcdefect']],
      ['检验业务', ['iqc', 'ipqc', 'oqc', 'rqc', 'pendinginspect']],
      ['质量记录', ['defectrecord', 'batchtrace']]
    ]
  },
  {
    key: 'dv',
    title: '设备',
    icon: 'nav-device-desktop-cog',
    roots: ['/mes/dv', '/tm'],
    groups: [
      ['设备台账', ['machinerytype', 'machinery']],
      ['点检保养', ['dvsubject', 'checkplan', 'checkrecord', 'maintenrecord']],
      ['设备维修', ['repair']],
      ['工装夹具', ['tooltype', 'tool']]
    ]
  },
  {
    key: 'cal',
    title: '班组排班',
    icon: 'nav-calendar-time',
    roots: ['/cal'],
    groups: [
      ['班组与人员', ['team']],
      ['排班管理', ['plan', 'holiday', 'calendar', 'shift']]
    ]
  },
  {
    key: 'sys',
    title: '系统',
    icon: 'nav-settings',
    roots: ['/system', '/monitor', '/tool', '/user', '/report', '/print', '/iot'],
    groups: [
      ['用户权限', ['user', 'role', 'menu', 'dept', 'post']],
      ['基础配置', ['dict', 'config', 'notice', 'autocodeRule', 'message']],
      ['日志监控', ['operlog', 'logininfor', 'online', 'job', 'druid', 'server', 'cache']],
      ['扩展功能', ['report', 'print', 'iot', 'chart', 'designer']]
    ]
  },
  {
    key: 'ai',
    title: '智能助手',
    icon: 'nav-message-chatbot',
    roots: ['/mes/ai'],
    groups: [
      ['智能问答', ['chat', 'evaluation']],
      ['知识库', ['knowledge', 'graph']]
    ]
  }
]

/** 根据当前路由 path 找出所属的域 */
export function findDomainByPath(path) {
  if (!path) return railDomains[0]
  const p = String(path).replace(/\/+$/, '') || '/'
  // 跨域归属优先：/mes/wm/salesnotice、/mes/wm/productsales 虽挂在仓储菜单下，实际归「订单」域
  const extraHit = railDomains.find(d =>
    (d.extraPaths || []).some(x => p === x || p.indexOf(x + '/') === 0)
  )
  if (extraHit) return extraHit
  // 优先精确前缀匹配，其次做长度倒序避免 /mes/md 抢到 /mes/pro 的子路径
  const sorted = [...railDomains].sort((a, b) => b.roots.join('').length - a.roots.join('').length)
  const hit = sorted.find(d => d.roots.some(r => p === r || p.indexOf(r + '/') === 0))
  return hit || railDomains[0]
}
