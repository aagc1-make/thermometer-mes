const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const vue = require('../../ktg-mes-ui/node_modules/vue-template-compiler')

const view = vue.parseComponent(fs.readFileSync('ktg-mes-ui/src/views/mes/screen/index.vue', 'utf8'))
const production = '/mes/optimization/screen/production'
const region = '/mes/optimization/screen/region'
const snapshot = () => ({
  kpi: { woTotal: 0, woDone: 0, rate: 0, unq: 0, stock: 0, stockWh: 0, machRun: 0, machTotal: 0, machRate: 0 },
  workorders: {}, machines: {}, trend: [{ day: '2026-12-13', value: 0 }], updatedAt: Date.now()
})

function screen(allowed = () => true) {
  const calls = []
  const timers = new Map()
  const options = {}
  const resources = { [production]: snapshot(), [region]: [] }
  const box = {
    component: null,
    checkPermi: ([key]) => allowed(key),
    echarts: { graphic: { LinearGradient: class {} } },
    WebSocket: class {},
    window: { location: { host: 'localhost', protocol: 'http:' } },
    setTimeout(callback, delay) { timers.set(callback, delay); return callback },
    clearTimeout(callback) { timers.delete(callback) },
    async request({ url, params }) {
      const path = params && params.sections ? url + '?sections=' + params.sections : url
      calls.push(path)
      const result = resources[path]
      if (result instanceof Error) throw result
      return { data: await result }
    }
  }
  vm.runInNewContext(view.script.content.replace(/^import .*$/gm, '').replace('export default', 'component ='), box)
  const ctx = { ...box.component.data(), ...box.component.methods }
  for (const [key, get] of Object.entries(box.component.computed)) {
    Object.defineProperty(ctx, key, { get })
  }
  for (const key of ['trend', 'funnel', 'device', 'map', 'flow']) {
    ctx.charts[key] = { setOption(value) { options[key] = value }, on() {}, off() {} }
  }
  async function flush() {
    for (const [callback, delay] of timers) {
      assert.equal(delay, 300)
      timers.delete(callback)
      callback()
    }
    await new Promise(resolve => setImmediate(resolve))
  }
  return { ctx, resources, options, calls, timers, flush }
}

