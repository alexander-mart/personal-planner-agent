(ns planner.ui.views.chat
  (:require [clojure.string :as str]
            [planner.ui.api :as api]
            [planner.ui.audio :as audio]
            [planner.ui.state :as st]))

(declare paint!)

(defn- domain-label [d]
  (case d
    :calendar "Календарь"
    :tasks "Задачи"
    (name d)))

(defn- action-card [action idx]
  (let [pending? (= :pending (:status action))
        update-field! (fn [field-idx value]
                        (st/swap-app! update :actions
                                      (fn [actions]
                                        (update actions idx
                                                (fn [a]
                                                  (update a :fields
                                                          (fn [fields]
                                                            (assoc-in fields [field-idx :value] value))))))))
        approve! (fn []
                   (api/pcatch
                    (api/pthen (api/post-edn (str "/api/actions/" (:id action) "/approve")
                                             {:fields (:fields action)})
                               (fn [_] nil))
                    (fn [_]
                      (st/swap-app! assoc :error "Не удалось подтвердить действие")))
                   (paint!))
        reject! (fn []
                  (api/pfinally
                   (api/pcatch
                    (api/post-edn (str "/api/actions/" (:id action) "/reject") {})
                    (fn [_]
                      (st/swap-app! assoc :error "Не удалось отклонить действие")))
                   (fn [_] (paint!))))]
    [:div {:class ["border" "rounded-lg" "p-3" "mb-3" "bg-card" "shadow-sm"]}
     [:div {:class ["text-xs" "font-semibold" "uppercase" "text-muted-foreground" "mb-2"]}
      (str (domain-label (:domain action)) " · " (:title action))]
     (for [[fi field] (map-indexed vector (:fields action))]
       ^{:key (str (:key field) fi)}
       [:label {:class ["block" "text-xs" "mb-2"]}
        [:span {:class ["text-muted-foreground"]} (:label field)]
        [:input {:class ["w-full" "border" "rounded" "px-2" "py-1" "text-sm" "mt-1"]
                 :value (:value field)
                 :disabled (not pending?)
                 :on {:input (fn [e]
                               (update-field! fi (.. e -target -value)))}}]])
     (when (:error action)
       [:p {:class ["text-xs" "text-red-600" "mt-1"]} (:error action)])
     (when pending?
       [:div {:class ["flex" "gap-2" "justify-end" "mt-3"]}
        [:button {:class ["text-sm" "px-3" "py-1" "border" "rounded"]
                  :on {:click (fn [_] (reject!))}}
         "Отклонить"]
        [:button {:class ["text-sm" "px-3" "py-1" "rounded" "bg-primary" "text-primary-foreground"]
                  :on {:click (fn [_] (approve!))}}
         "✓ Approve"]])]))

(defn- message-row [msg]
  (let [user? (= :user (:role msg))
        label (if user? "Вы" "Агент")]
    [:div {:class ["mb-4" (when user? "text-right")]}
     [:p {:class ["text-xs" "text-muted-foreground" "mb-1"]} label]
     [:div {:class ["inline-block" "text-left" "rounded-lg" "px-3" "py-2" "text-sm"
                    (if user? ["bg-primary" "text-primary-foreground"] ["bg-muted"])]}
      (:content msg)]]))

(defn- cache-banner []
  (when (get-in @st/!session [:app :cache :expired?])
    [:div {:class ["mb-3" "p-3" "rounded-lg" "border" "border-amber-500" "bg-amber-50" "dark:bg-amber-950" "text-sm"]}
     [:p "Кэш сессии истёк. Начать новый чат со свежим срезом задач или продолжить с подгрузкой истории?"]
     [:div {:class ["flex" "gap-2" "mt-2"]}
      [:button {:class ["text-sm" "underline"]
                :on {:click (fn [_]
                              (swap! st/!session assoc :pending-cache-choice :new-chat)
                              (paint!))}}
       "Новый чат"]
      [:button {:class ["text-sm" "underline"]
                :on {:click (fn [_]
                              (swap! st/!session assoc :pending-cache-choice :continue)
                              (paint!))}}
       "Продолжить"]]]))

