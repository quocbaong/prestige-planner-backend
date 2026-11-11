FROM node:20-alpine AS production-dependencies

WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --omit=dev

FROM node:20-alpine

WORKDIR /app
ENV NODE_ENV=production
ENV PORT=8080

RUN addgroup -S chat && adduser -S chat -G chat
COPY --from=production-dependencies --chown=chat:chat /app/node_modules ./node_modules
COPY --chown=chat:chat package.json ./package.json
COPY --chown=chat:chat src ./src
COPY --chown=chat:chat scripts ./scripts
COPY --chown=chat:chat migrations ./migrations

USER chat
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --retries=15 --start-period=10s CMD node -e "require('http').get('http://127.0.0.1:8080/actuator/health/readiness', response => process.exit(response.statusCode === 200 ? 0 : 1)).on('error', () => process.exit(1))"
CMD ["node", "src/server.js"]
