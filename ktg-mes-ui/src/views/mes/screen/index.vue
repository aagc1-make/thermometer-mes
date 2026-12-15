<template>
  <div ref="root" class="ds-root">
    <div class="ds-stage" :style="stageStyle">
      <header class="ds-head">
        <div class="ds-head__side">
          <span class="ds-dot"></span>
          <span role="status">数据源：{{ productionState }}</span>
          <span class="ds-sep">|</span>
          <span>刷新：{{ fallbackTimer ? '10s' : '30s' }}</span>
          <span class="ds-sep">|</span>
          <span>推送：{{ wsStatus }}</span>
          <span class="ds-sep">|</span>
          <span>设备事件：{{ deviceEvent ? deviceEvent.deviceCode + ' ' + deviceEvent.status : '等待中' }}</span>
        </div>
        <h1 class="ds-head__title">红外测温枪 MES · 生产运行大屏</h1>
        <div class="ds-head__side ds-head__side--right">
          <span class="ds-time">{{ updatedAt }}</span>
          <button class="ds-btn" :disabled="loading" @click="loadAll()">{{ loading ? '刷新中' : (failed || regionFailed ? '重试' : '刷新') }}</button>
          <button class="ds-btn" @click="toggleFullscreen">{{ isFullscreen ? '退出全屏' : '全屏' }}</button>
          <button class="ds-btn" @click="openCockpit">驾驶舱</button>
        </div>
      </header>

      <section class="ds-kpis">
        <article v-for="card in kpiCards" :key="card.label" class="ds-kpi" :class="'ds-kpi--' + card.tone">
          <div class="ds-kpi__label">{{ card.label }}</div>
          <div class="ds-kpi__value">{{ card.value }}<em>{{ card.unit }}</em></div>
          <div class="ds-kpi__foot">{{ card.foot }}</div>
        </article>
      </section>

      <main class="ds-grid">
        <div class="ds-col">
          <section class="ds-panel">
            <h2 class="ds-panel__title">近 14 天合格产量趋势</h2>
            <div ref="chartTrend" class="ds-panel__chart"></div>
          </section>
          <section class="ds-panel">
            <h2 class="ds-panel__title">工单流转漏斗</h2>
            <div ref="chartFunnel" class="ds-panel__chart"></div>
          </section>
        </div>

        <div class="ds-col ds-col--center">
          <section class="ds-panel ds-panel--tall">
            <h2 class="ds-panel__title">销售订单区域热力</h2>
            <div ref="chartMap" class="ds-panel__chart"></div>
          </section>
          <section class="ds-panel">
            <h2 class="ds-panel__title">区域散点与流向</h2>
            <div ref="chartFlow" class="ds-panel__chart"></div>
          </section>
        </div>

        <div class="ds-col">
          <section class="ds-panel">
            <h2 class="ds-panel__title">设备状态分布</h2>
            <div ref="chartDevice" class="ds-panel__chart"></div>
          </section>
          <section class="ds-panel">
            <h2 class="ds-panel__title">
              区域订单排行
              <span class="ds-panel__hint">{{ regionState || (selectedProvince ? '再次点击返回' : '点击省份下钻') }}</span>
            </h2>
            <ul class="ds-rank">
              <li v-for="(row, i) in regionRank" :key="row.name" class="ds-rank__item"
                  role="button" tabindex="0" :aria-pressed="selectedProvince === row.name"
                  @click="drill(row.name)" @keydown.enter.prevent="drill(row.name)" @keydown.space.prevent="drill(row.name)">
                <span class="ds-rank__no" :class="{ 'is-top': i < 3 }">{{ i + 1 }}</span>
                <span class="ds-rank__name">{{ row.name }}</span>
                <span class="ds-rank__bar">
                  <i :style="{ width: barWidth(row.value) }"></i>
                </span>
                <span class="ds-rank__value">{{ row.value }}</span>
              </li>
              <li v-if="!regionRank.length" class="ds-rank__empty">{{ regionState || '暂无区域订单数据' }}</li>
            </ul>
          </section>
        </div>
      </main>
    </div>
  </div>
