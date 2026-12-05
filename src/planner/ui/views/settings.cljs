(ns planner.ui.views.settings
  (:require [planner.ui.api :as api]
            [planner.ui.state :as st]))

(defn- rub-per-token [cost-in]
  (if cost-in
    (str (.toFixed (* (double cost-in) 1000) 4) " ₽/1k tok")
    "—"))

(defn- model-list [models k]
  (when models
    (or (get models k) (get models (name k)) [])))

(defn- save-model-setting!
  [setting-key value]
  (st/swap-app! assoc-in [:settings setting-key] value)
  (when (= setting-key :stt-model)
    (st/swap-app! assoc-in [:composer :stt-model] value))
  (when (seq value)
    (api/pcatch
     (api/put-edn-raw "/api/settings" {setting-key value})
     (fn [_] nil))))

(defn load-models!
  "Загружает кэш каталога с сервера (без повторного запроса к Timeweb)."
  ([paint-fn]
   (api/pfinally
    (api/pcatch
     (api/pthen (api/get-edn "/api/models")
                (fn [m]
                  (swap! st/!session assoc :models m :models-error nil
                         :models-empty? (st/models-stt-empty? m))))
    (fn [err]
       (swap! st/!session assoc :models nil
              :models-error (if (string? err) err "Не удалось загрузить каталог моделей")
              :models-empty? false)))
    (fn [_] (when paint-fn (paint-fn)))))
  ([]
   (load-models! nil)))

(defn refresh-models!
  "Просит сервер обновить каталог из Timeweb Cloud API."
  [paint-fn]
  (swap! st/!session assoc :models-loading? true :models-error nil :models-empty? false)
  (when paint-fn (paint-fn))
  (api/pfinally
   (api/pcatch
    (api/pthen (api/post-edn-raw "/api/models/refresh" {})
               (fn [res]
                 (let [status (.-status res)
                       body (.-body res)]
                   (if (>= status 400)
                     (swap! st/!session assoc :models nil
                            :models-error (or (get-in body [:error :message])
                                              "Не удалось обновить каталог моделей")
                            :models-empty? false)
                     (swap! st/!session assoc :models body :models-error nil
                            :models-empty? (st/models-stt-empty? body))))))
    (fn [_]
      (swap! st/!session assoc :models nil
             :models-error "Не удалось обновить каталог моделей"
             :models-empty? false)))
   (fn [_]
     (swap! st/!session assoc :models-loading? false)
     (when paint-fn (paint-fn)))))

(defn view
  [app paint-fn]
  (let [models (:models @st/!session)
        models-err (:models-error @st/!session)
        models-loading? (:models-loading? @st/!session)
        models-empty? (:models-empty? @st/!session)
        stt (model-list models :stt)
        llm (model-list models :llm)
        google (:google app)
        settings (:settings app)]
    [:div {:class ["flex" "flex-col" "h-full" "px-4" "py-3" "overflow-y-auto" "pb-24"]}
     [:h2 {:class ["font-semibold" "mb-4"]} "Настройки"]
     [:section {:class ["mb-6"]}
      [:h3 {:class ["text-xs" "font-semibold" "uppercase" "text-muted-foreground" "mb-2"]}
       "1. Интеграция Google"]
      [:p {:class ["text-sm" "mb-2"]}
       (if (:connected? google)
         (str "● Подключено" (when (:email google) (str " (" (:email google) ")")))
         "○ Не подключено")]
      [:div {:class ["flex" "flex-wrap" "gap-2"]}
       [:a {:class ["text-sm" "px-3" "py-1" "border" "rounded" "inline-block"]
            :href "/api/auth/google/login"}
        "Переподключить Google OAuth"]
       [:button {:class ["text-sm" "px-3" "py-1" "border" "rounded"]
                 :on {:click (fn [_]
                               (api/pcatch
                                (api/post-edn "/api/auth/google/disconnect" {})
                                (fn [_]
                                  (st/swap-app! assoc :error "Не удалось отключить Google"))))}}
        "Отключить"]]]
     [:section {:class ["mb-6"]}
      [:h3 {:class ["text-xs" "font-semibold" "uppercase" "text-muted-foreground" "mb-2"]}
       "2. Распознавание речи (STT)"]
      [:div {:class ["flex" "flex-wrap" "items-center" "gap-2" "mb-2"]}
       (if models-loading?
         [:span {:class ["text-sm" "text-muted-foreground"]} "Обновляю каталог…"]
         [:button {:class ["text-sm" "text-primary" "underline"]
                   :on {:click (fn [_] (refresh-models! paint-fn))}}
          "Обновить каталог моделей"])]
      (when models-err
        [:p {:class ["text-sm" "text-red-600" "mb-2"]} models-err])
      (when (and models-empty? (not models-loading?) (not models-err))
        [:p {:class ["text-sm" "text-muted-foreground" "mb-2"]}
         "В каталоге нет моделей распознавания речи (STT)."])
      [:label {:class ["block" "text-sm" "mb-1"]} "Модель по умолчанию"]
      [:select {:class ["w-full" "border" "rounded" "px-2" "py-2" "text-sm" "mb-2"]
                :value (or (:stt-model settings) "")
                :on {:change (fn [e]
                              (save-model-setting! :stt-model (.. e -target -value)))}}
       [:option {:value ""} "—"]
       (for [m stt]
         ^{:key (:id m)}
         [:option {:value (:id m)}
          (str (:id m) " (" (rub-per-token (:cost-in m)) ")")])]
      [:label {:class ["block" "text-sm" "mb-1" "mt-2"]} "Модель чата"]
      [:select {:class ["w-full" "border" "rounded" "px-2" "py-2" "text-sm" "mb-2"]
                :value (or (:llm-model settings) "")
                :on {:change (fn [e]
                              (save-model-setting! :llm-model (.. e -target -value)))}}
       [:option {:value ""} "—"]
       (for [m llm]
         ^{:key (:id m)}
         [:option {:value (:id m)}
          (str (:id m) " (" (rub-per-token (:cost-in m)) ")")])]]
     [:section {:class ["mb-6"]}
      [:h3 {:class ["text-xs" "font-semibold" "uppercase" "text-muted-foreground" "mb-2"]}
       "3. Бюджет контекста и кэш"]
      [:p {:class ["text-sm"]}
       "Лимит контекста: " (:max-context-tokens settings) " токенов"]
      [:p {:class ["text-sm" "mt-1"]}
       "TTL кэша сессии: " (:cache-ttl-sec settings) " сек"]]
     [:section {:class ["mb-6"]}
      [:h3 {:class ["text-xs" "font-semibold" "uppercase" "text-muted-foreground" "mb-2"]}
       "4. Расход токенов"]
      (let [u (get-in settings [:usage :today])
            m (get-in settings [:usage :month])]
        [:div {:class ["text-sm" "space-y-1"]}
         [:p "Сегодня: " (:rub u) " ₽ (STT: " (:stt-rub u) " | LLM: " (:llm-rub u) ")"]
         [:p "За месяц: " (:rub m) " ₽ · " (:tokens m) " tok"]
         [:button {:class ["text-sm" "underline" "mt-2"]
                   :on {:click (fn [_]
                                 (api/pcatch
                                  (api/post-edn "/api/usage/reset" {})
                                  (fn [_]
                                    (st/swap-app! assoc :error "Не удалось сбросить статистику"))))}}
          "Сбросить статистику"]])]]))