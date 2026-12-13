# =====================================================================
# OPS-04/05 JFR 火焰图采集 Sidecar（基于 JDK 21，按需随 profiler profile 启动）
# 使用方式：
#   docker compose --profile profiler run --rm profiler 30 mes-cpu
# 输出目录：宿主机 ./perf/jfr/（含 .jfr / .folded / -flamegraph.html / -hotspots.md）
# =====================================================================
FROM eclipse-temurin:21-jdk
ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8
WORKDIR /opt/profiler
COPY docker/profiler/JfrFlameGraphGenerator.java /opt/profiler/JfrFlameGraphGenerator.java
COPY docker/profiler/capture-jfr.sh /opt/profiler/capture-jfr.sh
RUN sed -i 's/\r$//' /opt/profiler/capture-jfr.sh \
    && chmod +x /opt/profiler/capture-jfr.sh \
    && javac -encoding UTF-8 /opt/profiler/JfrFlameGraphGenerator.java
ENTRYPOINT ["/opt/profiler/capture-jfr.sh"]
CMD ["30", "mes-profile"]
