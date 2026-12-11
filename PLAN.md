# PLAN — сборка Personal Planner Agent

Источник продукта: `docs/SPEC-agent-personal-planner-mvp-v0.0.1.md` (короткий указатель — `SPEC.md`).
Контракты, которых должны придерживаться все этапы: `docs/CONTEXT.md`.
Стек менять нельзя: JVM Clojure, http-kit, Reitit, Muuntaja, PluMCP, SQLite, ClojureScript, shadow-cljs, Replicant, Tailwind. Без TypeScript, React, Svelte и Python.

Каждый воркер перед началом читает `SPEC.md`, `docs/CONTEXT.md` и этот файл. После задачи обновляет `docs/CONTEXT.md` (что реально появилось, как запустить тесты, ограничения) и отмечает здесь свои пункты `- [x]`. Не трогать `.env`, не коммитить `*.db` и секреты.

## Режим: личный прод

Сейчас это личный MVP одного человека. Инстанс в Dokploy — не публичный прод, а место, где владелец сразу проверяет изменения. Пока в этом файле не появится отдельная пометка, что продукт переведён в публичный режим:

- После зелёных проверок коммитить и пушить в `main` по умолчанию. Отдельного разрешения на push не ждать.
- Push в `main` запускает `.github/workflows/deploy.yml`: образ уходит в GHCR, вебхук Dokploy выкатывает его.
- Локальные ветки тоже пушить на `origin`, чтобы коммиты не оставались только на диске.
- `main` не беречь «на потом»: ломать его страшно только секретами и красными тестами, не самим фактом push.

Проверки перед коммитом кода: `clojure -M:test` зелёный, `npx shadow-cljs compile app` без ошибок (на JDK 21; локально допустим `npm run cljs:compile` на JDK 17).

## Этап 0. Планирование

- [x] Зафиксировать `PLAN.md` и начальный `docs/CONTEXT.md` (API, SQLite, `app-state`).
- [x] Развести противоречия SPEC и `.env.example` явными решениями в `docs/CONTEXT.md`.
- [x] Закоммитить план и контекст в `main`.

## Этап 1. Каркас, сборка и вход по паролю

Воркер делает только этот этап. Чужие секции роутов и вкладки UI не реализует.

- [x] `deps.edn` с алиасами `:test` и `:build`, `build.clj` (`uber`), Java 21.
- [x] `shadow-cljs.edn`: сборка `:app` → `public/js/main.js`, init `planner.ui.main/init`.
- [x] Tailwind: `package.json`, `tailwind.config.js`, `postcss.config.js`, `public/css/input.css`. Скрипт CSS, который пишет `public/css/output.css` (файл в `.gitignore`).
- [x] `src/planner/config.clj` — чтение переменных из `docs/CONTEXT.md` (раздел «Окружение»).
- [x] `src/planner/db.clj` + `resources/migrations/001_init.sql` — полная схема из `docs/CONTEXT.md`, применение при старте.
- [x] `src/planner/auth.clj` — cookie `planner_session`, проверка `APP_AUTH_SECRET`.
- [x] `src/planner/server.clj` — http-kit, порт `PORT` (3000), раздача `public/`, API.
- [x] `src/planner/routes.clj` — секции `stage-1` … `stage-4`, как в `docs/CONTEXT.md`. Чужие секции — заглушки `501 {:error {:code :not-implemented}}`.
- [x] `POST /api/login`, `POST /api/logout`, `GET /api/health` (без cookie), `GET /api/state`, `GET /api/events` (SSE: `hello` + периодический `ping`).
- [x] Минимальный Replicant: `public/index.html` (`#app`), `src/planner/ui/main.cljs` — форма входа и шапка «AI Planner» после входа. Тема пока только класс-заготовка.
- [x] Unit-тесты: здоровье без cookie; неверный пароль → 401; верный пароль ставит cookie; `/api/state` без cookie → 401; миграция создаёт все таблицы.
- [x] `Dockerfile`: OpenJDK 21, Node.js 22, pnpm/pnpx, `shadow-cljs release app`, `clojure -T:build uber`, `EXPOSE 3000`, каталог `/data`. Образ на этом этапе собирается. Smoke внутри Dokploy — этап 5.
- [x] `clojure -M:test` и `npx shadow-cljs compile app` зелёные. В `docs/CONTEXT.md` — список файлов и команда запуска.

