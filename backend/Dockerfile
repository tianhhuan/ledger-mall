# syntax=docker/dockerfile:1.7
FROM maven:3.9-eclipse-temurin-21-alpine AS builder

ARG APP_MODULE=mall-app-b2b2c
WORKDIR /build

# Copy POM files first for better layer caching
COPY pom.xml ./pom.xml
COPY mall-core/pom.xml ./mall-core/pom.xml
COPY mall-payment-channels/pom.xml ./mall-payment-channels/pom.xml
COPY mall-extension/pom.xml ./mall-extension/pom.xml
COPY mall-b2c/pom.xml ./mall-b2c/pom.xml
COPY mall-b2b2c/pom.xml ./mall-b2b2c/pom.xml
COPY mall-app-b2c/pom.xml ./mall-app-b2c/pom.xml
COPY mall-app-b2b2c/pom.xml ./mall-app-b2b2c/pom.xml
COPY mall-itests/pom.xml ./mall-itests/pom.xml

# Copy source code
COPY mall-core/src ./mall-core/src
COPY mall-payment-channels/src ./mall-payment-channels/src
COPY mall-extension/src ./mall-extension/src
COPY mall-b2c/src ./mall-b2c/src
COPY mall-b2b2c/src ./mall-b2b2c/src
COPY mall-app-b2c/src ./mall-app-b2c/src
COPY mall-app-b2b2c/src ./mall-app-b2b2c/src

# Build the target FatJAR using the host local Maven repository (which includes io.adminplatform artifacts)
RUN case "${APP_MODULE}" in \
      mall-app-b2c|mall-app-b2b2c) ;; \
      *) echo "Invalid APP_MODULE: ${APP_MODULE} (expected mall-app-b2c or mall-app-b2b2c)" >&2; exit 1 ;; \
    esac
RUN --mount=type=bind,from=m2,target=/tmp/m2-host,readonly \
    mkdir -p /root/.m2/repository && \
    cp -a /tmp/m2-host/. /root/.m2/repository/ && \
    mvn -B -pl "${APP_MODULE}" -am package -DskipTests && \
    cp "/build/${APP_MODULE}/target/${APP_MODULE}-"*-all.jar /build/app.jar

FROM eclipse-temurin:21-jre-alpine AS runtime

RUN addgroup -S ledgermall && adduser -S -G ledgermall ledgermall \
    && apk add --no-cache curl

WORKDIR /app
COPY --from=builder /build/app.jar /app/app.jar
RUN mkdir -p /app/data/avatars \
    && chown root:ledgermall /app/app.jar && chmod 0440 /app/app.jar \
    && chown -R ledgermall:ledgermall /app/data/avatars

USER ledgermall

ENV HTTP_HOST=0.0.0.0 \
    HTTP_PORT=8080

EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=6 \
  CMD curl -fsS "http://127.0.0.1:${HTTP_PORT}/health/live" || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