</template>

<script>
import * as echarts from 'echarts'
import 'echarts/map/js/china'
import screenfull from 'screenfull'
import request from '@/utils/request'
import { checkPermi } from '@/utils/permission'

const STAGE_W = 1920
const STAGE_H = 1080
const TEXT = '#cfe6ff'
const SUB = '#7fa6c9'
const AXIS_LINE = { lineStyle: { color: 'rgba(90,160,220,.35)' } }
const SPLIT_LINE = { lineStyle: { color: 'rgba(90,160,220,.15)' } }
const TOOLTIP = {
  backgroundColor: 'rgba(6,20,38,.92)',
  borderColor: 'rgba(64,158,255,.45)',
  textStyle: { color: TEXT, fontSize: 12 }
}

// 省份中心坐标，用于散点与流向
const PROVINCE_POS = {
  北京: [116.4, 39.9], 天津: [117.2, 39.1], 河北: [114.5, 38.0], 山西: [112.5, 37.9],
  内蒙古: [111.7, 40.8], 辽宁: [123.4, 41.8], 吉林: [125.3, 43.9], 黑龙江: [126.6, 45.8],
  上海: [121.5, 31.2], 江苏: [118.8, 32.1], 浙江: [120.2, 30.3], 安徽: [117.3, 31.9],
  福建: [119.3, 26.1], 江西: [115.9, 28.7], 山东: [117.0, 36.7], 河南: [113.6, 34.8],
  湖北: [114.3, 30.6], 湖南: [113.0, 28.2], 广东: [113.3, 23.1], 广西: [108.3, 22.8],
  海南: [110.3, 20.0], 重庆: [106.5, 29.6], 四川: [104.1, 30.7], 贵州: [106.7, 26.6],
  云南: [102.7, 25.0], 西藏: [91.1, 29.7], 陕西: [108.9, 34.3], 甘肃: [103.8, 36.1],
  青海: [101.8, 36.6], 宁夏: [106.3, 38.5], 新疆: [87.6, 43.8], 台湾: [121.5, 25.0],
  香港: [114.2, 22.3], 澳门: [113.5, 22.2]
}

const PRODUCTION = ['workorder', 'feedback', 'stock', 'machinery']
const ALL_SECTIONS = [...PRODUCTION, 'sales']

const STATUS_NAME = {
  DRAFT: '草稿',
  PREPARE: '已备料',
  CONFIRMED: '已确认',
  PRODUCING: '生产中',
  FINISHED: '已完工',
  CLOSED: '已关闭',
  CANCELED: '已取消',
  CANCELLED: '已取消'
}

