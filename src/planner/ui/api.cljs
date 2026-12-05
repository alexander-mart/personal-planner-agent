(ns planner.ui.api
  (:require [cljs.reader :as reader]
            [planner.ui.state :as st]))

(defn- headers-edn []
  #js {"Accept" "application/edn"
       "Content-Type" "application/edn"})

(defn fetch-edn
  [url opts]
  (-> (js/fetch url (clj->js (merge {:credentials "include"} opts)))
      (.then #(.text %))
      (.then reader/read-string)))

(defn get-edn [url]
  (fetch-edn url {:headers #js {"Accept" "application/edn"}}))

(defn post-edn [url body]
  (fetch-edn url {:method "POST"
                  :headers (headers-edn)
                  :body (pr-str body)}))

(defn post-edn-raw
  "Returns {:status n :body parsed-or-nil}."
  [url body]
  (-> (js/fetch url (clj->js {:method "POST"
                               :credentials "include"
                               :headers (headers-edn)
                               :body (pr-str body)}))
      (.then (fn [resp]
               (-> (.text resp)
                   (.then (fn [text]
                            (let [parsed (when (seq text) (reader/read-string text))]
                              #js {:status (.-status resp) :body parsed}))))))))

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
              (.read reader)
              (.then (fn [result]
                       (if (.-done result)
                         (on-event :done {})
                         (let [chunk (.decode decoder (.-value result) #js {:stream true})
                               next-buf (parse-sse-chunk (str buf chunk) on-event)]
                           (recur next-buf))))))]
      (step! ""))))

(defn post-chat-stream!
  [body on-event on-error]
  (-> (js/fetch "/api/chat"
        #js {:method "POST"
             :credentials "include"
             :headers #js {"Content-Type" "application/edn"
                           "Accept" "text/event-stream"}
             :body (pr-str body)})
      (.then (fn [resp]
               (if (= 409 (.-status resp))
                 (-> (.text resp)
                     (.then reader/read-string)
                     (.then (fn [err-body]
                              (on-error :cache-expired err-body))))
                 (if (>= (.-status resp) 400)
                   (-> (.text resp)
                       (.then reader/read-string)
                       (.then #(on-error :http %)))
                   (read-sse-stream! resp on-event)))))
      (.catch #(on-error :network nil))))

(defn post-multipart!
  [url form-data]
  (-> (js/fetch url #js {:method "POST"
                         :credentials "include"
                         :headers #js {"Accept" "application/edn"}
                         :body form-data})
      (.then (fn [resp]
               (-> (.text resp)
                   (.then (fn [text]
                            #js {:status (.-status resp)
                                 :body (when (seq text) (reader/read-string text))})))))))