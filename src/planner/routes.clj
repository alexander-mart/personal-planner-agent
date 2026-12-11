(ns planner.routes
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [muuntaja.core :as m]
            [muuntaja.middleware :as muuntaja-mw]
            [org.httpkit.server :refer [with-channel send! open?]]
            [planner.ai.timeweb-prices :as prices]
            [planner.ai.usage :as usage]
            [planner.api.actions :as actions-api]
            [planner.api.calendar :as calendar-api]
            [planner.api.chat :as chat-api]
            [planner.api.google-auth :as google-auth]
            [planner.api.tasks :as tasks-api]
            [planner.api.transcribe :as transcribe]
            [planner.auth :as auth]
            [planner.db :as db]
            [planner.events :as events]
            [planner.state :as state]
            [planner.store :as store]
            [ring.middleware.multipart-params :refer [wrap-multipart-params]]
            [reitit.ring :as ring]
            [ring.middleware.cookies :refer [wrap-cookies]]
            [ring.middleware.params :refer [wrap-params]]
            [ring.util.response :refer [response status content-type]])
  (:import [java.util.concurrent TimeUnit]))

(defn muuntaja-instance []
  (m/create m/default-options))

(defn- unauthorized []
  (status {:body {:error {:code :unauthorized :message "нет сессии"}}} 401))

(defn- no-content []
  (status (response nil) 204))

(defn- body-map [req]
  (let [b (or (:body-params req) (:body req))]
    (cond
      (map? b) b
      (string? b) (try (read-string b) (catch Exception _ {}))
      :else {})))

(defn- api-result->response [{:keys [body headers] :as result}]
  (let [status-code (:status result)]
    (cond-> (response body)
      status-code (status status-code)
      headers (update :headers merge headers))))

(defn- with-api [ctx handler]
  (fn [req]
    (api-result->response
     (handler (assoc req
                     :datasource (:datasource ctx)
                     :config (:config ctx)
                     :body (body-map req))))))

(defn make-handlers
  [ctx]
  (let [{:keys [config datasource event-hub catalog-ref http-fn]} ctx
        secret (:app-auth-secret config)]
    {:health (fn [_] (response {:status "ok"}))
     :login (fn [req]
              (let [body (or (when (map? (:body-params req)) (:body-params req))
                             (when (map? (:body req)) (:body req))
                             {})
                    password (or (:password body) (get body "password"))]
                (if (and (seq secret) (= password secret))
                  (auth/set-session-cookie (no-content) req config)
                  (status {:body {:error {:code :unauthorized :message "неверный пароль"}}} 401))))
     :logout (fn [req]
               (auth/clear-session-cookie (no-content) req config))
     :app-state (fn [_]
                  (response (state/app-state datasource config)))
     :events (fn [req]
               (if-not (auth/authenticated? req secret)
                 unauthorized
                 (with-channel req channel
                   (let [snapshot (assoc-in (state/app-state datasource config)
                                            [:sse :connected?] true)
                         _ (events/subscribe! event-hub channel)]
                     (send! channel (events/sse-chunk :hello snapshot) false)
                     (future
                       (loop []
                         (.sleep TimeUnit/SECONDS 15)
                         (when (open? channel)
                           (send! channel (events/sse-chunk :ping {}) false)
                           (recur))))))))
     :models (fn [_]
               (when (empty? @catalog-ref)
                 (when-let [entries (:ok (prices/fetch-cloud-catalog-result
                                          (:timeweb-cloud-token config)
                                          http-fn))]
                   (when (seq entries)
                     (reset! catalog-ref entries))))
               (response (prices/catalog-api-models @catalog-ref)))
     :models-refresh (fn [_]
                       (let [result (prices/fetch-cloud-catalog-result
                                     (:timeweb-cloud-token config)
                                     http-fn)]
                         (if-let [err (:error result)]
                           (status {:body {:error err}}
                                   (if (= :missing-token (:code err)) 503 502))
                           (let [cat (:ok result)]
                             (reset! catalog-ref cat)
                             (response (prices/catalog-api-models cat))))))
     :settings-get (fn [_]
                     (response (db/settings->app-map datasource config)))
     :settings-put (fn [req]
                    (let [body (body-map req)]
                      (when-let [v (or (:llm-model body) (get body "llm-model"))]
                        (store/upsert-setting! datasource :llm_model v))
                      (when-let [v (or (:stt-model body) (get body "stt-model"))]
                        (store/upsert-setting! datasource :stt_model v))
                      (when-let [v (or (:max-context-tokens body) (get body "max-context-tokens"))]
                        (store/upsert-setting! datasource :max_context_tokens (str v)))
                      (when-let [v (or (:cache-ttl-sec body) (get body "cache-ttl-sec"))]
                        (store/upsert-setting! datasource :cache_ttl_sec (str v)))
                      (response (db/settings->app-map datasource config))))
     :usage (fn [_]
              (response (usage/summarize datasource)))
     :usage-reset (fn [_]
                    (usage/reset-all! datasource)
                    (events/broadcast-delta! event-hub {:settings {:usage (usage/summarize datasource)}})
                    (no-content))
     :chats-list (fn [_] (response (chat-api/list-chats datasource)))
     :chats-create (fn [req]
                     (let [body (or (:body-params req) (:body req) {})]
                       (response (chat-api/create-chat datasource body))))
     :chat (fn [req] (chat-api/handle-chat-sse ctx req))
     :approve (fn [req]
                (let [id (get-in req [:path-params :id])
                      body (or (:body-params req) (:body req) {})
                      fields (or (:fields body) (get body "fields"))
                      res (actions-api/approve! ctx id fields)]
                  (status (response (:body res)) (:status res))))
     :reject (fn [req]
               (let [id (get-in req [:path-params :id])
                     res (actions-api/reject! ctx id)]
                 (status (response (:body res)) (:status res))))}))

