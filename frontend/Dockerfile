# syntax=docker/dockerfile:1.7
FROM node:22-alpine AS builder

ARG VITE_ENABLE_MOCK_PAY=false
WORKDIR /build

COPY frontend/package.json frontend/package-lock.json ./
COPY frontend/packages/mall-api/package.json ./packages/mall-api/package.json
COPY frontend/packages/mall-ui/package.json ./packages/mall-ui/package.json
COPY frontend/apps/admin/package.json ./apps/admin/package.json
COPY frontend/apps/merchant/package.json ./apps/merchant/package.json
COPY frontend/apps/storefront/package.json ./apps/storefront/package.json

RUN npm ci --ignore-scripts

COPY frontend/ ./

RUN VITE_BASE_PATH=/admin/ npm run build:admin && \
    VITE_BASE_PATH=/merchant/ npm run build:merchant && \
    VITE_BASE_PATH=/ VITE_ENABLE_MOCK_PAY="${VITE_ENABLE_MOCK_PAY}" npm run build:storefront

FROM nginx:1.27-alpine AS runtime

COPY --from=builder /build/apps/admin/dist /var/www/ledgermall/apps/admin/dist
COPY --from=builder /build/apps/merchant/dist /var/www/ledgermall/apps/merchant/dist
COPY --from=builder /build/apps/storefront/dist /var/www/ledgermall/apps/storefront/dist
COPY deploy/nginx.conf.example /etc/nginx/templates/default.conf.template

# Adapt nginx.conf.example for unprivileged container execution on port 8080
RUN sed -i 's/listen 80;/listen 8080;/g' /etc/nginx/templates/default.conf.template && \
    sed -i 's/127\.0\.0\.1:8080/${API_UPSTREAM}/g' /etc/nginx/templates/default.conf.template && \
    sed -i 's,pid .*/nginx.pid;,pid /tmp/nginx.pid;,g' /etc/nginx/nginx.conf && \
    sed -i '/^user /d' /etc/nginx/nginx.conf && \
    chown -R nginx:nginx /var/www/ledgermall /var/cache/nginx /var/log/nginx /etc/nginx/conf.d /etc/nginx/templates

ENV API_UPSTREAM=127.0.0.1:8080 \
    NGINX_ENVSUBST_FILTER=API_UPSTREAM

USER nginx

EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/health/live || exit 1
