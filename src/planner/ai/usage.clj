(ns planner.ai.usage
  (:require [clojure.string :as str]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]
            [planner.ai.timeweb-prices :as prices])
  (:import [java.time Instant ZoneOffset ZonedDateTime]))

(defn- now-iso []
  (.toString (Instant/now)))

(defn- today-start-utc []
  (-> (ZonedDateTime/now ZoneOffset/UTC)
      .toLocalDate
      (.atStartOfDay ZoneOffset/UTC)
      .toInstant
      .toString))

(defn- month-start-utc []
  (-> (ZonedDateTime/now ZoneOffset/UTC)
      (.withDayOfMonth 1)
      .toLocalDate
      (.atStartOfDay ZoneOffset/UTC)
      .toInstant
      .toString))

(defn record-usage!
  [ds {:keys [id source model input-tokens output-tokens cost-rub chat-id audio-seconds]}]
  (jdbc/execute! ds
                 ["INSERT INTO usage_events
                   (id, created_at, source, model, input_tokens, output_tokens, audio_seconds, cost_rub, chat_id)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                  id (now-iso) (name source) model
                  (long (or input-tokens 0))
                  (long (or output-tokens 0))
                  audio-seconds
                  (double (or cost-rub 0.0))
                  chat-id]))

(defn record-from-gateway!
  [ds catalog cfg {:keys [id source model chat-id usage estimated-input-tokens]}]
  (let [u (or usage {})
        in (or (:input-tokens u) estimated-input-tokens 0)
        rates (or (prices/rates-for-model catalog model in)
                  {:cost-in 0.0 :cost-out 0.0 :cost-cache-read 0.0 :cost-cache-write 0.0})
        cost (prices/compute-cost-rub (assoc u :source source) rates)]
    (record-usage! ds {:id id
                       :source source
                       :model model
                       :input-tokens in
                       :output-tokens (:output-tokens u)
                       :cost-rub cost
                       :chat-id chat-id})
    {:source source
     :model model
     :cost-rub cost
     :input-tokens in
     :output-tokens (:output-tokens u)}))

(defn summarize
  [ds]
  (let [today (today-start-utc)
        month (month-start-utc)
        rows (jdbc/execute! ds
                            ["SELECT source, input_tokens, output_tokens, cost_rub, created_at
                              FROM usage_events WHERE created_at >= ?"
                             month]
                            {:builder-fn rs/as-unqualified-maps})
        today-rows (filter #(not (neg? (compare today (:created_at %)))) rows)
        sum-cost #(reduce + 0.0 (map :cost_rub %))
        sum-toks #(reduce + 0
                          (map (fn [r] (+ (:input_tokens r) (:output_tokens r))) %))]
    {:today {:rub (sum-cost today-rows)
             :stt-rub (sum-cost (filter #(= "stt" (:source %)) today-rows))
             :llm-rub (sum-cost (filter #(= "llm" (:source %)) today-rows))
             :jev-rub (sum-cost (filter #(= "jev" (:source %)) today-rows))
             :tokens (sum-toks today-rows)}
     :month {:rub (sum-cost rows)
             :tokens (sum-toks rows)}}))

(defn reset-all!
  [ds]
  (jdbc/execute! ds ["DELETE FROM usage_events"]))