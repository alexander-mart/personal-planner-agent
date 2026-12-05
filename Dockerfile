FROM eclipse-temurin:21-jdk-jammy AS build

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && curl -fsSL https://deb.nodesource.com/setup_22.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && curl -fsSL -o /tmp/linux-install.sh https://github.com/clojure/brew-install/releases/download/1.12.8.1686/linux-install.sh \
    && bash /tmp/linux-install.sh --version 1.12.8.1686 \
    && rm /tmp/linux-install.sh \
    && apt-get clean \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY deps.edn build.clj shadow-cljs.edn package.json package-lock.json* pnpm-lock.yaml* ./
COPY tailwind.config.js postcss.config.js ./
COPY src ./src
COPY resources ./resources
COPY public ./public

ENV CI=true

RUN npm install \
    && npm run css:build \
    && clojure -M:dev -m shadow.cljs.devtools.cli release app \
    && clojure -T:build uber

FROM eclipse-temurin:21-jre-alpine AS runtime

RUN apk add --no-cache sqlite nodejs npm

ENV NPM_CONFIG_CACHE=/tmp/npm-cache
ENV npm_config_update_notifier=false

WORKDIR /app

COPY --from=build /app/target/planner.jar target/planner.jar
COPY --from=build /app/public public/

ENV PORT=3000
EXPOSE 3000

RUN mkdir -p /data
VOLUME ["/data"]

CMD ["java", "-jar", "target/planner.jar"]