export default {
  name: 'MesScreen',
  data() {
    return {
      loading: false,
      isFullscreen: false,
      scale: 1,
      timer: null,
      ws: null,
      wsStatus: '连接中',
      wsHeartbeat: null,
      wsRetry: null,
      wsFailCount: 0,
      fallbackTimer: null,
      reloadTimer: null,
      lastPushAt: '-',
      deviceEvent: null,
      updatedAt: '-',
      charts: {},
      failed: false,
      regionFailed: false,
      regionReady: false,
      pendingRefresh: [],
      trend: [],
      workorders: {},
      machines: {},
      regionRows: [],
      selectedProvince: '',
      kpi: { woTotal: 0, woDone: 0, rate: 0, unq: 0, stock: 0, stockWh: 0, machRate: 0, machRun: 0, machTotal: 0 }
    }
  },
  computed: {
    productionState() {
      if (!checkPermi(['mes:pro:feedback:list'])) return '无报工权限'
      if (this.failed) return this.updatedAt === '-' ? '加载失败' : '显示上次数据'
      return this.updatedAt === '-' ? '连接中' : '在线'
    },
    regionState() {
      if (!checkPermi(['mes:wm:salesorder:list'])) return '无销售订单权限'
      if (this.regionFailed) return this.regionReady ? '上次区域数据' : '区域加载失败'
      return this.regionReady ? '' : '加载中'
    },
    regionRank() {
      return this.selectedProvince
        ? this.regionRows.filter(r => r.name === this.selectedProvince)
        : this.regionRows
    },
    stageStyle() {
      return {
        transform: `translate(-50%, -50%) scale(${this.scale})`
      }
    },
    kpiCards() {
      return [
        {
          label: '生产工单',
          value: this.kpi.woTotal,
          unit: '单',
          foot: `已完工 ${this.kpi.woDone} 单`,
          tone: 'blue'
        },
        {
          label: '报工合格率',
          value: this.kpi.rate,
          unit: '%',
          foot: `不合格 ${this.kpi.unq} 件`,
          tone: 'green'
        },
        {
          label: '库存总量',
          value: this.kpi.stock,
          unit: '',
          foot: `${this.kpi.stockWh} 个仓库`,
          tone: 'cyan'
        },
        {
          label: '设备运行占比',
          value: this.kpi.machRate,
          unit: '%',
          foot: `${this.kpi.machRun}/${this.kpi.machTotal} 台运行`,
          tone: 'orange'
        }
      ]
    }
  },
  mounted() {
    this.$nextTick(() => {
      this.resize()
      this.initCharts()
      this.loadAll()
      this.timer = setInterval(() => { if (!this.fallbackTimer) this.loadAll() }, 30000)
      this.initPush()
    })
    window.addEventListener('resize', this.resize)
    if (screenfull.isEnabled) screenfull.on('change', this.onFullscreenChange)
  },
  beforeDestroy() {
    if (this.timer) clearInterval(this.timer)
    if (this.fallbackTimer) clearInterval(this.fallbackTimer)
    if (this.reloadTimer) clearTimeout(this.reloadTimer)
    this.closePush()
    window.removeEventListener('resize', this.resize)
    if (screenfull.isEnabled) screenfull.off('change', this.onFullscreenChange)
    Object.values(this.charts).forEach(c => c && c.dispose())
  },
  methods: {
    // UI-02：业务事件 -> Redis Pub/Sub -> WebSocket，收到推送后 300ms 合并刷新
    initPush() {
      this.closePush()
      const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
      try {
        this.ws = new WebSocket(`${proto}//${window.location.host}/websocket/mes`)
      } catch (e) {
        this.startFallbackPolling()
        return
      }
      this.ws.onopen = () => {
        this.wsStatus = '已连接'
        // UI-03：WebSocket 恢复后关闭 HTTP 轮询降级，回到实时推送
        this.wsFailCount = 0
        this.stopFallbackPolling()
        this.wsHeartbeat = setInterval(() => {
          if (this.ws && this.ws.readyState === WebSocket.OPEN) this.ws.send('heartbeat-iot')
        }, 25000)
      }
      this.ws.onmessage = (e) => {
        const raw = e.data
        if (!raw || raw === 'OK') return
        let evt
        try {
          evt = JSON.parse(raw)
        } catch (err) {
          return
        }
        if (!evt || typeof evt.type !== 'string') return
        this.lastPushAt = evt.time || '-'
        // MQ-04：设备事件走 RabbitMQ -> Redis 广播 -> WebSocket，直接更新事件条
        if (evt.type === 'device') {
          if (evt.data) this.deviceEvent = evt.data
          return
        }
        if (evt.type === 'shipment') {
          // 出库草稿不会改变库存；执行时与过账事件合并。
          if (evt.action === 'execute') this.scheduleReload(['stock'])
          return
        }
        // 兼容旧服务发来的未知事件，保留全量兜底。
        this.scheduleReload(ALL_SECTIONS.includes(evt.type) ? [evt.type] : ALL_SECTIONS)
      }
      this.ws.onclose = () => {
        this.wsStatus = '重连中'
        if (this.wsHeartbeat) {
          clearInterval(this.wsHeartbeat)
          this.wsHeartbeat = null
        }
        // UI-03：连续失败后降级为 HTTP 轮询，避免大屏长时间停在旧数据
        this.wsFailCount++
        if (this.wsFailCount >= 2) this.startFallbackPolling()
        const delay = Math.min(3000 * this.wsFailCount, 30000)
        this.wsRetry = setTimeout(this.initPush, delay)
      }
      this.ws.onerror = () => {
        this.wsStatus = '异常'
      }
    },
    // UI-03：WebSocket 不可用时的 HTTP 轮询降级（10 秒一次，WS 恢复后自动停止）
    startFallbackPolling() {
      if (this.fallbackTimer) return
      this.wsStatus = '轮询降级'
      this.fallbackTimer = setInterval(this.loadAll, 10000)
      this.loadAll()
    },
    stopFallbackPolling() {
      if (this.fallbackTimer) {
        clearInterval(this.fallbackTimer)
        this.fallbackTimer = null
      }
    },
    closePush() {
      if (this.wsHeartbeat) {
        clearInterval(this.wsHeartbeat)
        this.wsHeartbeat = null
      }
      if (this.wsRetry) {
        clearTimeout(this.wsRetry)
        this.wsRetry = null
      }
      if (this.ws) {
        this.ws.onopen = this.ws.onclose = this.ws.onmessage = this.ws.onerror = null
        this.ws.close()
        this.ws = null
      }
    },
    scheduleReload(sections) {
      this.pendingRefresh = [...new Set([...this.pendingRefresh, ...sections])]
      if (this.reloadTimer || this.loading) return
      this.reloadTimer = setTimeout(() => {
        this.reloadTimer = null
        const pending = this.pendingRefresh
        this.pendingRefresh = []
        this.loadSections(pending)
      }, 300)
    },
    resize() {
      const w = window.innerWidth
      const h = window.innerHeight
      // 以 1920×1080 为基准等比缩放，保证任何分辨率下不错位、不拉伸
      this.scale = Math.min(w / STAGE_W, h / STAGE_H)
      Object.values(this.charts).forEach(c => c && c.resize())
    },
    initCharts() {
      this.charts.trend = echarts.init(this.$refs.chartTrend)
      this.charts.funnel = echarts.init(this.$refs.chartFunnel)
      this.charts.map = echarts.init(this.$refs.chartMap)
      this.charts.flow = echarts.init(this.$refs.chartFlow)
      this.charts.device = echarts.init(this.$refs.chartDevice)
    },
    loadAll(includeRegion = true) {
      return this.loadSections(includeRegion ? ALL_SECTIONS : PRODUCTION)
    },
    async loadSections(sections) {
      // 推送恰好落在请求执行期间时，合并成一次尾随刷新，不能直接丢掉。
      if (this.loading) {
        this.scheduleReload(sections)
        return
      }
      this.loading = true
      try {
        const tasks = []
        const changed = PRODUCTION.filter(section => sections.includes(section))
        if (changed.length && checkPermi(['mes:pro:feedback:list'])) {
          // 首次加载未成功时，局部快照不能替代完整数据。
          tasks.push(this.loadProduction(this.updatedAt === '-' || this.failed ? PRODUCTION : changed))
        }
        if (sections.includes('sales') && checkPermi(['mes:wm:salesorder:list'])) tasks.push(this.loadRegion())
        await Promise.all(tasks)
      } finally {
        this.loading = false
        if (!this._isDestroyed && this.pendingRefresh.length) this.scheduleReload([])
      }
    },
    async loadProduction(sections) {
      try {
        const params = sections.length === PRODUCTION.length ? {} : { sections: sections.join(',') }
        const { data } = await request({ url: '/mes/optimization/screen/production', method: 'get', params })
        if (this._isDestroyed) return
        const feedback = sections.includes('feedback')
        const workorder = sections.includes('workorder')
        const machinery = sections.includes('machinery')
        if (!data || !data.kpi || !Number.isFinite(Number(data.updatedAt)) ||
            (feedback && !Array.isArray(data.trend)) || (workorder && !data.workorders) ||
            (machinery && !data.machines)) throw new Error('无效的生产汇总')
        this.kpi = { ...this.kpi, ...data.kpi }
        if (feedback) {
          this.trend = data.trend
          this.renderTrend()
        }
        if (workorder) {
          this.workorders = data.workorders
          this.renderFunnel()
        }
        if (machinery) {
          this.machines = data.machines
          this.renderDevice()
        }
        this.updatedAt = new Date(Number(data.updatedAt)).toLocaleTimeString('zh-CN', { hour12: false })
        this.failed = false
      } catch (e) {
        this.failed = true
      }
    },
    renderTrend() {
      this.charts.trend.setOption({
        tooltip: Object.assign({ trigger: 'axis' }, TOOLTIP),
        grid: { left: 56, right: 28, top: 30, bottom: 30 },
        xAxis: {
          type: 'category',
          data: this.trend.map(point => point.day.slice(5)),
          boundaryGap: false,
          axisTick: { show: false },
          axisLine: AXIS_LINE,
          axisLabel: { color: SUB, fontSize: 12 }
        },
        yAxis: {
          type: 'value',
          minInterval: 1,
          axisLine: { show: false },
          splitLine: SPLIT_LINE,
          axisLabel: { color: SUB, fontSize: 12 }
        },
        series: [{
          type: 'line',
          smooth: true,
          symbol: 'circle',
          symbolSize: 8,
          lineStyle: { width: 2.5, color: '#23d1ff', shadowColor: 'rgba(35,209,255,.6)', shadowBlur: 14 },
          itemStyle: { color: '#061426', borderColor: '#23d1ff', borderWidth: 2 },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(35,209,255,.45)' },
              { offset: 1, color: 'rgba(35,209,255,0)' }
            ])
          },
          data: this.trend.map(point => Number(point.value))
        }]
      }, true)
    },
    renderFunnel() {
      const order = ['DRAFT', 'CONFIRMED', 'PRODUCING', 'FINISHED']
      const counter = this.workorders
      const keys = order.filter(k => counter[k]).concat(
        Object.keys(counter).filter(k => order.indexOf(k) === -1)
      )
      const data = keys.map(k => ({ name: STATUS_NAME[k] || k, value: Number(counter[k]) }))
      this.charts.funnel.setOption({
        tooltip: Object.assign({ trigger: 'item', formatter: '{b}：{c} 单' }, TOOLTIP),
        color: ['#2b7dff', '#23d1ff', '#00ffa3', '#ffb020', '#ff5b5b', '#8f7bff'],
        series: [{
          type: 'funnel',
          left: 24,
          right: 24,
          top: 16,
          bottom: 8,
          minSize: '24%',
          sort: 'none',
          gap: 3,
          label: { color: TEXT, fontSize: 12, formatter: '{b} {c}' },
          labelLine: { lineStyle: { color: 'rgba(90,160,220,.5)' } },
          itemStyle: { borderWidth: 0, opacity: 0.86 },
          data: data.length ? data : [{ name: '暂无工单', value: 0 }]
        }]
      }, true)
    },
    renderDevice() {
      const counter = this.machines
      const nameMap = { WORKING: '运行', IDLE: '待机', STOP: '停机', FAULT: '故障', MAINTENANCE: '保养' }
      const entries = Object.keys(counter).map(k => ({ name: nameMap[k] || k, value: Number(counter[k]) }))
      this.charts.device.setOption({
        tooltip: Object.assign({ trigger: 'item', formatter: '{b}：{c} 台 ({d}%)' }, TOOLTIP),
        color: ['#00ffa3', '#23d1ff', '#ffb020', '#ff5b5b', '#8f7bff'],
        legend: { bottom: 4, textStyle: { color: SUB, fontSize: 12 }, icon: 'circle', itemWidth: 8 },
        series: [{
          type: 'pie',
          radius: ['46%', '68%'],
          center: ['50%', '46%'],
          avoidLabelOverlap: true,
          label: { color: TEXT, fontSize: 12, formatter: '{b}\n{c}' },
          labelLine: { length: 8, length2: 8, lineStyle: { color: 'rgba(90,160,220,.5)' } },
          itemStyle: { borderColor: 'rgba(6,20,38,.9)', borderWidth: 2 },
          data: entries.length ? entries : [{ name: '暂无设备', value: 0 }]
        }]
      }, true)
    },
    async loadRegion() {
      try {
        const { data } = await request({ url: '/mes/optimization/screen/region', method: 'get' })
        if (this._isDestroyed) return
        if (!Array.isArray(data)) throw new Error('无效的区域汇总')
        this.regionRows = data
        if (!data.some(row => row.name === this.selectedProvince)) this.selectedProvince = ''
        this.renderMap()
        this.renderFlow()
        this.regionReady = true
        this.regionFailed = false
      } catch (e) {
        this.regionFailed = true
      }
    },
    renderMap() {
      const data = this.regionRows.map(r => ({ name: r.name, value: Number(r.value || 0), amount: r.amount }))
      const max = Math.max(1, ...data.map(d => d.value))
      this.charts.map.setOption({
        tooltip: Object.assign({
          trigger: 'item',
          formatter: p => `${p.name}<br/>订单数：${p.value || 0}`
        }, TOOLTIP),
        visualMap: {
          min: 0,
          max,
          left: 12,
          bottom: 12,
          calculable: true,
          itemWidth: 12,
          itemHeight: 70,
          inRange: { color: ['#0b2c4a', '#1769a8', '#23d1ff'] },
          textStyle: { color: SUB, fontSize: 11 }
        },
        series: [{
          name: '订单分布',
          type: 'map',
          map: 'china',
          roam: true,
          zoom: 1.2,
          label: { show: false },
          itemStyle: {
            areaColor: '#0b223a',
            borderColor: 'rgba(64,158,255,.45)',
            borderWidth: 0.8
          },
          emphasis: {
            label: { show: true, color: '#ffffff' },
            itemStyle: { areaColor: '#1769a8' }
          },
          data
        }]
      }, true)
      this.charts.map.off('click')
      this.charts.map.on('click', p => this.drill(p.name))
    },
    renderFlow() {
      const rows = this.selectedProvince
        ? this.regionRows.filter(r => r.name === this.selectedProvince)
        : this.regionRows
      const points = rows
        .filter(r => PROVINCE_POS[r.name])
        .map(r => ({ name: r.name, value: PROVINCE_POS[r.name].concat([Number(r.value || 0)]) }))
      const max = Math.max(1, ...points.map(p => p.value[2]))
      this.charts.flow.setOption({
        tooltip: Object.assign({ trigger: 'item', formatter: p => `${p.name}：${p.value[2]} 单` }, TOOLTIP),
        geo: {
          map: 'china',
          roam: false,
          zoom: 1.15,
          silent: true,
          label: { show: false },
          itemStyle: {
            areaColor: 'rgba(11,34,58,.55)',
            borderColor: 'rgba(64,158,255,.35)',
            borderWidth: 0.6
          },
          emphasis: { itemStyle: { areaColor: 'rgba(23,105,168,.55)' } }
        },
        series: [{
          type: 'effectScatter',
          coordinateSystem: 'geo',
          rippleEffect: { scale: 3.2, brushType: 'stroke' },
          symbolSize: v => 6 + (v[2] / max) * 16,
          itemStyle: { color: '#00ffa3', shadowBlur: 10, shadowColor: '#00ffa3' },
          data: points
        }]
      }, true)
    },
    drill(name) {
      if (!this.regionRows.some(row => row.name === name)) return
      this.selectedProvince = this.selectedProvince === name ? '' : name
      this.renderFlow()
    },
    barWidth(value) {
      const max = Math.max(1, ...this.regionRows.map(r => Number(r.value || 0)))
      return `${Math.round((Number(value || 0) / max) * 100)}%`
    },
    async toggleFullscreen() {
      if (!screenfull.isEnabled) {
        this.$message.warning('当前浏览器不支持全屏')
        return
      }
      if (screenfull.element === this.$refs.root) await screenfull.exit()
      else await screenfull.request(this.$refs.root)
      this.$nextTick(() => this.resize())
    },
    onFullscreenChange() {
      this.isFullscreen = screenfull.element === this.$refs.root
      this.$nextTick(() => this.resize())
    },
    openCockpit() {
      this.$router.push('/index')
    }
  }
}
</script>

