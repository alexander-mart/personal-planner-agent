# CONTEXT — контракты Personal Planner Agent

Ниже — контракт, от которого не отходят этапы 1–5. Если реализация вынуждена от него отойти, воркер останавливается и спрашивает оркестратора.

Спецификация: `docs/SPEC-agent-personal-planner-mvp-v0.0.1.md`. План: `PLAN.md`.

## Решения по расхождениям

| Тема | В тексте SPEC | Что делаем |
| --- | --- | --- |
| Файл SQLite | `/data/planner.db` | Только `DB_PATH`. В `.env.example` это `/data/app.db`. |
| Файл токенов Google | `/data/google-oauth.json` | Только `GOOGLE_TOKENS_PATH` (`/data/google-tokens.json`). |
| Лимит контекста | пример `3000` | Прод-значение — `MAX_CONTEXT_TOKENS` из env (`16000`). Число `3000` — фикстура теста уровня 2, его подставляют в тесте, а не в проде. |
| Redirect URI | путь `/api/auth/google/callback` | Если `GOOGLE_REDIRECT_URI` уже содержит этот путь — использовать как есть. Если это только origin (как в `.env.example`) — дописать `/api/auth/google/callback`. |
| Scopes | URL в SPEC обрезаны | `https://www.googleapis.com/auth/calendar` и `https://www.googleapis.com/auth/tasks` (как в `DEPLOY.md`). |
| Цены моделей | `cost_in` / `cost_out` внутри `GET /v1/models` шлюза | Цены не брать оттуда и не ходить в устаревший `GET /api/v1/cloud-ai/models`. Источник — каталог v3, см. раздел «Цены Timeweb». |

Прямые кнопки вкладок «Задачи» и «Календарь» — это уже подтверждение человека: REST сразу вызывает MCP. Цикл агента мутации не вызывает, только пишет `proposed_actions` со статусом `pending`.

## Окружение

Читать из процесса (файл `.env` подхватывает локальный запуск через простой парсер в `planner.config/load-config`; в образ переменные приходят снаружи). Имена только из `.env.example`:

- `PORT` — HTTP, по умолчанию `3000`.
- `APP_ENV` — `production` или `development`.
- `APP_BASE_URL` — origin без завершающего слэша.
- `APP_AUTH_SECRET` — пароль единственного пользователя.
- `DATA_DIR` — каталог данных, по умолчанию `/data`. Создавать при старте.
- `DB_PATH` — файл SQLite, по умолчанию `/data/app.db`.
- `GOOGLE_TOKENS_PATH` — JSON для дочерних MCP, по умолчанию `/data/google-tokens.json`.
- `TIMEWEB_AI_BASE_URL` — уже включает `/v1`. Запросы: `{base}/models`, `{base}/chat/completions`, `{base}/audio/transcriptions`. Слэш на конце отрезать, второй `/v1` не добавлять.
- `TIMEWEB_AI_API_KEY` — заголовок `Authorization: Bearer …` только для шлюза `api.timeweb.ai`.
- `TIMEWEB_CLOUD_TOKEN` — read-only токен Cloud API. Заголовок `Authorization: Bearer …` только для `GET https://api.timeweb.cloud/api/v3/cloud-ai/models`. Этап 3 кладёт его в `:timeweb-cloud-token` внутри `planner.config/load-config`. В шлюз этот токен не отправлять.
- `DEFAULT_LLM_MODEL` — модель планировщика, пока в `settings.llm_model` пусто.
- `STT_MODEL` — модель речи, пока в `settings.stt_model` пусто.
- `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `GOOGLE_REDIRECT_URI`.
- `CACHE_TTL_SEC` — по умолчанию `300`.
- `MAX_CONTEXT_TOKENS` — по умолчанию `16000`.
- `MAX_TOOL_CALLS_PER_TURN` — по умолчанию `8` (только read-only вызовы внутри `loop/recur`).

`.env.example` и `DEPLOY.md` не редактировать.

## Схема SQLite

Миграция `resources/migrations/001_init.sql` применяется на этапе 1 целиком, чтобы параллельные ветки не правили один и тот же файл. Новые миграции — только если контракт меняется. Время — текст ISO-8601 UTC. Идентификаторы — UUID-строки. Включить `PRAGMA foreign_keys = ON`.

```sql
CREATE TABLE schema_migrations (
  version TEXT PRIMARY KEY,
  applied_at TEXT NOT NULL
);

CREATE TABLE settings (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);

