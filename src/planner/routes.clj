(ns planner.routes
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [muuntaja.core :as m]
            [muuntaja.middleware :as muuntaja-mw]
            [org.httpkit.server :refer [with-channel send! open?]]
            [planner.api.calendar :as calendar-api]
            [planner.api.google-auth :as google-auth]
            [planner.api.tasks :as tasks-api]
            [planner.auth :as auth]
            [planner.state :as state]
            [reitit.ring :as ring]
            [ring.middleware.cookies :refer [wrap-cookies]]
            [ring.middleware.params :refer [wrap-params]]
            [ring.util.response :refer [response status content-type]])
  (:import [java.util.concurrent TimeUnit]))

(defn muuntaja-instance []
  (m/create m/default-options))

(defn- unauthorized []
  (status {:body {:error {:code :unauthorized :message "нет сессии"}}} 401))

(defn- not-implemented [stage]
  (status {:body {:error {:code :not-implemented :message stage}}} 501))

(defn- no-content []
  (status (response nil) 204))

(defn- body-map [req]
  (let [b (or (:body-params req) (:body req))]
    (cond
      (map? b) b
      (string? b) (try (read-string b) (catch Exception _ {}))
      :else {})))

(defn- api-result->response [{:keys [status body headers]}]
  (cond-> (response body)
    status (status status)
    headers (update :headers merge headers)))

(defn- with-api [ctx handler]
  (fn [req]
    (api-result->response
     (handler (assoc req
                     :datasource (:datasource ctx)
                     :config (:config ctx)
                     :body (body-map req))))))

(defn- sse-chunk [event data]
  (str "event: " (name event) "\n"
       "data: " (pr-str data) "\n\n"))

(defn make-handlers
  [{:keys [config datasource]}]
  (let [secret (:app-auth-secret config)]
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
                                            [:sse :connected?] true)]
                     (send! channel (sse-chunk :hello snapshot) false)
                     (future
                       (loop []
                         (.sleep TimeUnit/SECONDS 15)
                         (when (open? channel)
                           (send! channel (sse-chunk :ping {}) false)
                           (recur))))))))}))

(defn- stub [stage] (fn [_] (not-implemented stage)))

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
      ["/api/models" {:get (stub "stage-3")}]
      ["/api/settings" {:get (stub "stage-3") :put (stub "stage-3")}]
      ["/api/usage" {:get (stub "stage-3")}]
      ["/api/usage/reset" {:post (stub "stage-3")}]
      ["/api/chats" {:get (stub "stage-3") :post (stub "stage-3")}]
      ["/api/chat" {:post (stub "stage-3")}]
      ["/api/actions/:id/approve" {:post (stub "stage-3")}]
      ["/api/actions/:id/reject" {:post (stub "stage-3")}]
      ;; stage-4
      ["/api/transcribe" {:post (stub "stage-4")}]])))

(defn wrap-defaults
  [handler muuntaja]
  (-> handler
      wrap-params
      wrap-cookies
      (muuntaja-mw/wrap-format muuntaja)))

(defn- mime-type [uri]
  (cond
    (str/ends-with? uri ".css") "text/css; charset=utf-8"
    (str/ends-with? uri ".js") "application/javascript; charset=utf-8"
    (str/ends-with? uri ".json") "application/json; charset=utf-8"
    (str/ends-with? uri ".html") "text/html; charset=utf-8"
    (str/ends-with? uri ".svg") "image/svg+xml"
    (str/ends-with? uri ".png") "image/png"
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
                        (content-type (mime-type uri)))
                    (-> (response (slurp (str public-root "/index.html")))
                        (content-type "text/html; charset=utf-8")))))))))