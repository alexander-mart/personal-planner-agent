(ns planner.api.google-auth
  (:require [clojure.string :as str]
            [planner.google.oauth :as oauth]
            [planner.mcp.client :as mcp])
  (:import [java.util UUID]))

(defonce ^:private oauth-states (atom #{}))

(defn- take-state! [state]
  (when (and (seq state) (swap! oauth-states disj state))
    state))

(defn- remember-state! []
  (let [s (str (UUID/randomUUID))]
    (swap! oauth-states conj s)
    s))

(defn login-handler
  [{:keys [config]}]
  (if (or (str/blank? (:google-client-id config))
          (str/blank? (:google-client-secret config)))
    {:status 400
     :body {:error {:code :validation :message "Google OAuth не настроен"}}}
    {:status 302
     :headers {"Location" (oauth/auth-url config (remember-state!))}}))

(defn callback-handler
  [{:keys [config datasource query-params]}]
  (let [err (get query-params "error")
        state (get query-params "state")
        code (get query-params "code")]
    (cond
      err {:status 400 :body {:error {:code :validation :message err}}}
      (not (take-state! state))
      {:status 400 :body {:error {:code :validation :message "неверный state"}}}
      (str/blank? code)
      {:status 400 :body {:error {:code :validation :message "нет кода"}}}
      :else
      (if-let [tokens (oauth/exchange-code! config code)]
        (let [creds (oauth/persist-oauth-tokens! datasource config tokens)]
          (try (mcp/restart! config creds)
               (catch Exception e
                 (println "[MCP restart after OAuth]" (.getMessage e))))
          {:status 302 :headers {"Location" "/"}})
        {:status 502
         :body {:error {:code :mcp-error :message "обмен кода OAuth не удался"}}}))))

(defn status-handler
  [{:keys [datasource]}]
  {:status 200 :body (oauth/status-map datasource)})

(defn disconnect-handler
  [{:keys [datasource config]}]
  (oauth/disconnect! datasource config)
  (mcp/stop-all!)
  {:status 204 :body nil})