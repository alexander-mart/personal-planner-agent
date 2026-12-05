(ns planner.ui.audio
  (:require [planner.ui.api :as api]
            [planner.ui.state :as st]))

(defonce !recorder nil)
(defonce !chunks (atom []))
(defonce !timer nil)
(defonce !stream nil)

(defn- stop-timer!
  []
  (when-let [id !timer]
    (.clearInterval js/window id)
    (set! !timer nil)))

(defn- tick-recording!
  []
  (swap! st/!session update-in [:app :composer :recording-sec] inc))

(defn stop-recording!
  [cb on-paint]
  (stop-timer!)
  (when-let [rec !recorder]
    (set! (.-onstop rec)
          (fn []
            (let [blob (js/Blob. (clj->js @!chunks) #js {:type "audio/webm"})]
              (reset! !chunks [])
              (when !stream
                (.forEach (.-getTracks !stream) #(.stop %))
                (set! !stream nil))
              (st/swap-app! assoc-in [:composer :recording?] false)
              (when on-paint (on-paint))
              (cb blob))))
    (.stop rec)))

(defn start-recording!
  [on-error on-paint]
  (if-not (.-mediaDevices js/navigator)
    (on-error "MediaRecorder недоступен в этом браузере")
    (api/pcatch
     (api/pthen (.getUserMedia (.-mediaDevices js/navigator) #js {:audio true})
            (fn [stream]
              (set! !stream stream)
              (reset! !chunks [])
              (let [rec (js/MediaRecorder. stream)]
                (set! !recorder rec)
                (set! (.-ondataavailable rec)
                      (fn [e]
                        (when (.-size (.-data e))
                          (swap! !chunks conj (.-data e)))))
                (.start rec)
                (st/swap-app! assoc-in [:composer :recording?] true)
                (st/swap-app! assoc-in [:composer :recording-sec] 0)
                (when on-paint (on-paint))
                (set! !timer (.setInterval js/window
                                           #(do (tick-recording!)
                                                (when on-paint (on-paint)))
                                           1000)))))
     (fn [err]
       (on-error (str "Микрофон: " (.-message err)))))))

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