<style lang="scss" scoped>
.ds-root {
  position: fixed;
  inset: 0;
  overflow: hidden;
  background: radial-gradient(circle at 50% 0%, #0d2a4a 0%, #060d1a 55%, #03060d 100%);
  color: #cfe6ff;
  font-family: 'PingFang SC', 'Microsoft YaHei', sans-serif;
}

.ds-stage {
  position: absolute;
  left: 50%;
  top: 50%;
  width: 1920px;
  height: 1080px;
  transform-origin: center center;
  padding: 18px 26px 22px;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
}

.ds-head {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 74px;
  padding: 0 6px 8px;
  border-bottom: 1px solid rgba(64, 158, 255, 0.22);

  &::after {
    content: '';
    position: absolute;
    left: 50%;
    bottom: -1px;
    width: 460px;
    height: 2px;
    transform: translateX(-50%);
    background: linear-gradient(90deg, transparent, #23d1ff, transparent);
  }

  &__title {
    margin: 0;
    font-size: 34px;
    font-weight: 700;
    letter-spacing: 4px;
    background: linear-gradient(180deg, #ffffff 20%, #4fc3ff 100%);
    -webkit-background-clip: text;
    background-clip: text;
    color: transparent;
    text-shadow: 0 0 26px rgba(35, 209, 255, 0.35);
  }

  &__side {
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 14px;
    color: #7fa6c9;
    min-width: 380px;

    &--right {
      justify-content: flex-end;
    }
  }
}

.ds-sep {
  opacity: 0.4;
}

.ds-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #00ffa3;
  box-shadow: 0 0 10px #00ffa3;
  animation: ds-pulse 1.8s infinite;
}

@keyframes ds-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.35; }
}