CREATE TABLE google_credentials (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  access_token TEXT,
  refresh_token TEXT,
  expires_at INTEGER,
  email TEXT,
  scope TEXT,
  updated_at TEXT NOT NULL
);

CREATE TABLE chats (
  id TEXT PRIMARY KEY,
  title TEXT NOT NULL DEFAULT 'Новый чат',
  created_at TEXT NOT NULL,
  last_active_at TEXT NOT NULL
);

CREATE TABLE messages (
  id TEXT PRIMARY KEY,
  chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK (role IN ('user', 'assistant', 'system')),
  content TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX idx_messages_chat ON messages(chat_id, created_at);

CREATE TABLE proposed_actions (
  id TEXT PRIMARY KEY,
  chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
  message_id TEXT REFERENCES messages(id),
  status TEXT NOT NULL CHECK (status IN ('pending', 'approved', 'rejected', 'failed')),
  domain TEXT NOT NULL CHECK (domain IN ('calendar', 'tasks')),
  title TEXT NOT NULL,
  fields_json TEXT NOT NULL,
  tool_name TEXT NOT NULL,
  tool_args_json TEXT NOT NULL,
  error TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_actions_chat ON proposed_actions(chat_id, status);

CREATE TABLE usage_events (
  id TEXT PRIMARY KEY,
  created_at TEXT NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('stt', 'jev', 'llm')),
  model TEXT NOT NULL,
  input_tokens INTEGER NOT NULL DEFAULT 0,
  output_tokens INTEGER NOT NULL DEFAULT 0,
  audio_seconds REAL,
  cost_rub REAL NOT NULL DEFAULT 0,
  chat_id TEXT REFERENCES chats(id) ON DELETE SET NULL
);
CREATE INDEX idx_usage_created ON usage_events(created_at);

CREATE TABLE context_cache (
  chat_id TEXT PRIMARY KEY REFERENCES chats(id) ON DELETE CASCADE,
  level INTEGER NOT NULL CHECK (level IN (0, 1, 2)),
  intent TEXT,
  target_lists_json TEXT NOT NULL DEFAULT '[]',
  estimated_tokens INTEGER NOT NULL DEFAULT 0,
  updated_at TEXT NOT NULL
);
```

Начальные ключи `settings` (пустая строка = взять env): `llm_model`, `stt_model`, `max_context_tokens`, `cache_ttl_sec`.

`fields_json` — вектор карт `{:key keyword-или-строка :label строка :value строка}`. `tool_args_json` — карта аргументов MCP. При Approve отредактированные `fields` затирают одноимённые ключи в `tool_args`.

Файл `GOOGLE_TOKENS_PATH` перезаписывается при каждом сохранении строки `google_credentials`. Для `@cocal/google-calendar-mcp` туда пишется multi-account `tokens.json` (аккаунт `normal`):

```json
{
  "normal": {
    "access_token": "...",
    "refresh_token": "...",
    "token_type": "Bearer",
    "scope": "https://www.googleapis.com/auth/calendar https://www.googleapis.com/auth/tasks",
    "expiry_date": 1760000000000
  }
}
```

(`expiry_date` — миллисекунды Unix, как в google-calendar-mcp.) Процессу календаря также передаётся `GOOGLE_CALENDAR_MCP_TOKEN_PATH` = `GOOGLE_TOKENS_PATH` и `GOOGLE_OAUTH_CREDENTIALS` = `{DATA_DIR}/google-oauth-client.json` (Web OAuth client из env: `client_id`, `client_secret`, redirect `{GOOGLE_REDIRECT_URI}/api/auth/google/callback`). Для `mcp-google-tasks` — env `GOOGLE_TASKS_CLIENT_ID`, `GOOGLE_TASKS_CLIENT_SECRET`, `GOOGLE_TASKS_REFRESH_TOKEN`, `GOOGLE_TASKS_ACCESS_TOKEN`.

## HTTP API

Тела и ответы — EDN (`application/edn`) и JSON (`application/json`), Muuntaja выбирает по `Content-Type` / `Accept`. Браузер шлёт EDN. Ошибка:

```edn
{:error {:code :unauthorized :message "кратко"}}
```

Коды: `400` валидация, `401` нет или плохая cookie, `404` нет сущности, `409` конфликт состояния, `501` секция ещё не сделана, `502` шлюз или MCP.

Cookie сессии: имя `planner_session`. Значение — `expiry-epoch "." hex(hmac-sha256(expiry, APP_AUTH_SECRET))`. `HttpOnly`, `SameSite=Strict`, `Path=/`, `Max-Age=2592000`. `Secure` только если запрос пришёл по HTTPS или `APP_BASE_URL` начинается с `https`. На `http://localhost` флаг `Secure` выключен, иначе вход с компьютера разработки не сохранится.

Публичные маршруты: `GET /api/health`, `POST /api/login`, статика `public/`. Остальное требует валидную cookie.

Секции в `src/planner/routes.clj`. Воркер правит только свою.

### stage-1

- `GET /api/health` → `200 {:status "ok"}`. Без cookie.
- `POST /api/login` тело `{:password "..."}` → `204` и `Set-Cookie`, либо `401`.
- `POST /api/logout` → `204` и сброс cookie.
- `GET /api/state` → полный снимок `app-state` (см. ниже). Поля чужих этапов — пустые значения по умолчанию.
- `GET /api/events` → `text/event-stream`. Сразу событие `hello` с тем же снимком, затем `ping` не реже чем раз в 15 секунд. Комментарий SSE `: ping` допустим как keepalive http-kit.

### stage-2

- `GET /api/auth/google/login` → `302` на Google.
- `GET /api/auth/google/callback` → обмен кода, запись токенов, редирект на `/`.
- `GET /api/auth/google/status` → `{:connected? bool :email string-или-nil}`.
- `POST /api/auth/google/disconnect` → удалить строку токенов и файл, остановить MCP, `204`.
- `GET /api/tasklists` → `{:items [{:id :title}]}`.
- `GET /api/tasks` query `list-id` (нет или `all` — все списки) → `{:items [{:id :list-id :list-title :title :notes :due :status}]}`. `status` — `:needs-action` или `:completed`. `due` — `yyyy-mm-dd` или nil (у Tasks API нет времени суток).
- `POST /api/tasks` тело `{:list-id :title :notes :due}` → созданная задача. Это действие человека.
- `PATCH /api/tasks/:id` тело с изменяемыми полями.
- `POST /api/tasks/:id/complete`.
- `GET /api/calendar` query `from`, `to` (ISO date) → `{:days [{:date :items [{:id :summary :start :end :location :description}]}]}`.

### stage-3

- `GET /api/models` → `{:llm [{:id :cost-in :cost-out :cost-cache-read :cost-cache-write}] :stt [{:id :cost-in :cost-out :unit}]}`. `id` — это `model_name` каталога (как в шлюзе, например `openai/gpt-4o-mini`). `:unit` для речи всегда `:token`. Ставки — рубли за один токен на базовом пороге (без выбора ступени `price_tiers`). Модели с `is_stopped: true` не отдавать. Типы: в `:llm` — `llm` и `hosted-llm`, в `:stt` — `stt` и `hosted-stt`. Список STT отсортирован по `cost_in` по возрастанию.
- `GET /api/settings` / `PUT /api/settings` тело `{:llm-model :stt-model :max-context-tokens :cache-ttl-sec}`.
- `GET /api/usage` → `{:today {:rub :stt-rub :llm-rub :jev-rub :tokens} :month {:rub :tokens}}`.
- `POST /api/usage/reset` → удалить `usage_events`, `204`.
- `GET /api/chats` → `{:items [{:id :title :last-active-at}]}`.
- `POST /api/chats` тело `{:title}` (title необязателен) → созданный чат.
- `POST /api/chat` тело `{:chat-id :text :on-cache-expired}`. `on-cache-expired` — `:new-chat` или `:continue`, либо поле отсутствует.
  - Если `now - last_active_at >= CACHE_TTL_SEC` и поля нет → `409 {:error {:code :cache-expired :chat-id ...}}`.
  - `:new-chat` — новый чат, история в промпт не кладётся, вместо неё свежий срез календаря и задач.
  - `:continue` — последние 20 сообщений этого чата.
  - Ответ — `text/event-stream`, события ниже.
- `POST /api/actions/:id/approve` тело `{:fields [..]}` (необязательно). Уже не `pending` → `409`. Успех → статус `approved` и `200` с карточкой. Ошибка MCP → статус `failed`, `502`.
- `POST /api/actions/:id/reject` → статус `rejected`, `200`.

События SSE `POST /api/chat` (поле `data` — одна строка EDN):

- `status` — `{:phase :routing|:context|:model}`
- `message` — сообщение ассистента `{:id :role :content}`
- `action` — одна карточка `proposed_action`
- `usage` — `{:source :model :cost-rub :input-tokens :output-tokens}`
- `cache` — `{:active? :expired? :level :estimated-tokens :ttl-remaining-sec}`
- `delta` — частичный `app-state`
- `done` — `{}`
- `error` — `{:code :message}`

`GET /api/events` после этапа 3 дополнительно шлёт `delta` на approve/reject и на запись usage, чтобы другие вкладки обновлялись.

### stage-4

- `POST /api/transcribe` — `multipart/form-data`, поле файла `audio` (webm или ogg), необязательное поле `model`. Ответ `{:text :model :cost-rub :input-tokens :output-tokens}`.

Заглушка этапа 1 для ещё не сделанного маршрута: `501 {:error {:code :not-implemented :message "stage-N"}}`.

## app-state

Один атом на клиенте. `GET /api/state` и событие `hello` отдают эту карту. Ключи — кейворды.

```edn
{:view :chat
 :theme :auto
 :auth {:logged-in? true}
 :google {:connected? false :email nil}
 :cache {:active? false :expired? false :ttl-remaining-sec 0
         :level 0 :estimated-tokens 0}
 :chats {:items [] :active-id nil :sidebar-open? false}
 :messages []
 :composer {:text "" :recording? false :recording-sec 0
            :stt-model nil :stt-models [] :llm-model nil}
 :actions []
 :tasks {:lists [] :active-list-id :all :items [] :loading? false :error nil}
 :calendar {:view :today :days []}
 :settings {:llm-model ""
            :stt-model ""
            :max-context-tokens 16000
            :cache-ttl-sec 300
            :usage {:today {:rub 0.0 :stt-rub 0.0 :llm-rub 0.0 :jev-rub 0.0 :tokens 0}
                    :month {:rub 0.0 :tokens 0}}}
 :sse {:connected? false}
 :error nil}
```

`:view` — `:chat`, `:tasks`, `:calendar`, `:settings`. `:theme` — `:dark`, `:light`, `:auto` (живёт в `localStorage`, сервер его не хранит; в снимке всегда `:auto`, клиент после `hello` подставляет локальное). `:calendar :view` — `:today` или `:week`.

Слияние `delta`: вложенные карты сливаются рекурсивно, скаляры и векторы заменяются целиком. Ключ со значением `nil` удаляет этот ключ. Пример: `{:composer {:text "молоко"}}` меняет только текст, не затирая `:recording?`.

Карточка в `:actions`:

```edn
{:id "uuid"
 :status :pending
 :domain :calendar
 :title "Перенос встречи"
 :fields [{:key :summary :label "Название" :value "Созвон"}
          {:key :start :label "Начало" :value "2026-12-06T15:00"}
          {:key :end :label "Конец" :value "2026-12-06T16:00"}]
 :tool-name "update_event"
 :tool-args {:eventId "..." :summary "Созвон"}
 :error nil}
```

`:status` — `:pending`, `:approved`, `:rejected`, `:failed`. `:domain` — `:calendar` или `:tasks`.

## Агент, бюджет, MCP

Оценка длины для бюджета (не для биллинга): `(long (Math/ceil (* (count s) 0.55)))`.

Уровень выбирается до основного вызова LLM.

- Уровень 0, если оценка среза (события на 7 дней с `summary`, `description`, `location`, `start`, `end` и все открытые задачи со списками, заголовками, заметками и сроками) `<= MAX_CONTEXT_TOKENS`.
- Уровень 1 иначе: `jev-latest` получает текст пользователя и названия списков. Ответ строго `{:intent :create_task|:move_event|:plan_day|:query :target-lists ["имя"]}`. В промпт попадают задачи только этих списков (1–2). У событий остаются `start`, `end`, `summary`.
- Уровень 2, если после уровня 1 всё ещё больше лимита: календарь как строки `yyyy-mm-dd HH:mm-HH:mm [Занято]`, задачи — заголовок и срок без `notes`. Детали модель может добрать read-only тулом `get_task`.

Тест «180 задач» фиксирует лимит `3000`: 12 списков × 15 задач и 30 событий. Итоговый промпт обязан быть `<= 3000` по этой оценке.

Биллинг считает рубли из ставок каталога и счётчиков токенов ответа шлюза, не из `/v1/models`.

```
cost_rub = input * cost_in
         + output * cost_out
         + cache_read * cost_cache_read
         + cache_write * cost_cache_write
```

Ставки — рубли за токен. Нет ставки или нет счётчика — это слагаемое `0`. Для `jev` `output`, `cache_read` и `cache_write` всегда `0`, даже если шлюз их прислал. Если шлюз не прислал usage — записать оценённые токены и `cost_rub` `0`.

## Цены Timeweb

- Не использовать `GET https://api.timeweb.ai/v1/models` как источник цен (там нет полей стоимости). Список id шлюза этим запросом получать можно, но цены с него не читать.
- Не использовать `GET https://api.timeweb.cloud/api/v1/cloud-ai/models` — схема устарела.
- Цены: `GET https://api.timeweb.cloud/api/v3/cloud-ai/models` с `Authorization: Bearer TIMEWEB_CLOUD_TOKEN`. Код этого запроса — целиком `src/planner/ai/timeweb_prices.clj`. Шлюз чата (`TIMEWEB_AI_BASE_URL`, `TIMEWEB_AI_API_KEY`) в этом файле не используется.
- Модель шлюза сопоставляется полю `model_name` (`openai/gpt-4o`, `jev-latest`, `openai/gpt-4o-mini-transcribe`).
- Базовые ставки — числа в `models[].parameter_values`: `cost_in`, `cost_out`, `cost_cache_read`, `cost_cache_write`. Это рубли за один токен.
- Если `price_tiers` не пустой, `cost_in` и `cost_out` берутся из ступени с наибольшим `above_context_tokens`, который всё ещё не больше числа входных токенов этого запроса. Нет такой ступени — остаются ставки `parameter_values`. Поля кэша ступени не переопределяют.
- Пример ступени: `{"above_context_tokens": 272000, "cost_in": 0.00054, "cost_out": 0.00162}`.
- В тесте стоимости фикстура повторяет этот JSON, без сети и без живого токена.

Белый список тулов: `list_events`, `create_event`, `update_event`, `list_tasklists`, `list_tasks`, `create_task`, `update_task`, `complete_task`, плюс read-only `get_task`. Описания параметров после фильтра — одна короткая фраза. Оценка токенов всего отфильтрованного JSON `< 600`. Вызов идёт по имени MCP.

| имя SPEC | имя MCP |
| --- | --- |
| `list_events` | `list-events` |
| `create_event` | `create-event` |
| `update_event` | `update-event` |
| `list_tasklists` | `list_tasklists` |
| `list_tasks` | `list_tasks` |
| `create_task` | `create_task` |
| `update_task` | `update_task` |
| `complete_task` | `complete_task` |
| `get_task` | `get_task` |

Зависимость клиента: `io.github.plumce/plumcp.core {:mvn/version "0.4.0-alpha2"}` и один JSON-модуль `io.github.plumce/plumcp.core-json-datajson {:mvn/version "0.4.0-alpha2"}` (namespace `plumcp.core.util.json`). STDIO: `plumcp.core.client.stdio-client-transport/run-command` с `:command-tokens`, клиент `plumcp.core.api.mcp-client/make-client`. Команды процессов: `["pnpx" "-y" "@cocal/google-calendar-mcp" "start"]` и `["pnpx" "-y" "mcp-google-tasks"]`. **PluMCP 0.4 на JVM требует JDK 21+** (virtual threads); на JDK 17 проходят unit-тесты без живого MCP, вызовы MCP упадут с явной ошибкой.

Системный промпт запрещает модели вызывать мутирующие тулы. Она возвращает черновики, бэкенд их валидирует и сохраняет. `callTool` на запись выполняет только `approve`.

`MAX_TOOL_CALLS_PER_TURN` ограничивает read-only вызовы одного хода. По достижении лимита цикл отвечает текстом без новых вызовов.

## Каркас кода

Пакет `planner.*`.

- `src/planner/config.clj`, `db.clj`, `auth.clj`, `server.clj`, `routes.clj` — этап 1.
- `src/planner/google/oauth.clj`, `src/planner/mcp/client.clj`, `src/planner/mcp/filter.clj`, `src/planner/api/tasks.clj`, `src/planner/api/calendar.clj` — этап 2.
- `src/planner/ai/timeweb.clj` — только AI Gateway (`chat/completions`, разбор `usage` из ответа шлюза).
- `src/planner/ai/timeweb_prices.clj` — только цены Cloud API. Неймспейс `planner.ai.timeweb-prices`. Других неймспейсов планировщика не требует: файл можно скопировать в репозиторий сервиса цен и поменять строку `ns`, если путь другой. HTTP-сервер в файл не входит. Снаружи: `fetch-cloud-catalog-result`, затем `catalog-api-models`.
- `jev.clj`, `budget.clj`, `loop.clj`, `usage.clj`, `src/planner/api/chat.clj`, `actions.clj` — этап 3. `usage.clj` берёт ставки из `timeweb-prices`, счётчики токенов — из ответа шлюза.
- `src/planner/api/transcribe.clj`, `src/planner/ui/**` — этап 4 (этап 1 создаёт только `src/planner/ui/main.cljs`).

Фронт монтируется в `#app`. Сборка: `public/js/main.js`. Стили: исходник `public/css/input.css`, результат `public/css/output.css` не коммитить.

Тесты этапа 1: `test/planner/auth_test.clj`, `test/planner/db_test.clj`. Этап 2: `test/planner/mcp/filter_test.clj`. Этап 3: `test/planner/ai/budget_test.clj`, `usage_test.clj`, `actions_test.clj`.

### Запуск и проверки (этап 1)

```bash
clojure -M:test
npm install --legacy-peer-deps && npm run css:build
# JDK 21: npx shadow-cljs compile app; JDK 17: npm run cljs:compile
clojure -M:dev -m shadow.cljs.devtools.cli compile app
export DATA_DIR=./data DB_PATH=./data/app.db APP_AUTH_SECRET=your_secret
mkdir -p data && clojure -M -m planner.server
```

## Что уже реализовано

Этапы 1–5 (склейка в worktree этапа 5):

- **Сервер:** `planner.server/create-app` по умолчанию подставляет `planner.mcp.client/live-port` (STDIO PluMCP через `call-tool!` / `list-all-tools` + `filter/filter-tools`). Тесты передают `{:mcp-port …}` в `create-app` и не трогают STDIO. `noop-port` остаётся для явной подмены.
- **Маршруты:** все секции stage-1…4 подключены; заглушек `501` в роутере нет.
- **Транскрипция:** `POST /api/transcribe` при успехе шлюза считает `cost-rub` через каталог v3 (`catalog-ref` + `usage/record-from-gateway!`), если каталог загружен; без `TIMEWEB_AI_API_KEY` — `502` `{:code :gateway-unconfigured}`.
- **Цены:** загрузка каталога и ставки — `planner.ai.timeweb-prices` (`src/planner/ai/timeweb_prices.clj`). Чат шлюза — `planner.ai.timeweb`.
- **Чат:** истёкший кэш без `on-cache-expired` → HTTP `409` `{:code :cache-expired}` (UI показывает баннер выбора).
- **UI:** четыре вкладки ходят в реальные API; сообщения об ошибках без отсылок к «этапам».
- **Сборка:** `npm run css:build` → `public/css/output.css` (в `.gitignore`, не коммитить). CLJS: `clojure -M:dev -m shadow.cljs.devtools.cli compile app` на JDK 17.

Образ Docker на хосте воркера не собирать. Push в `main` сам запускает `.github/workflows/deploy.yml` (GHCR и вебхук Dokploy). Это личный инстанс владельца, пушить в `main` нужно по умолчанию — правило целиком в `PLAN.md`, раздел «Режим: личный прод».

### Запуск (локально)

```bash
clojure -M:test
npm install --legacy-peer-deps && npm run css:build
clojure -M:dev -m shadow.cljs.devtools.cli compile app   # JDK 17; на JDK 21 допустимо npx shadow-cljs compile app
export DATA_DIR=./data DB_PATH=./data/app.db APP_AUTH_SECRET=your_secret
# опционально: ключи Google, Timeweb — см. .env.example
mkdir -p data && clojure -M -m planner.server
```

Для **живого MCP и Google** нужен **JDK 21+** в рантайме сервера. На JDK 17 unit-тесты зелёные; при первом реальном вызове PluMCP — `ex-info` «PluMCP требует JDK 21+».

### Ручная приёмка (кейсы А–В из SPEC)

| Кейс | Что проверить |
| --- | --- |
| **А** | Вход по паролю, OAuth Google, вкладки «Задачи»/«Календарь» — прямой REST→MCP; чат — черновики и Approve→MCP; STT в чате; PWA install + offline-оболочка. |
| **Б** | Dokploy: образ из GitHub Actions, env из `.env.example`, volume `/data`, `GET /api/health`, HTTPS + cookie. |

Образ не собирать на `pc`. Smoke в Dokploy происходит сам после push в `main`.

## Следующий шаг

Склейка уже в `main`. Дальше — бэклог в `PLAN.md`: одна карточка Approve на пачку коротких задач, выделение текущего чата, нормальный выбор при протухшем кэше. Живой MCP — на JDK 21. Голос владелец ещё не проверял.
