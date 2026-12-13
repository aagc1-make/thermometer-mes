// =====================================================================
// MES 性能基线采集脚本（k6 版，BASE-05）
//
// 安装 k6 后执行：
//   k6 run -e BASE_URL=http://127.0.0.1:8080 -e VUS=10 -e DURATION=60s perf/k6-baseline.js
//
// 前置：redis-cli set sys_config:sys.account.captchaOnOff false（压测完改回 true）
// =====================================================================
import http from 'k6/http'
import { check, sleep } from 'k6'

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080'
const USER = __ENV.MES_USER || 'admin'
const PASSWORD = __ENV.MES_PASSWORD || 'admin123'

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '60s',
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<1500']
  }
}

const ENDPOINTS = [
  '/mes/pro/workorder/list?pageNum=1&pageSize=10',
  '/mes/pro/feedback/list?pageNum=1&pageSize=10',
  '/mes/wm/wmstock/list?pageNum=1&pageSize=10',
  '/mes/dv/machinery/list?pageNum=1&pageSize=10',
  '/mes/optimization/screen/region',
  '/mes/optimization/db/routing'
]

export function setup() {
  const res = http.post(`${BASE_URL}/login`, JSON.stringify({ username: USER, password: PASSWORD }), {
    headers: { 'Content-Type': 'application/json;charset=utf-8' }
  })
  const body = res.json()
  if (!body || !body.token) {
    throw new Error(`登录失败：${res.body}`)
  }
  return { token: body.token }
}

export default function (data) {
  const url = BASE_URL + ENDPOINTS[Math.floor(Math.random() * ENDPOINTS.length)]
  const res = http.get(url, { headers: { Authorization: `Bearer ${data.token}` } })
  check(res, {
    'status is 200': r => r.status === 200,
    'business code is 200': r => {
      try {
        return r.json('code') === 200
      } catch (e) {
        return false
      }
    }
  })
  sleep(0.1)
}
