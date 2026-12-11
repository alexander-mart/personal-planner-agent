(ns planner.ai.timeweb
  "Клиент Timeweb AI Gateway: чат в формате OpenAI.
   Цены моделей живут отдельно, в planner.ai.timeweb-prices."
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [org.httpkit.client :as http]))

(defn normalize-base-url [base]
  (str/replace (or base "") #"/+$" ""))

(defn usage-from-response
  [body]
  (let [u (or (get-in body [:usage])
              (get-in body ["usage"])
              {})]
    {:input-tokens (long (or (:prompt_tokens u) (:prompt-tokens u)
                            (get u "prompt_tokens") 0))
     :output-tokens (long (or (:completion_tokens u) (:completion-tokens u)
                              (get u "completion_tokens") 0))
     :cache-read (long (or (get-in u [:prompt_tokens_details :cached_tokens])
                          (get-in u ["prompt_tokens_details" "cached_tokens"]) 0))
     :cache-write 0}))

(defn chat-completions
  [{:keys [base-url api-key model messages tools response-format]}
   & {:keys [http-fn timeout-ms]
      :or {timeout-ms 120000}}]
  (let [url (str (normalize-base-url base-url) "/chat/completions")
        body (cond-> {:model model :messages messages}
               (seq tools) (assoc :tools tools :tool_choice "auto")
               response-format (assoc :response_format response-format))
        request! (or http-fn
                     (fn [u headers b]
                       @(http/request {:url u
                                       :headers headers
                                       :method :post
                                       :body (json/write-str b)
                                       :timeout timeout-ms})))]
    (when (and (seq base-url) (seq api-key))
      (request! url {"Authorization" (str "Bearer " api-key)
                "Content-Type" "application/json"
                "Accept" "application/json"}
           body))))
