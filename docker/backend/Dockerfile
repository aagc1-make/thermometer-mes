# =====================================================================
# 后端镜像：多阶段构建（Maven 编译 + JRE 运行）
# 构建上下文必须为仓库根目录：
#   docker build -f docker/backend/Dockerfile -t ktg-mes-backend:3.8.2 .
# =====================================================================
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY backend/ktg-mes/ ./
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -Dmaven.test.skip=true -Dlombok.version=1.18.34 clean package

FROM eclipse-temurin:21-jre
ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8
WORKDIR /app
# 健康检查需要 curl（compose healthcheck 探 /mes/optimization/health）
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /build/ktg-admin/target/ktg-admin.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-jar", "/app/app.jar"]
