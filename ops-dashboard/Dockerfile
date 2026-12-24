# syntax=docker/dockerfile:1.7
# M14: the dashboard as a container. Stage 1 builds the static files; stage 2 serves them with nginx, which also
# forwards /api to recon-service (the same job the Vite dev proxy does in development).
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
# Optional proxy CA as a build secret (empty in CI and on a normal machine).
RUN --mount=type=secret,id=ca,required=false \
    if [ -s /run/secrets/ca ]; then export NODE_EXTRA_CA_CERTS=/run/secrets/ca; fi; npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginx:1.29-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
