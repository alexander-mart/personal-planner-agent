(ns planner.ui.state)

(defn merge-delta
  [state delta]
  (reduce-kv
   (fn [m k v]
     (cond
       (nil? v) (dissoc m k)
       (and (map? v) (map? (get m k))) (assoc m k (merge-delta (get m k) v))
       :else (assoc m k v)))
   state
   delta))

(defonce !session
  (atom {:screen :loading
         :password ""
         :login-error nil
         :app nil
         :models nil
         :models-error nil
         :chat-streaming? false}))

(defn app-state
  []
  (:app @!session))

(defn swap-app!
  [f & args]
  (apply swap! !session update :app f args))

(defn set-app!
  [app]
  (swap! !session assoc :app app))

(defn merge-app!
  [delta]
  (swap! !session update :app #(merge-delta % delta)))

(defn models-stt-empty?
  "true только если каталог есть и список STT явно пуст."
  [models]
  (when models
    (let [stt (cond
                (contains? models :stt) (:stt models)
                (contains? models "stt") (get models "stt")
                :else ::absent)]
      (and (not= stt ::absent) (empty? stt)))))