(ns planner.ui.audio
  (:require [planner.ui.api :as api]
            [planner.ui.state :as st]))

(defonce !recording
  (atom {:recorder nil
         :stream nil
         :chunks []
         :timer nil
         :recording? false
         :recording-sec 0}))

(defn recording?
  []
  (:recording? @!recording))

(defn recording-sec
  []
  (:recording-sec @!recording))

(defn- js-get
  "Строковый доступ: в release `:advanced` точечные свойства переименовываются."
  [o k]
  (when (some? o)
    (aget o k)))

(defn- pick-mime
  []
  (when (exists? js/MediaRecorder)
    (some (fn [t]
            (when (.isTypeSupported js/MediaRecorder t) t))
          ["audio/webm;codecs=opus" "audio/webm" "audio/mp4"])))

(defn- stop-tracks!
  [stream]
  (when stream
    (.forEach (.getTracks stream) (fn [track] (.stop track)))))

(defn- stop-timer!
  []
  (when-let [id (:timer @!recording)]
    (.clearInterval js/window id)
    (swap! !recording assoc :timer nil)))

(defn- clear-recording-state!
  []
  (stop-timer!)
  (swap! !recording assoc
         :recorder nil :stream nil :chunks []
         :timer nil :recording? false :recording-sec 0))

(defn- tick-recording!
  [on-paint]
  (swap! !recording update :recording-sec inc)
  (st/swap-app! assoc-in [:composer :recording-sec] (:recording-sec @!recording))
  (when on-paint (on-paint)))

(defn stop-recording!
  [cb on-paint]
  (stop-timer!)
  (swap! !recording assoc :recording? false)
  (st/swap-app! assoc-in [:composer :transcribing?] true)
  (st/swap-app! assoc-in [:composer :recording?] false)
  (when on-paint (on-paint))
  (let [{:keys [recorder stream]} @!recording
        fired? (atom false)
        finish!
        (fn []
          (when-not @fired?
            (reset! fired? true)
            (let [chunks (:chunks @!recording)
                  mime (or (js-get recorder "mimeType") "audio/webm")
                  blob (js/Blob. (clj->js (vec chunks)) #js {:type mime})
                  s (or stream (:stream @!recording))]
              (stop-tracks! s)
              (clear-recording-state!)
              (cb blob))))]
    (if (and recorder (= "recording" (js-get recorder "state")))
      (do
        (.addEventListener recorder "stop" (fn [_] (finish!)) #js {:once true})
        (try
          (.requestData recorder)
          (.stop recorder)
          (catch :default _ (finish!)))
        (js/setTimeout finish! 1500))
      (do
        (stop-tracks! stream)
        (clear-recording-state!)
        (cb (js/Blob. #js [] #js {:type "audio/webm"}))))))

(defn start-recording!
  [on-error on-paint]
  (when-not (:recording? @!recording)
    (if-not (js-get js/navigator "mediaDevices")
      (on-error "MediaRecorder недоступен в этом браузере")
      (api/pcatch
       (api/pthen (.getUserMedia (js-get js/navigator "mediaDevices") #js {:audio true})
                  (fn [stream]
                    (try
                      (let [mime (pick-mime)
                            opts (if mime #js {:mimeType mime} #js {})
                            rec (js/MediaRecorder. stream opts)]
                        (swap! !recording assoc
                               :stream stream :chunks [] :recorder rec
                               :recording? true :recording-sec 0)
                        (.addEventListener rec "dataavailable"
                                           (fn [e]
                                             (let [data (js-get e "data")]
                                               (when (and data (pos? (or (js-get data "size") 0)))
                                                 (swap! !recording update :chunks conj data)))))
                        (.addEventListener rec "error"
                                           (fn [_]
                                             (stop-tracks! stream)
                                             (clear-recording-state!)
                                             (st/swap-app! assoc-in [:composer :recording?] false)
                                             (st/swap-app! assoc-in [:composer :recording-sec] 0)
                                             (on-error "Ошибка записи")
                                             (when on-paint (on-paint))))
                        (.start rec 250)
                        (st/swap-app! assoc-in [:composer :recording?] true)
                        (st/swap-app! assoc-in [:composer :recording-sec] 0)
                        (when on-paint (on-paint))
                        (let [id (.setInterval js/window #(tick-recording! on-paint) 1000)]
                          (swap! !recording assoc :timer id)))
                      (catch :default err
                        (stop-tracks! stream)
                        (clear-recording-state!)
                        (st/swap-app! assoc-in [:composer :recording?] false)
                        (on-error (str "Микрофон: " (or (js-get err "message") err)))
                        (when on-paint (on-paint))))))
       (fn [err]
         (on-error (str "Микрофон: " (or (js-get err "message") err))))))))

(defn transcribe-blob!
  [blob model on-ok on-err]
  (let [fd (js/FormData.)
        fname (str "voice-" (.now js/Date.) ".webm")]
    (.append fd "audio" blob fname)
    (when model (.append fd "model" model))
    (api/pcatch
     (api/pthen (api/post-multipart! "/api/transcribe" fd)
                (fn [res]
                  (if (>= (.-status res) 400)
                    (on-err (or (get-in (.-body res) [:error :message]) "Ошибка распознавания"))
                    (on-ok (.-body res)))))
     #(on-err "Сеть при транскрипции"))))

(defn format-sec
  [n]
  (let [m (quot n 60)
        s (mod n 60)]
    (str m ":" (if (< s 10) (str "0" s) s))))