Критерий: локальный запуск отдаёт страницу Replicant, закрытую паролем, и публичный `/api/health`.

## Этап 2. Google OAuth и PluMCP

Старт только после мержа этапа 1 в `main`. Ветка worktree, например `stage-2-mcp`.

- [x] Web OAuth: `GET /api/auth/google/login`, `GET /api/auth/google/callback`, `POST /api/auth/google/disconnect`, `GET /api/auth/google/status`.
- [x] Токены в таблице `google_credentials` и файл `GOOGLE_TOKENS_PATH`. Рестарт MCP-процессов после обновления токена.
- [x] PluMCP `0.4.0-alpha2`, STDIO: `pnpx -y @cocal/google-calendar-mcp` и `pnpx -y mcp-google-tasks`. JSON-модуль PluMCP — по README библиотеки, не выдумывать namespace.
- [x] Фильтр `tools/list`: белый список и ужатие описаний до одной фразы. Оценка токенов отфильтрованного JSON `< 600`. Имена тулов, которых нет у сервера, сопоставить и записать фактические имена в `docs/CONTEXT.md`. Новые мутирующие тулы не добавлять.
- [x] REST вкладок «Задачи» и «Календарь» из `docs/CONTEXT.md`. Прямое действие пользователя в UI вызывает MCP сразу; агентские мутации сюда не входят.
- [x] Тест сжатия MCP-схем на фикстуре `tools/list` (без живого Google).

Критерий: тесты фильтра зелёные. Живой Google проверяется вручную после OAuth и не блокирует коммит, если нет клиентских ключей.

## Этап 3. Timeweb, Jev, бюджет токенов, Approve

Старт только после мержа этапа 1 в `main`. Можно параллельно с этапами 2 и 4. Ветка `stage-3-agent`.

- [x] Клиент шлюза: `{TIMEWEB_AI_BASE_URL}/chat/completions` и `/audio/transcriptions` (без удвоения `/v1`). `GET /v1/models` шлюза цены не содержит.
- [x] Цены из `GET https://api.timeweb.cloud/api/v3/cloud-ai/models` с `TIMEWEB_CLOUD_TOKEN`. Ставки `parameter_values` (`cost_in`, `cost_out`, `cost_cache_read`, `cost_cache_write`) — рубли за токен; непустой `price_tiers` подменяет `cost_in`/`cost_out` по `above_context_tokens`. Не вызывать `/api/v1/cloud-ai/models`. Правило целиком — в `docs/CONTEXT.md`, раздел «Цены Timeweb».
- [x] Клиент цен вынесен в один файл `src/planner/ai/timeweb_prices.clj` (`planner.ai.timeweb-prices`), без зависимостей от остальных неймспейсов планировщика. Его можно скопировать в репозиторий сервиса-прослойки. Сам HTTP-сервис в репозиторий планировщика не добавлялся. Чат шлюза остаётся в `src/planner/ai/timeweb.clj`.
- [x] `jev-latest`: structured-ответ `intent` + `target_lists`, в расход пишутся только input-токены.
- [x] Бюджет уровней 0 / 1 / 2 и оценка `ceil(count(s) * 0.55)` ровно как в `docs/CONTEXT.md`.
- [x] `loop/recur`: модель возвращает `proposed_actions`, бэкенд пишет статус `pending`, мутаций Google из цикла нет.
- [x] `POST /api/chat` (SSE), `POST /api/actions/:id/approve`, `POST /api/actions/:id/reject`.
- [x] Учёт в `usage_events`. Тесты: 180 задач + 30 событий укладываются в лимит 3000; стоимость по фикстурной цене пишется в SQLite; цикл «сообщение → черновик → approve → вызов порта MCP» на моке, без сети.

