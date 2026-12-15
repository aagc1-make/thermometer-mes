# =====================================================================
# 前端镜像：Node 构建 + Nginx 静态托管
# 构建上下文必须为仓库根目录：
#   docker build -f docker/frontend/Dockerfile -t ktg-mes-ui:3.8.2 .
# =====================================================================
FROM node:22-bookworm-slim AS build
WORKDIR /build
COPY ktg-mes-ui/package*.json ./
RUN --mount=type=cache,target=/root/.npm npm install --no-audit --no-fund
COPY ktg-mes-ui/ ./
ENV NODE_OPTIONS=--openssl-legacy-provider
RUN npm run build:prod

FROM nginx:1.27-alpine
ENV TZ=Asia/Shanghai
COPY docker/frontend/nginx.conf /etc/nginx/conf.d/default.conf
COPY --chmod=755 docker/frontend/25-mes-lb.sh /docker-entrypoint.d/25-mes-lb.sh
COPY --from=build /build/dist /usr/share/nginx/html
EXPOSE 80
