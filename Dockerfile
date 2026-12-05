FROM eclipse-temurin:21-jdk-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && curl -fsSL https://deb.nodesource.com/setup_22.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && npm install -g pnpm \
    && apt-get clean \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY deps.edn build.clj shadow-cljs.edn package.json package-lock.json* pnpm-lock.yaml* ./
COPY tailwind.config.js postcss.config.js ./
COPY src ./src
COPY resources ./resources
COPY public ./public

RUN npm install \
    && npm run css:build \
    && npx shadow-cljs release app \
    && clojure -T:build uber

ENV PORT=3000
EXPOSE 3000

RUN mkdir -p /data
VOLUME ["/data"]

CMD ["java", "-jar", "target/planner.jar"]