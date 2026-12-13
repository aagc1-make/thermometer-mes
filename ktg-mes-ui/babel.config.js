module.exports = {
  presets: [
    // https://github.com/vuejs/vue-cli/tree/master/packages/@vue/babel-preset-app
    '@vue/cli-plugin-babel/preset'
  ]
  // 注意：不要在此处启用 babel-plugin-dynamic-import-node。
  // 它会把 import() 编译成 require(变量)，webpack 无法推断目标目录，
  // 上下文会被错误绑定到本文件所在目录（src/store/modules），
  // 造成 src/store/modules/permission.js 里 loadView 的所有页面路径解析失败 → 菜单全部 404。
}
