(ns planner.routes
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [muuntaja.core :as m]
            [muuntaja.middleware :as muuntaja-mw]
            [org.httpkit.server :refer [with-channel send! open?]]
            [planner.api.transcribe :as transcribe]
            [planner.auth :as auth]
            [planner.state :as state]
            [ring.middleware.multipart-params :refer [wrap-multipart-params]]
            [reitit.ring :as ring]
            [ring.middleware.cookies :refer [wrap-cookies]]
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
      ["/api/auth/google/login" {:get (stub "stage-2")}]
      ["/api/auth/google/callback" {:get (stub "stage-2")}]
      ["/api/auth/google/status" {:get (stub "stage-2")}]
      ["/api/auth/google/disconnect" {:post (stub "stage-2")}]
      ["/api/tasklists" {:get (stub "stage-2")}]
      ["/api/tasks" {:get (stub "stage-2") :post (stub "stage-2")}]
      ["/api/tasks/:id/complete" {:post (stub "stage-2")}]
      ["/api/tasks/:id" {:patch (stub "stage-2")}]
      ["/api/calendar" {:get (stub "stage-2")}]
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
      ["/api/transcribe" {:post (guard (transcribe/handler ctx))}]])))

(defn wrap-defaults
  [handler muuntaja]
  (-> handler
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
                        (content-type (mime-type uri)))
                    (-> (response (slurp (str public-root "/index.html")))
                        (content-type "text/html; charset=utf-8")))))))))