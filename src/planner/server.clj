(ns planner.server
  (:require [org.httpkit.server :as http-kit]
            [planner.ai.timeweb-prices :as prices]
            [planner.config :as config]
            [planner.db :as db]
            [planner.events :as events]
            [planner.mcp.client :as mcp-client]
            [planner.mcp.port :as mcp-port]
            [planner.routes :as routes])
  (:gen-class))

(defn create-app
  ([cfg] (create-app cfg {}))
  ([cfg {:keys [mcp-port http-fn catalog]}]
   (let [ds (db/datasource (:db-path cfg))
         muuntaja (routes/muuntaja-instance)
         event-hub (events/make-hub)
         catalog* (atom (or catalog
                            (prices/fetch-cloud-models (:timeweb-cloud-token cfg) http-fn)
                            []))
         ctx {:config cfg
              :datasource ds
              :event-hub event-hub
              :mcp-port (or mcp-port (mcp-client/live-port ds cfg))
              :catalog-ref catalog*
              :http-fn http-fn}]
     (db/migrate! ds)
     {:handler (routes/ring-handler ctx muuntaja)
      :datasource ds
      :config cfg
      :context ctx})))

(defn -main
  [& _]
  (let [{:keys [handler config]} (create-app (config/load-config))
        port (:port config)]
    (println (str "Planner server on port " port))
    (http-kit/run-server handler {:port port :join? true})))