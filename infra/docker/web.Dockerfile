# syntax=docker/dockerfile:1
FROM node:22-bookworm-slim AS build
WORKDIR /app
COPY web/package*.json ./
RUN --mount=type=cache,id=forgeflow-npm,target=/root/.npm,sharing=locked npm ci
COPY web/ ./
ARG VITE_ENABLE_PLATING_MOBILE=false
ARG VITE_ENABLE_PLATING_MOBILE_HOME=
ENV VITE_ENABLE_PLATING_MOBILE=$VITE_ENABLE_PLATING_MOBILE \
    VITE_ENABLE_PLATING_MOBILE_HOME=$VITE_ENABLE_PLATING_MOBILE_HOME \
    VITE_API_BASE_URL=/prod-api \
    VITE_ENABLE_BATCH_PROGRESS=true \
    VITE_ENABLE_PROGRESS_IMAGES=true
RUN npm run build:prod

FROM nginx:1.28-alpine
COPY infra/docker/web.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist/ /usr/share/nginx/html/