.ds-time {
  font-family: 'Consolas', monospace;
  font-size: 15px;
  color: #9fd0ff;
}

.ds-btn {
  padding: 5px 14px;
  font-size: 13px;
  color: #9fd0ff;
  background: rgba(23, 105, 168, 0.22);
  border: 1px solid rgba(64, 158, 255, 0.45);
  border-radius: 3px;
  cursor: pointer;
  transition: all 0.2s;

  &:hover {
    color: #ffffff;
    background: rgba(35, 209, 255, 0.28);
    border-color: #23d1ff;
  }

  &:disabled {
    opacity: 0.5;
    cursor: default;
  }
}

.ds-kpis {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 18px;
  margin: 18px 0;
}

.ds-kpi {
  position: relative;
  padding: 16px 20px;
  background: linear-gradient(135deg, rgba(13, 40, 70, 0.92), rgba(8, 22, 40, 0.92));
  border: 1px solid rgba(64, 158, 255, 0.22);
  border-radius: 4px;
  overflow: hidden;

  &::before {
    content: '';
    position: absolute;
    left: 0;
    top: 0;
    width: 4px;
    height: 100%;
    background: #23d1ff;
    box-shadow: 0 0 14px #23d1ff;
  }

  &__label {
    font-size: 15px;
    color: #7fa6c9;
    letter-spacing: 2px;
  }

  &__value {
    margin: 8px 0 6px;
    font-size: 42px;
    font-weight: 700;
    line-height: 1;
    font-family: 'Consolas', monospace;
    color: #ffffff;
    text-shadow: 0 0 18px rgba(35, 209, 255, 0.45);

    em {
      margin-left: 4px;
      font-size: 16px;
      font-style: normal;
      color: #7fa6c9;
    }
  }

  &__foot {
    font-size: 13px;
    color: #5f88ab;
  }

  &--green::before { background: #00ffa3; box-shadow: 0 0 14px #00ffa3; }
  &--cyan::before { background: #23d1ff; box-shadow: 0 0 14px #23d1ff; }
  &--orange::before { background: #ffb020; box-shadow: 0 0 14px #ffb020; }
}

.ds-grid {
  flex: 1;
  display: grid;
  grid-template-columns: 1fr 1.32fr 1fr;
  gap: 18px;
  min-height: 0;
}

.ds-col {
  display: flex;
  flex-direction: column;
  gap: 18px;
  min-height: 0;

  &--center {
    .ds-panel--tall {
      flex: 1.5;
    }
  }
}

.ds-panel {
  position: relative;
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding: 12px 14px 8px;
  background: rgba(8, 24, 44, 0.72);
  border: 1px solid rgba(64, 158, 255, 0.2);
  border-radius: 4px;

  &::before,
  &::after {
    content: '';
    position: absolute;
    width: 12px;
    height: 12px;
    border-color: #23d1ff;
    border-style: solid;
  }

  &::before {
    left: -1px;
    top: -1px;
    border-width: 2px 0 0 2px;
  }

  &::after {
    right: -1px;
    bottom: -1px;
    border-width: 0 2px 2px 0;
  }

  &__title {
    margin: 0 0 6px;
    padding-left: 12px;
    font-size: 17px;
    font-weight: 600;
    letter-spacing: 1px;
    color: #d9ecff;
    border-left: 3px solid #23d1ff;
    display: flex;
    align-items: center;
    justify-content: space-between;
  }

  &__hint {
    font-size: 12px;
    font-weight: 400;
    color: #5f88ab;
  }

  &__chart {
    flex: 1;
    width: 100%;
    min-height: 0;
  }
}

.ds-rank {
  flex: 1;
  margin: 0;
  padding: 0 4px 0 0;
  list-style: none;
  overflow: hidden;

  &__item:focus-visible {
    outline: 2px solid #23d1ff;
    outline-offset: -2px;
  }

  &__item {
    display: flex;
    align-items: center;
    gap: 10px;
    height: 34px;
    font-size: 14px;
    color: #b9d8f5;
    cursor: pointer;

    &:hover {
      color: #ffffff;
      background: rgba(35, 209, 255, 0.08);
    }
  }

  &__no {
    width: 20px;
    height: 20px;
    line-height: 20px;
    text-align: center;
    font-size: 12px;
    font-family: 'Consolas', monospace;
    color: #7fa6c9;
    background: rgba(64, 158, 255, 0.16);
    border-radius: 2px;

    &.is-top {
      color: #061426;
      background: linear-gradient(135deg, #23d1ff, #00ffa3);
    }
  }

  &__name {
    width: 70px;
    flex: none;
  }

  &__bar {
    flex: 1;
    height: 8px;
    background: rgba(64, 158, 255, 0.12);
    border-radius: 4px;
    overflow: hidden;

    i {
      display: block;
      height: 100%;
      background: linear-gradient(90deg, #1769a8, #23d1ff);
      border-radius: 4px;
      transition: width 0.6s;
    }
  }

  &__value {
    width: 48px;
    text-align: right;
    font-family: 'Consolas', monospace;
    color: #9fd0ff;
  }

  &__empty {
    padding-top: 40px;
    text-align: center;
    color: #5f88ab;
  }
}
</style>
