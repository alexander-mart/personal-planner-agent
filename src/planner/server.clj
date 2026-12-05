(ns planner.server
  (:require [org.httpkit.server :as http-kit]
            [planner.config :as config]
            [planner.db :as db]
            [planner.routes :as routes])
  (:gen-class))

(defn create-app
  [cfg]
  (let [ds (db/datasource (:db-path cfg))
        muuntaja (routes/muuntaja-instance)
        ctx {:config cfg :datasource ds}]
    (db/migrate! ds)
    {:handler (routes/ring-handler ctx muuntaja)
     :datasource ds
     :config cfg}))

(defn -main
  [& _]
  (let [{:keys [handler config]} (create-app (config/load-config))
        port (:port config)]
    (println (str "Planner server on port " port))
    (http-kit/run-server handler {:port port :join? true})))