(ns planner.api.actions
  (:require [planner.events :as events]
            [planner.mcp.client :as mcp]
            [planner.store :as store])
  )

(defn approve!
  [{:keys [datasource mcp-port event-hub]} action-id body-fields]
  (if-let [action (store/get-action datasource action-id)]
    (if (not= :pending (:status action))
      {:status 409 :body {:error {:code :conflict :message "действие не pending"}}}
      (let [final-args (store/merge-fields-into-args (or body-fields (:fields action))
                                                     (:tool-args action))
            result (mcp/call-tool! mcp-port (:tool-name action) final-args)]
        (if (:error result)
          (do
            (store/update-action-status! datasource action-id :failed :error (str (:error result)))
            (let [card (assoc (store/get-action datasource action-id) :tool-args final-args)]
              (events/broadcast-delta! event-hub {:actions [card]})
              {:status 502 :body {:error {:code :mcp :message (str (:error result))} :action card}}))
          (do
            (store/update-action-status! datasource action-id :approved)
            (let [card (store/get-action datasource action-id)]
              (events/broadcast-delta! event-hub {:actions [card]})
              {:status 200 :body card})))))
    {:status 404 :body {:error {:code :not-found :message "нет действия"}}}))

(defn reject!
  [{:keys [datasource event-hub]} action-id]
  (if-let [action (store/get-action datasource action-id)]
    (if (not= :pending (:status action))
      {:status 409 :body {:error {:code :conflict :message "действие не pending"}}}
      (do
        (store/update-action-status! datasource action-id :rejected)
        (let [card (store/get-action datasource action-id)]
          (events/broadcast-delta! event-hub {:actions [card]})
          {:status 200 :body card})))
    {:status 404 :body {:error {:code :not-found :message "нет действия"}}}))