(defn router
  [ctx]
  (let [h (make-handlers ctx)
        guard (fn [handler]
                (fn [req]
                  (if (auth/authenticated? req (:app-auth-secret (:config ctx)))
                    (handler req)
                    (unauthorized))))]
    (ring/router
     [["/api/health" {:get (:health h)}]
      ["/api/login" {:post (:login h)}]
      ["/api/logout" {:post (guard (:logout h))}]
      ["/api/state" {:get (guard (:app-state h))}]
      ["/api/events" {:get (guard (:events h))}]
      ;; stage-2
      ["/api/auth/google/login" {:get (guard (with-api ctx google-auth/login-handler))}]
      ["/api/auth/google/callback" {:get (with-api ctx google-auth/callback-handler)}]
      ["/api/auth/google/status" {:get (guard (with-api ctx google-auth/status-handler))}]
      ["/api/auth/google/disconnect" {:post (guard (with-api ctx google-auth/disconnect-handler))}]
      ["/api/tasklists" {:get (guard (with-api ctx tasks-api/list-tasklists-handler))}]
      ["/api/tasks" {:get (guard (with-api ctx tasks-api/list-tasks-handler))
                    :post (guard (with-api ctx tasks-api/create-task-handler))}]
      ["/api/tasks/:id/complete" {:post (guard (with-api ctx tasks-api/complete-task-handler))}]
      ["/api/tasks/:id" {:patch (guard (with-api ctx tasks-api/patch-task-handler))}]
      ["/api/calendar" {:get (guard (with-api ctx calendar-api/list-calendar-handler))}]
      ;; stage-3
      ["/api/models" {:get (guard (:models h))}]
      ["/api/models/refresh" {:post (guard (:models-refresh h))}]
      ["/api/settings" {:get (guard (:settings-get h))
                        :put (guard (:settings-put h))
                        :post (guard (:settings-put h))}]
      ["/api/usage" {:get (guard (:usage h))}]
      ["/api/usage/reset" {:post (guard (:usage-reset h))}]
      ["/api/chats" {:get (guard (:chats-list h)) :post (guard (:chats-create h))}]
      ["/api/chat" {:post (guard (:chat h))}]
      ["/api/actions/:id/approve" {:post (guard (:approve h))}]
      ["/api/actions/:id/reject" {:post (guard (:reject h))}]
      ;; stage-4
      ["/api/transcribe" {:post (guard (transcribe/handler ctx))}]])))

(defn wrap-defaults
  [handler muuntaja]
  (-> handler
      wrap-params
      wrap-cookies
      wrap-multipart-params
      (muuntaja-mw/wrap-format muuntaja)))

(defn- mime-type [uri]
  (cond
    (str/ends-with? uri ".css") "text/css; charset=utf-8"
    (str/ends-with? uri ".js") "application/javascript; charset=utf-8"
    (str/ends-with? uri ".json") "application/json; charset=utf-8"
    (str/ends-with? uri ".html") "text/html; charset=utf-8"
    (str/ends-with? uri ".svg") "image/svg+xml"
    (str/ends-with? uri ".png") "image/png"
    (str/ends-with? uri ".webmanifest") "application/manifest+json"
    (= uri "/manifest.json") "application/manifest+json"
    :else "application/octet-stream"))

(defn ring-handler
  [ctx muuntaja]
  (let [api (wrap-defaults (ring/ring-handler (router ctx)) muuntaja)
        public-root (:public-dir (:config ctx))]
    (fn [req]
      (let [uri (:uri req)]
        (cond
          (str/starts-with? uri "/api") (api req)
          (= uri "/") (-> (response (slurp (str public-root "/index.html")))
                          (content-type "text/html; charset=utf-8"))
          :else (let [path (str public-root uri)
                      file (io/file path)]
                  (if (and (.exists file) (.isFile file))
                    (-> (response (slurp path))
                        (content-type (mime-type uri))
                        (assoc-in [:headers "Cache-Control"]
                                  (if (or (= uri "/sw.js")
                                          (str/ends-with? uri ".js")
                                          (str/ends-with? uri ".html")
                                          (str/ends-with? uri ".css"))
                                    "no-cache"
                                    "public, max-age=86400")))
                    (-> (response (slurp (str public-root "/index.html")))
                        (content-type "text/html; charset=utf-8")))))))))