Критерий: `clojure -M:test` зелёный на этих сценариях.

## Этап 4. Голос, четыре вкладки, PWA

Старт только после мержа этапа 1 в `main`. Параллельно с этапами 2 и 3. Ветка `stage-4-ui`.

- [x] Вкладки `Чат`, `Задачи`, `Календарь`, `Настройки` на Replicant + Tailwind в духе shadcn/ui. Нижний TabBar, верхний хедер.
- [x] Тема `dark` / `light` / `auto`: класс `dark` на `<html>`, `localStorage`, `prefers-color-scheme`.
- [x] `MediaRecorder` → `POST /api/transcribe` → правка текста до отправки. Эндпоинт транскрипции живёт здесь, даже если ключ шлюза пуст (тогда понятная ошибка).
- [x] Карточки `Approve`: поля редактируются, кнопки Approve и Отклонить.
- [x] SSE: подписка на `GET /api/events` и разбор потока `POST /api/chat`. Слияние delta — по правилу из `docs/CONTEXT.md`.
- [x] Сайдбар чатов, плашка истёкшего кэша с выбором «новый чат» / «продолжить».
- [x] `public/manifest.json`, иконки, `public/sw.js` (кэш оболочки).
- [x] `init` в `planner.ui.main` сохраняет монтирование в `#app`.

Критерий: `npx shadow-cljs compile app` без ошибок. Installability PWA и ручной микрофон — на этапе 5 в браузере.

## Этап 5. Склейка и Dokploy

Старт после мержа веток этапов 2, 3 и 4 в `main`.

- [x] Разрешить конфликты, не меняя контракты без правки `docs/CONTEXT.md`.
- [x] Соединить вкладки с живыми эндпоинтами, убрать оставшиеся `501`.
- [x] `clojure -M:test`, `clojure -M:dev -m shadow.cljs.devtools.cli compile app` (JDK 17). Образ собирает GitHub Actions. Локальный `docker build` на воркере не запускался. Правило push — в разделе «Режим: личный прод» выше: в `main` пушим по умолчанию, деплой идёт через `.github/workflows/deploy.yml`.
- [x] Сверить, что приложение читает каждую переменную из `.env.example`. Сам `.env.example` и `DEPLOY.md` не переписывать.
- [x] Дописать в `docs/CONTEXT.md` итог: как запустить, что осталось на ручную приёмку (кейсы А–В из SPEC).

Критерий: образ стартует, `/api/health` отвечает, страница входа открывается.

## Порядок оркестрации

1. Этап 0 в `main` (этот коммит).
2. Один воркер этапа 1 в worktree. Оркестратор мержит в `main` после зелёных проверок.
3. Три воркера этапов 2, 3 и 4 параллельно, каждый в своём worktree от обновлённого `main`.
4. Мерж трёх веток, затем воркер этапа 5.

Вопрос воркера оркестратор сразу передаёт владельцу и не отвечает догадкой.

## Бэклог

- [ ] Пачка коротких задач — одна карточка Approve. Если в сообщении несколько задач и текст каждой целиком помещается в заголовок, агент не открывает отдельное окно на каждую. Одна карточка «добавить N задач»: внутри список так, как задачи появятся в бэклоге, одна кнопка подтверждения. Длинные задачи по-прежнему можно делить на заголовок и описание.
- [ ] Чат: в списке явно выделен текущий. Названия часто одинаковые («Новый чат»), без выделения непонятно, где мы.
- [ ] Чат: когда кэш протух, показать выбор «новый чат» или «продолжить» и выполнить его. Не подменять этот выбор глухой ошибкой. Новый чат сразу становится текущим.