test('大屏模板可编译，刷新、区域下钻支持键盘操作', () => {
  assert.deepEqual(vue.compile(view.template.content).errors, [])
  assert.match(view.template.content, /<button[^>]+@click="loadAll\(\)"/)
  assert.match(view.template.content, /@keydown.enter.prevent="drill/)
  assert.match(view.template.content, /@keydown.space.prevent="drill/)
})

test('每轮只读两项汇总，空数据在线且趋势补零，刷新后保留地区下钻', async () => {
  const { ctx, resources, calls, options } = screen()
  await ctx.loadAll()
  assert.deepEqual(calls, [production, region])
  assert.equal(ctx.productionState, '在线')
  assert.equal(options.funnel.series[0].data[0].name, '暂无工单')
  assert.equal(options.device.series[0].data[0].name, '暂无设备')
  assert.equal(options.trend.series[0].data[0], 0)
  resources[region] = [{ name: '广东', value: 3 }, { name: '江苏', value: 2 }]
  await ctx.loadAll()
  ctx.drill('广东')
  await ctx.loadAll()
  assert.deepEqual(ctx.regionRank, [resources[region][0]])
  resources[region] = []
  await ctx.loadAll()
  assert.equal(ctx.selectedProvince, '')
})

test('生产与销售分开鉴权，权限不足的区域不发请求', async () => {
  const prod = screen(key => key === 'mes:pro:feedback:list')
  await prod.ctx.loadAll()
  assert.deepEqual(prod.calls, [production])
  assert.equal(prod.ctx.regionState, '无销售订单权限')
  const sales = screen(key => key === 'mes:wm:salesorder:list')
  await sales.ctx.loadAll()
  assert.deepEqual(sales.calls, [region])
  assert.equal(sales.ctx.productionState, '无报工权限')
})

test('接口失败保留上次有效结果，允许重试恢复', async () => {
  const { ctx, resources } = screen()
  resources[region] = [{ name: '北京', value: 3 }]
  await ctx.loadAll()
  const kpi = ctx.kpi
  resources[production] = new Error('temporary')
  resources[region] = new Error('temporary')
  await ctx.loadAll()
  assert.equal(ctx.kpi, kpi)
  assert.equal(ctx.regionRank[0].value, 3)
  assert.equal(ctx.failed, true)
  assert.equal(ctx.regionFailed, true)
  assert.equal(ctx.loading, false)
  resources[production] = snapshot()
  resources[region] = []
  await ctx.loadAll()
  assert.equal(ctx.failed || ctx.regionFailed, false)
})

test('设备变更仅刷新生产，销售和设备事件并发合并，遥测只影响事件条', async () => {
  const { ctx, calls, timers, flush } = screen()
  ctx.initPush()
  const push = type => ctx.ws.onmessage({ data: JSON.stringify({ type, data: { status: 'WORKING' } }) })
  push('device')
  assert.equal(ctx.deviceEvent.status, 'WORKING')
  assert.equal(timers.size, 0)
  push('machinery')
  await flush()
  assert.deepEqual(calls, [production])
  push('machinery')
  push('sales')
  push('machinery')
  assert.equal(timers.size, 1)
  await flush()
  assert.deepEqual(calls, [production, production + '?sections=machinery', region])
})

test('在途请求不并发重取，期间事件只追加一次刷新且不丢失区域更新', async () => {
  const { ctx, resources, calls, timers, flush } = screen()
  let finish
  resources[production] = new Promise(resolve => { finish = resolve })
  const initial = ctx.loadAll(false)
  await ctx.loadAll(false)
  await ctx.loadAll(true)
  await ctx.loadAll(false)
  assert.deepEqual(calls, [production])
  finish(snapshot())
  await initial
  assert.equal(timers.size, 1)
  await flush()
  assert.deepEqual(calls, [production, production, region])
  assert.equal(ctx.loading, false)
})

test('设备、库存、报工和工单分别合并局部快照，未涉及图表不重绘', async () => {
  const { ctx, resources, calls, options, flush } = screen()
  await ctx.loadAll()
  ctx.initPush()
  const push = (type, action) => ctx.ws.onmessage({ data: JSON.stringify({ type, action }) })
  const reset = () => {
    calls.length = 0
    for (const key of Object.keys(options)) delete options[key]
  }
  const verify = async (sections, response, expectedCharts) => {
    const path = production + '?sections=' + sections
    resources[path] = { ...response, updatedAt: Date.now() }
    await flush()
    assert.deepEqual(calls, [path])
    assert.deepEqual(Object.keys(options).sort(), expectedCharts)
    reset()
  }
  reset()
  push('machinery')
  await verify('machinery', { kpi: { machTotal: 3, machRun: 1, machRate: 33.3 }, machines: { WORKING: 1, IDLE: 2 } }, ['device'])
  assert.equal(ctx.machines.IDLE, 2)
  push('shipment', 'add')
  await flush()
  assert.deepEqual(calls, [])
  push('shipment', 'execute')
  push('stock')
  await verify('stock', { kpi: { stock: 32, stockWh: 1 } }, [])
  assert.equal(ctx.kpi.machTotal, 3)
  assert.equal(ctx.kpi.stock, 32)
  push('feedback')
  push('workorder')
  push('feedback')
  await verify('workorder,feedback', {
    kpi: { woTotal: 2, woDone: 1, rate: 100, unq: 0 },
    workorders: { FINISHED: 1, DRAFT: 1 }, trend: [{ day: '2026-12-14', value: 15 }]
  }, ['funnel', 'trend'])
  assert.equal(ctx.kpi.stock, 32)
  assert.equal(ctx.kpi.woTotal, 2)
  push('sales')
  await flush()
  assert.deepEqual(calls, [region])
  assert.deepEqual(Object.keys(options).sort(), ['flow', 'map'])
})

test('局部刷新期间保留不同事件并集，失败后保留快照并全量恢复', async () => {
  const { ctx, resources, calls, flush } = screen()
  await ctx.loadAll()
  calls.length = 0
  ctx.initPush()
  const push = type => ctx.ws.onmessage({ data: JSON.stringify({ type }) })
  let done
  resources[production + '?sections=machinery'] = new Promise(resolve => { done = resolve })
  push('machinery')
  await flush()
  push('sales')
  push('stock')
  push('feedback')
  await flush()
  assert.deepEqual(calls, [production + '?sections=machinery'])
  done({ kpi: { machRun: 5 }, machines: { WORKING: 5 }, updatedAt: Date.now() })
  await new Promise(resolve => setImmediate(resolve))
  resources[production + '?sections=feedback,stock'] = new Error('temporary')
  await flush()
  assert.deepEqual(calls, [production + '?sections=machinery', production + '?sections=feedback,stock', region])
  assert.equal(ctx.failed, true)
  assert.equal(ctx.kpi.machRun, 5)
  push('workorder')
  await flush()
  assert.equal(calls.at(-1), production)
  assert.equal(ctx.failed, false)
})

test('未授权事件不触发聚合请求，错误消息忽略，未知类型兜底', async () => {
  const { ctx, calls, flush } = screen(key => key === 'mes:wm:salesorder:list')
  ctx.initPush()
  for (const data of ['null', 'OK', '{', '{}', '{"type":"feedback"}']) ctx.ws.onmessage({ data })
  await flush()
  assert.deepEqual(calls, [])
  ctx.ws.onmessage({ data: '{"type":"future-event"}' })
  await flush()
  assert.deepEqual(calls, [region])
})
