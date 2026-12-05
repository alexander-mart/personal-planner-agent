(ns planner.ui.api
  (:require [cljs.reader :as reader]
            [planner.ui.state :as st]))

(defn- headers-edn []
  #js {"Accept" "application/edn"
       "Content-Type" "application/edn"})

(defn pthen [p f]
  (.then p f))

(defn pcatch
  "Не .catch через ->: компилятор CLJS зовёт catch не как метод промиса."
  [p f]
  (.call (aget js/Promise.prototype "catch") p f))

(defn pfinally [p f]
  (.call (aget js/Promise.prototype "finally") p f))

(defn fetch-edn
  [url opts]
  (pthen (js/fetch url (clj->js (merge {:credentials "include"} opts)))
         (fn [resp]
           (pthen (.text resp)
                  (fn [text]
                    (let [body (when (seq text) (reader/read-string text))]
                      (if (>= (.-status resp) 400)
                        (js/Promise.reject (or (get-in body [:error :message])
                                               (str "HTTP " (.-status resp))))
                        body)))))))

(defn get-edn [url]
  (fetch-edn url {:headers #js {"Accept" "application/edn"}}))

(defn post-edn [url body]
  (fetch-edn url {:method "POST"
                  :headers (headers-edn)
                  :body (pr-str body)}))

(defn post-edn-raw
  "Returns {:status n :body parsed-or-nil}."
  [url body]
  (pthen (js/fetch url (clj->js {:method "POST"
                                  :credentials "include"
                                  :headers (headers-edn)
                                  :body (pr-str body)}))
         (fn [resp]
           (pthen (.text resp)
                  (fn [text]
                    (let [parsed (when (seq text) (reader/read-string text))]
                      #js {:status (.-status resp) :body parsed}))))))

(defn put-edn-raw
  "Returns {:status n :body parsed-or-nil}."
  [url body]
  (pthen (js/fetch url (clj->js {:method "PUT"
                                  :credentials "include"
                                  :headers (headers-edn)
                                  :body (pr-str body)}))
         (fn [resp]
           (pthen (.text resp)
                  (fn [text]
                    (let [parsed (when (seq text) (reader/read-string text))]
                      #js {:status (.-status resp) :body parsed}))))))

(defonce !event-source (atom nil))

(defn close-events!
  []
  (when-let [es @!event-source]
    (.close es)
    (reset! !event-source nil)))

(defn parse-sse-chunk
  [buffer on-event]
  (let [parts (.split buffer "\n\n")
        complete (butlast parts)
        rest-buf (or (last parts) "")]
    (doseq [block complete]
      (when (seq block)
        (let [lines (.split block "\n")
              event-line (some #(when (.startsWith % "event: ") %) lines)
              data-line (some #(when (.startsWith % "data: ") %) lines)]
          (when (and event-line data-line)
            (let [ev (.substring event-line 7)
                  data-str (.substring data-line 6)
                  data (reader/read-string data-str)]
              (on-event (keyword ev) data))))))
    rest-buf))

(defn connect-events!
  [on-event]
  (close-events!)
  (let [es (js/EventSource. "/api/events" #js {:withCredentials true})]
    (reset! !event-source es)
    (.addEventListener es "hello"
                       (fn [e]
                         (on-event :hello (reader/read-string (.-data e)))))
    (.addEventListener es "ping" (fn [_]))
    (.addEventListener es "delta"
                       (fn [e]
                         (on-event :delta (reader/read-string (.-data e)))))
    (set! (.-onerror es)
          (fn [_]
            (swap! st/!session assoc-in [:app :sse :connected?] false)))))

(defn read-sse-stream!
  [response on-event]
  (let [reader (.. response -body (getReader))
        decoder (js/TextDecoder.)]
    (letfn [(step! [buf]
              (pthen (.read reader)
                     (fn [result]
                       (if (.-done result)
                         (on-event :done {})
                         (let [chunk (.decode decoder (.-value result) #js {:stream true})
                               next-buf (parse-sse-chunk (str buf chunk) on-event)]
                           (step! next-buf))))))]
      (step! ""))))

(defn post-chat-stream!
  [body on-event on-error]
  (pcatch
   (pthen (js/fetch "/api/chat"
                    #js {:method "POST"
                         :credentials "include"
                         :headers #js {"Content-Type" "application/edn"
                                       "Accept" "text/event-stream"}
                         :body (pr-str body)})
          (fn [resp]
            (if (= 409 (.-status resp))
              (pthen (.text resp)
                     (fn [text]
                       (on-error :cache-expired (reader/read-string text))))
              (if (>= (.-status resp) 400)
                (pthen (.text resp)
                       (fn [text]
                         (on-error :http (reader/read-string text))))
                (read-sse-stream! resp on-event)))))
   #(on-error :network nil)))

(defn post-multipart!
  [url form-data]
  (pthen (js/fetch url #js {:method "POST"
                            :credentials "include"
                            :headers #js {"Accept" "application/edn"}
                            :body form-data})
         (fn [resp]
           (pthen (.text resp)
                  (fn [text]
                    #js {:status (.-status resp)
                         :body (when (seq text) (reader/read-string text))})))))