(defn- chats-sidebar [app]
  (when (get-in app [:chats :sidebar-open?])
    [:div {:class ["fixed" "inset-0" "z-40" "flex"]}
     [:div {:class ["absolute" "inset-0" "bg-black/40"]
            :on {:click (fn [_]
                          (st/swap-app! assoc-in [:chats :sidebar-open?] false)
                          (paint!))}}]
     [:aside {:class ["relative" "w-72" "max-w-full" "h-full" "bg-background" "border-r" "p-4" "shadow-lg"]}
      [:div {:class ["flex" "items-center" "justify-between" "mb-4"]}
       [:h2 {:class ["font-semibold"]} "Чаты"]
       [:button {:class ["text-sm" "text-primary"]
                 :on {:click (fn [_]
                               (api/pfinally
                                (api/pcatch
                                 (api/pthen (api/post-edn "/api/chats" {})
                                            (fn [_] nil))
                                 (fn [_]
                                   (st/swap-app! assoc :error "Не удалось создать чат")))
                                (fn [_] (paint!))))}}
        "+ Новый"]]
      (into [:div]
            (if (seq (get-in app [:chats :items]))
              (for [c (get-in app [:chats :items])]
                ^{:key (:id c)}
                [:button {:class ["block" "w-full" "text-left" "py-2" "px-2" "rounded" "text-sm"
                                  (when (= (:id c) (get-in app [:chats :active-id]))
                                    ["bg-muted" "font-medium"])]
                          :on {:click (fn [_]
                                        (st/swap-app! assoc-in [:chats :active-id] (:id c))
                                        (st/swap-app! assoc-in [:chats :sidebar-open?] false)
                                        (paint!))}}
                 (:title c)])
              [[:p {:class ["text-sm" "text-muted-foreground"]} "Чатов пока нет"]]))]]))

(defn- clear-transcribing!
  [paint-fn]
  (st/swap-app! assoc-in [:composer :transcribing?] false)
  (paint-fn))

(defn- stop-and-transcribe!
  [paint-fn]
  (audio/stop-recording!
   (fn [blob]
     (if (zero? (or (aget blob "size") 0))
       (do
         (st/swap-app! assoc :error "Не удалось прочитать запись")
         (clear-transcribing! paint-fn))
       (let [model (or (get-in @st/!session [:app :composer :stt-model])
                       (get-in @st/!session [:app :settings :stt-model]))
             ok (fn [res]
                  (st/swap-app! update-in [:composer :text] str (:text res) " ")
                  (clear-transcribing! paint-fn))
             err (fn [e]
                   (st/swap-app! assoc :error e)
                   (clear-transcribing! paint-fn))]
         (audio/transcribe-blob! blob model ok err))))
   paint-fn))

(defn- record-toggle!
  [paint-fn]
  (let [composer (get-in @st/!session [:app :composer])]
    (cond
      (:transcribing? composer) nil
      (audio/recording?) (stop-and-transcribe! paint-fn)
      :else (audio/start-recording!
             (fn [err]
               (st/swap-app! assoc :error err)
               (paint-fn))
             paint-fn))))

(defn- model-list [models k]
  (when models
    (or (get models k) (get models (name k)) [])))

(defn- save-llm-model!
  [value paint-fn]
  (st/swap-app! assoc-in [:settings :llm-model] value)
  (when (seq value)
    (api/pcatch
     (api/put-edn-raw "/api/settings" {:llm-model value})
     (fn [_] nil)))
  (paint-fn))

(defn- post-chat-with-id!
  [chat-id text opts]
  (let [on-cache (or (:pending-cache-choice @st/!session)
                     (get opts :on-cache-expired))]
    (swap! st/!session assoc :chat-streaming? true :pending-cache-choice nil)
    (api/post-chat-stream!
     (cond-> {:chat-id chat-id :text text}
       on-cache (assoc :on-cache-expired on-cache))
     (fn [ev data]
       (case ev
         :message (st/swap-app! update :messages conj data)
         :action (st/swap-app! update :actions conj data)
         :cache (st/swap-app! assoc :cache data)
         :delta (st/merge-app! data)
         :usage nil
         :status nil
         :done (swap! st/!session assoc :chat-streaming? false)
         nil)
       (paint!))
     (fn [kind body]
       (swap! st/!session assoc :chat-streaming? false)
       (case kind
         :cache-expired (st/swap-app! assoc-in [:cache :expired?] true)
         :http (st/swap-app! assoc :error (get-in body [:error :message] "Ошибка чата"))
         :network (st/swap-app! assoc :error "Сеть")
         nil)
       (paint!)))))

