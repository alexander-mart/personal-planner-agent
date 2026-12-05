(ns planner.ai.timeweb
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [org.httpkit.client :as http]))

(def cloud-models-url
  "https://api.timeweb.cloud/api/v3/cloud-ai/models")

(defn normalize-base-url [base]
  (str/replace (or base "") #"/+$" ""))

(defn parse-parameter-values
  [pv]
  (when (map? pv)
    {:cost-in (or (:cost_in pv) (:cost-in pv) 0.0)
     :cost-out (or (:cost_out pv) (:cost-out pv) 0.0)
     :cost-cache-read (or (:cost_cache_read pv) (:cost-cache-read pv) 0.0)
     :cost-cache-write (or (:cost_cache_write pv) (:cost-cache-write pv) 0.0)}))

(defn- tier-cost-keys [tier]
  (or (select-keys tier [:cost_in :cost_out])
      (select-keys tier ["cost_in" "cost_out"])))

(defn resolve-tier-rates
  "Подбирает cost_in/cost_out по price_tiers; кэш-ставки всегда из parameter_values."
  [parameter-values price-tiers input-tokens]
  (let [base (parse-parameter-values parameter-values)
        tiers (vec (or price-tiers []))
        applicable (when (seq tiers)
                     (->> tiers
                          (filter #(<= (long (or (:above_context_tokens %)
                                                 (:above-context-tokens %)
                                                 (get % "above_context_tokens")
                                                 0))
                                    (long input-tokens)))
                          (sort-by #(long (or (:above_context_tokens %)
                                              (:above-context-tokens %)
                                              (get % "above_context_tokens")
                                              0)))
                          last))
        tier-rates (when applicable (tier-cost-keys applicable))]
    (cond-> base
      tier-rates (assoc :cost-in (double (or (:cost_in tier-rates) (:cost-in tier-rates) 0.0))
                        :cost-out (double (or (:cost_out tier-rates) (:cost-out tier-rates) 0.0))))))

(defn compute-cost-rub
  [{:keys [source input-tokens output-tokens cache-read cache-write]
    :or {input-tokens 0 output-tokens 0 cache-read 0 cache-write 0}}
   {:keys [cost-in cost-out cost-cache-read cost-cache-write]}]
  (let [out (if (= source :jev) 0 output-tokens)
        cr (if (= source :jev) 0 cache-read)
        cw (if (= source :jev) 0 cache-write)]
    (+ (* (or input-tokens 0) (or cost-in 0.0))
       (* out (or cost-out 0.0))
       (* cr (or cost-cache-read 0.0))
       (* cw (or cost-cache-write 0.0)))))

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

(defn parse-cloud-catalog
  [response-body]
  (let [data (if (string? response-body)
               (json/read-str response-body {:key-fn keyword})
               response-body)
        models (or (:models data) (:cloud-ai_models data) [])]
    (vec (for [m models
               :let [model-name (or (:model_name m) (:model-name m))
                     pv (or (:parameter_values m) (:parameter-values m))
                     one-type (or (:type m) (get m "type"))
                     raw-types (or (:model_types m)
                                   (:model-types m)
                                   (when one-type [one-type])
                                   [])
                     types (set (map keyword (if (sequential? raw-types) raw-types [raw-types])))
                     stopped? (boolean (or (:is_stopped m) (:is-stopped m)))]
               :when (and model-name (not stopped?))]
           {:model-name model-name
            :model-types types
            :parameter-values pv
            :price-tiers (or (:price_tiers m) (:price-tiers m) [])}))))

(defn catalog-entry-rates
  [entry & [input-tokens]]
  (resolve-tier-rates (:parameter-values entry)
                      (:price-tiers entry)
                      (or input-tokens 0)))

(defn catalog-api-models
  [entries]
  (let [llm-types #{:llm :hosted-llm}
        stt-types #{:stt :hosted-stt}
        to-api (fn [e]
                 (let [r (catalog-entry-rates e)]
                   {:id (:model-name e)
                    :cost-in (:cost-in r)
                    :cost-out (:cost-out r)
                    :cost-cache-read (:cost-cache-read r)
                    :cost-cache-write (:cost-cache-write r)}))
        llm (->> entries (filter #(some llm-types (:model-types %))) (map to-api) vec)
        stt (->> entries (filter #(some stt-types (:model-types %)))
                 (map (fn [e] (assoc (to-api e) :unit :token)))
                 (sort-by :cost-in)
                 vec)]
    {:llm llm :stt stt}))

(defn fetch-cloud-catalog-result
  ([token] (fetch-cloud-catalog-result token nil))
  ([token http-fn]
   (if-not (seq token)
     {:error {:code :missing-token
              :message "Не задан TIMEWEB_CLOUD_TOKEN на сервере"}}
     (let [request! (or http-fn
                        (fn [url headers]
                          @(http/request {:url url :headers headers :method :get})))
           res (request! cloud-models-url {"Authorization" (str "Bearer " token)
                                           "Accept" "application/json"})
           status (long (or (:status res) 0))
           raw (:body res)
           body (cond
                  (string? raw) raw
                  (instance? java.io.InputStream raw) (slurp raw)
                  :else raw)]
       (cond
         (= 200 status)
         {:ok (parse-cloud-catalog body)}

         (zero? status)
         {:error {:code :network
                  :message "Не удалось связаться с Timeweb Cloud API"}}

         :else
         {:error {:code :upstream
                  :message (str "Timeweb Cloud API ответил HTTP " status)}})))))

(defn fetch-cloud-models
  ([token] (fetch-cloud-models token nil))
  ([token http-fn]
   (when-let [entries (:ok (fetch-cloud-catalog-result token http-fn))]
     entries)))

(defn rates-for-model
  [catalog model-name input-tokens]
  (when-let [entry (first (filter #(= model-name (:model-name %)) catalog))]
    (catalog-entry-rates entry input-tokens)))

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