(ns planner.api.transcribe
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [planner.ai.usage :as usage]
            [planner.db :as db]
            [ring.util.response :refer [response status]])
  (:import [java.io ByteArrayOutputStream FileInputStream]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.net URI]
           [java.time Duration]
           [java.util UUID]))

(defn- normalized-base [url]
  (str/replace (or url "") #"/$" ""))

(defn- resolve-model [ds cfg form-model]
  (or (when (seq (str form-model)) (str form-model))
      (let [from-db (db/get-setting ds :stt_model nil)]
        (when (seq from-db) from-db))
      (:stt-model cfg)))

(defn- read-bytes [^java.io.File f]
  (with-open [in (FileInputStream. f)]
    (.readAllBytes in)))

(defn- multipart-body [boundary model filename content-type audio-bytes]
  (let [out (ByteArrayOutputStream.)
        write #(.. out write (.getBytes % "UTF-8"))]
    (write (str "--" boundary "\r\n"))
    (write "Content-Disposition: form-data; name=\"model\"\r\n\r\n")
    (write (str model "\r\n"))
    (write (str "--" boundary "\r\n"))
    (write (str "Content-Disposition: form-data; name=\"file\"; filename=\"" filename "\"\r\n"))
    (write (str "Content-Type: " content-type "\r\n\r\n"))
    (.write out audio-bytes)
    (write (str "\r\n--" boundary "--\r\n"))
    (.toByteArray out)))

(defn- gateway-error [code msg]
  (status {:body {:error {:code code :message msg}}} 502))

(defn- transcribe-bytes
  [{:keys [config datasource catalog-ref]} audio-bytes filename content-type form-model]
  (let [api-key (:timeweb-ai-api-key config)
        base (normalized-base (:timeweb-ai-base-url config))]
    (cond
      (str/blank? api-key)
      (gateway-error :gateway-unconfigured
                     "Не задан TIMEWEB_AI_API_KEY. Распознавание речи недоступно.")

      (str/blank? base)
      (gateway-error :gateway-unconfigured
                     "Не задан TIMEWEB_AI_BASE_URL.")

      :else
      (let [model (resolve-model datasource config form-model)]
        (if (str/blank? model)
          (status {:body {:error {:code :validation
                                  :message "Не выбрана STT-модель"}}} 400)
          (try
            (let [boundary (str (UUID/randomUUID))
                  body (multipart-body boundary model filename content-type audio-bytes)
                  client (-> (HttpClient/newBuilder)
                             (.connectTimeout (Duration/ofSeconds 30))
                             (.build))
                  req (-> (HttpRequest/newBuilder)
                          (.uri (URI/create (str base "/audio/transcriptions")))
                          (.timeout (Duration/ofSeconds 120))
                          (.header "Authorization" (str "Bearer " api-key))
                          (.header "Content-Type" (str "multipart/form-data; boundary=" boundary))
                          (.POST (HttpRequest$BodyPublishers/ofByteArray ^bytes body))
                          (.build))
                  resp (.send client req (HttpResponse$BodyHandlers/ofString))
                  status-code (.statusCode resp)]
              (if (>= status-code 400)
                (gateway-error :upstream-error
                               (str "Шлюз Timeweb ответил " status-code ": "
                                    (subs (str (.body resp)) 0 (min 200 (count (str (.body resp)))))))
                (let [parsed (json/read-str (.body resp) :key-fn keyword)
                      usage (:usage parsed)
                      in-tok (long (or (:prompt_tokens usage) (:input_tokens usage) 0))
                      out-tok (long (or (:completion_tokens usage) (:output_tokens usage) 0))
                      model* (or (:model parsed) model)
                      catalog @catalog-ref
                      billing (usage/record-from-gateway!
                               datasource catalog config
                               {:id (str (UUID/randomUUID))
                                :source :stt
                                :model model*
                                :chat-id nil
                                :usage {:input-tokens in-tok
                                        :output-tokens out-tok}})
                      result {:text (or (:text parsed) "")
                              :model model*
                              :cost-rub (:cost-rub billing)
                              :input-tokens in-tok
                              :output-tokens out-tok}]
                  (response result))))
            (catch Exception e
              (gateway-error :upstream-error (str "Ошибка запроса к шлюзу: " (.getMessage e))))))))))

(defn file-part [mp key]
  (let [v (get mp key)]
    (cond
      (map? v) v
      (vector? v) (first v)
      :else nil)))

(defn handler
  [ctx]
  (fn [req]
    (let [mp (:multipart-params req)]
      (if-let [part (file-part mp "audio")]
        (let [tmp (:tempfile part)
              bytes (read-bytes tmp)
              fname (or (:filename part) "audio.webm")
              ctype (or (:content-type part) "audio/webm")
              model-param (get mp "model")]
          (transcribe-bytes ctx bytes fname ctype model-param))
        (status {:body {:error {:code :validation :message "Нужен файл audio (multipart)"}}} 400)))))