(defn- send-chat!
  [text opts]
  (let [chat-id (get-in @st/!session [:app :chats :active-id])]
    (if (seq (str chat-id))
      (post-chat-with-id! chat-id text opts)
      (api/pcatch
       (api/pthen (api/post-edn "/api/chats" {})
                  (fn [chat]
                    (st/swap-app! assoc-in [:chats :active-id] (:id chat))
                    (st/swap-app! update-in [:chats :items]
                                  (fn [items] (into (vec (or items [])) [chat])))
                    (post-chat-with-id! (:id chat) text opts)))
       (fn [_]
         (st/swap-app! assoc :error "Нет активного чата и не удалось создать новый")
         (paint!))))))

(defn view
  [app paint-fn]
  (set! paint! paint-fn)
  [:div {:class ["flex" "flex-col" "h-full"]}
   (chats-sidebar app)
   [:div {:class ["flex-1" "overflow-y-auto" "px-4" "py-3" "pb-2"]}
    (when-let [ttl (get-in app [:cache :ttl-remaining-sec])]
      (when (pos? ttl)
        [:p {:class ["text-xs" "text-muted-foreground" "mb-2"]}
         (str "Кэш активен (осталось " ttl " с) · ~"
              (get-in app [:cache :estimated-tokens] 0) " tok")]))
    (cache-banner)
    (for [msg (:messages app)]
      ^{:key (:id msg)} (message-row msg))
    (for [[i action] (map-indexed vector (:actions app))]
      ^{:key (:id action)} (action-card action i))]
   [:div {:class ["border-t" "p-3" "bg-background"]}
    [:textarea {:class ["w-full" "border" "rounded-lg" "px-3" "py-2" "text-sm" "min-h-[4rem]"]
                :placeholder "Текст сообщения…"
                :value (get-in app [:composer :text])
                :on {:input (fn [e]
                              (st/swap-app! assoc-in [:composer :text] (.. e -target -value))
                              (paint-fn))}}]
    [:div {:class ["flex" "flex-wrap" "items-center" "gap-2" "mt-2"]}
     (let [composer (:composer app)
           transcribing? (:transcribing? composer)
           recording? (or (audio/recording?) (:recording? composer))
           sec (if (audio/recording?)
                 (audio/recording-sec)
                 (get-in composer [:recording-sec] 0))]
       [:button {:class ["text-sm" "px-3" "py-2" "rounded"
                         (if recording? ["bg-red-600" "text-white"] ["border"])]
                 :disabled transcribing?
                 :on {:click (fn [_] (record-toggle! paint-fn))}}
        (cond
          transcribing? "Распознаю…"
          recording? (str "■ Стоп " (audio/format-sec sec))
          :else "🎤 Запись")])
     [:span {:class ["text-xs" "text-muted-foreground"]}
      (str "STT: " (or (get-in app [:composer :stt-model])
                       (get-in app [:settings :stt-model])
                       "—"))]
     [:select {:class ["text-xs" "border" "rounded" "px-1" "py-1" "max-w-[10rem]"]
               :value (or (get-in app [:settings :llm-model]) "")
               :on {:change (fn [e]
                              (save-llm-model! (.. e -target -value) paint-fn))}}
      [:option {:value ""} "—"]
      (for [m (model-list (:models @st/!session) :llm)]
        ^{:key (:id m)}
        [:option {:value (:id m)} (:id m)])]
     [:span {:class ["flex-1"]}]
     [:button {:class ["text-sm" "px-4" "py-2" "rounded" "bg-primary" "text-primary-foreground"
                       (when (:chat-streaming? @st/!session) "opacity-50")]
               :disabled (:chat-streaming? @st/!session)
               :on {:click (fn [_]
                             (let [t (str/trim (get-in app [:composer :text] ""))]
                               (when (seq t)
                                 (st/swap-app! assoc-in [:composer :text] "")
                                 (send-chat! t {})
                                 (paint-fn))))}}
      "➤"]]]])