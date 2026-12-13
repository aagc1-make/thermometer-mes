import auth from '@/plugins/auth'
import router, { constantRoutes, dynamicRoutes } from '@/router'
import { getRouters } from '@/api/menu'
import Layout from '@/layout/index'
import ParentView from '@/components/ParentView'
import InnerLink from '@/layout/components/InnerLink'

const permission = {
  state: {
    routes: [],
    addRoutes: [],
    defaultRoutes: [],
    topbarRouters: [],
    sidebarRouters: []
  },
  mutations: {
    SET_ROUTES: (state, routes) => {
      state.addRoutes = routes
      state.routes = constantRoutes.concat(routes)
    },
    SET_DEFAULT_ROUTES: (state, routes) => {
      state.defaultRoutes = constantRoutes.concat(routes)
    },
    SET_TOPBAR_ROUTES: (state, routes) => {
      state.topbarRouters = routes
    },
    SET_SIDEBAR_ROUTERS: (state, routes) => {
      state.sidebarRouters = routes
    },
  },
  actions: {
    // 生成路由
    GenerateRoutes({ commit }) {
      return new Promise(resolve => {
        // 向后端请求路由数据
        getRouters().then(res => {
          const sdata = JSON.parse(JSON.stringify(res.data))
          const rdata = JSON.parse(JSON.stringify(res.data))
          const sidebarRoutes = filterAsyncRouter(sdata)
          const rewriteRoutes = filterAsyncRouter(rdata, false, true)
          ensureUniqueRouteNames(rewriteRoutes)
          const asyncRoutes = filterDynamicRoutes(dynamicRoutes);
          rewriteRoutes.push({ path: '*', redirect: '/404', hidden: true })
          router.addRoutes(asyncRoutes);
          commit('SET_ROUTES', rewriteRoutes)
          commit('SET_SIDEBAR_ROUTERS', constantRoutes.concat(sidebarRoutes))
          commit('SET_DEFAULT_ROUTES', sidebarRoutes)
          commit('SET_TOPBAR_ROUTES', sidebarRoutes)
          resolve(rewriteRoutes)
        })
      })
    }
  }
}

// 后台菜单可能在不同父级下复用 name（User/Tool/Report）。
// 在整个路由树范围内去重，保留第一项原名，后续加数字后缀。
function ensureUniqueRouteNames(routes, seen = new Set()) {
  routes.forEach(route => {
    if (route.name) {
      const original = route.name
      let name = original
      let index = 2
      while (seen.has(name)) {
        name = original + index
        index++
      }
      seen.add(name)
      route.name = name
    }
    if (route.children && route.children.length) {
      ensureUniqueRouteNames(route.children, seen)
    }
  })
}

// 遍历后台传来的路由字符串，转换为组件对象
function filterAsyncRouter(asyncRouterMap, lastRouter = false, type = false) {
  return asyncRouterMap.filter(route => {
    if (type && route.children) {
      route.children = filterChildren(route.children)
    }
    if (route.component) {
      // Layout ParentView 组件特殊处理
      if (route.component === 'Layout') {
        route.component = Layout
      } else if (route.component === 'ParentView') {
        route.component = ParentView
      } else if (route.component === 'InnerLink') {
        route.component = InnerLink
      } else {
        route.component = loadView(route.component)
      }
    }
    if (route.children != null && route.children && route.children.length) {
      route.children = filterAsyncRouter(route.children, route, type)
    } else {
      delete route['children']
      delete route['redirect']
    }
    return true
  })
}

function filterChildren(childrenMap, lastRouter = false) {
  var children = []
  childrenMap.forEach((el, index) => {
    if (el.children && el.children.length) {
      if (el.component === 'ParentView' && !lastRouter) {
        el.children.forEach(c => {
          c.path = el.path + '/' + c.path
          if (c.children && c.children.length) {
            children = children.concat(filterChildren(c.children, c))
            return
          }
          children.push(c)
        })
        return
      }
    }
    if (lastRouter) {
      el.path = lastRouter.path + '/' + el.path
    }
    children = children.concat(el)
  })
  return children
}

// 动态路由遍历，验证是否具备权限
export function filterDynamicRoutes(routes) {
  const res = []
  routes.forEach(route => {
    if (route.permissions) {
      if (auth.hasPermiOr(route.permissions)) {
        res.push(route)
      }
    } else if (route.roles) {
      if (auth.hasRoleOr(route.roles)) {
        res.push(route)
      }
    }
  })
  return res
}

// 页面注册表：显式绑定到 src/views 目录。
// 不能用 import(`@/views/${v}.vue`) 这种变量写法——开发模式下 babel 的
// dynamic-import-node 会把它降级成 require(变量)，webpack 推断不出目录，
// 上下文会被绑到本文件所在目录（src/store/modules），导致所有菜单页面 404。
const viewContext = require.context('@/views', true, /\.vue$/)

export const loadView = (view) => {
  // 菜单里的 component 有两种写法：`mes/qc/iqc/index` 和 `mes/qc/batchtrace/index.vue`（带后缀），
  // 统一归一化后再按注册表取组件。
  const v = String(view || '')
    .replace(/^\/+/, '')
    .replace(/\.vue$/i, '')
  const keys = viewContext.keys()
  let key = `./${v}.vue`
  if (keys.indexOf(key) === -1) key = `./${v}/index.vue`
  if (keys.indexOf(key) === -1) {
    // 防御：组件文件不存在时回退到 404，避免整次导航失败（如 iot/model/index）
    console.warn(`[router] 组件不存在，已回退到 404：@/views/${v}`)
    key = './error/404.vue'
  }
  return () => {
    const mod = viewContext(key)
    return Promise.resolve(mod && mod.default ? mod.default : mod)
  }
}

export default permission
