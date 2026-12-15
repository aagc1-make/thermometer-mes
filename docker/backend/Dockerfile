# =====================================================================
# 后端镜像：多阶段构建（Maven 编译 + JRE 运行）
# 构建上下文必须为仓库根目录：
#   docker build -f docker/backend/Dockerfile -t ktg-mes-backend:3.8.2 .
# =====================================================================
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY backend/ktg-mes/ ./
# 容器只打包仓库模板，实际连接参数由 Compose 注入，避免本机凭据进入镜像。
RUN cd ktg-admin/src/main/resources && cp application-druid.example.yml application-druid.yml
# COMP-01：将仓库内预置的 Log4j2 2.17.2 离线构件同步进 Maven 本地仓库，支持离线/弱网构建
RUN --mount=type=cache,target=/root/.m2 \
    mkdir -p /root/.m2/repository \
    && if [ -d /build/offline-m2 ]; then cp -rn /build/offline-m2/. /root/.m2/repository/ || cp -r /build/offline-m2/. /root/.m2/repository/; fi \
    && mvn -B -Dmaven.test.skip=true -Dlombok.version=1.18.34 clean package

FROM eclipse-temurin:21-jre
ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    JAVA_OPTS=""
WORKDIR /app
# 健康检查需要 curl（compose healthcheck 探 /mes/optimization/health）
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /app/jfr
COPY --from=build /build/ktg-admin/target/ktg-admin.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java -Dfile.encoding=UTF-8 ${JAVA_OPTS} -jar /app/app.jar"]
