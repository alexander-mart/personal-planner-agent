(ns planner.ui.main
  (:require [cljs.reader :as reader]
            [planner.ui.api :as api]
            [planner.ui.audio :as audio]
            [planner.ui.shell :as shell]
            [planner.ui.state :as st]
            [planner.ui.theme :as theme]
            [planner.ui.views.settings :as settings]
            [replicant.dom :as r]))

(declare login!)

(defn- paint! []
  (when-let [el (js/document.getElementById "app")]
    (let [s @st/!session]
      (r/render el
                (cond
                  (= :loading (:screen s))
                  [:div {:class ["flex" "min-h-screen" "items-center" "justify-center"]}
                   [:p {:class ["text-sm" "text-muted-foreground"]} "Загрузка…"]]

                  (not (get-in s [:app :auth :logged-in?]))
                  [:div {:class ["flex" "min-h-screen" "items-center" "justify-center" "p-4"]}
                   [:form {:class ["w-full" "max-w-sm" "space-y-4" "border" "rounded-lg" "p-6" "shadow-sm"]
                           :on {:submit (fn [e]
                                          (.preventDefault e)
                                          (login!))}}
                    [:h1 {:class ["text-xl" "font-semibold" "text-center"]} "AI Planner"]
                    [:p {:class ["text-sm" "text-muted-foreground" "text-center"]} "Вход по паролю"]
                    [:input {:type "password"
                             :placeholder "Пароль"
                             :class ["w-full" "border" "rounded" "px-3" "py-2"]
                             :value (:password s)
                             :on {:input (fn [e]
                                           (swap! st/!session assoc :password (.. e -target -value)
                                                  :login-error nil))}}]
                    (when (:login-error s)
                      [:p {:class ["text-sm" "text-red-600"]} (:login-error s)])
                    [:button {:type "submit"
                              :class ["w-full" "rounded" "bg-primary" "text-primary-foreground" "py-2" "font-medium"]}
                     "Войти"]]]

                  :else (shell/app-shell (:app s) paint!))))))

(defn- on-sse-event [ev data]
  (case ev
    :hello (let [local-theme (theme/read-theme)
                 local-text (get-in @st/!session [:app :composer :text])
                 app (-> data
                         (assoc :theme local-theme)
                         (assoc-in [:sse :connected?] true))]
             (theme/apply-theme! local-theme)
             (st/set-app! app)
             (when (audio/recording?)
               (st/swap-app! assoc-in [:composer :recording?] true)
               (st/swap-app! assoc-in [:composer :recording-sec] (audio/recording-sec)))
             (when (seq (str local-text))
               (st/swap-app! assoc-in [:composer :text] local-text))
             (swap! st/!session assoc :screen :app)
             (api/pcatch
              (api/pthen (api/get-edn "/api/models")
                         (fn [m]
                           (swap! st/!session assoc :models m
                                  :models-empty? (st/models-stt-empty? m))))
              (fn [_] nil)))
    :delta (st/merge-app! data)
    nil)
  (paint!))

(defn- register-sw!
  []
  (when (and (exists? js/navigator) (.-serviceWorker js/navigator))
    (api/pcatch (.register (.-serviceWorker js/navigator) "/sw.js")
                 (fn [_] nil))))

(defn- after-login!
  []
  (api/connect-events! on-sse-event)
  (register-sw!)
  (settings/load-models! paint!))

(defn load-state!
  []
  (swap! st/!session assoc :screen :loading)
  (paint!)
  (api/pfinally
   (api/pcatch
    (api/pthen (js/fetch "/api/state"
                         #js {:credentials "include"
                              :headers #js {"Accept" "application/edn"}})
              (fn [resp]
                (if (= 401 (.-status resp))
                  (swap! st/!session assoc :screen :login :app nil)
                  (api/pthen (.text resp)
                             (fn [text]
                               (let [app (reader/read-string text)
                                     local-theme (theme/read-theme)
                                     full (-> app
                                              (assoc :theme local-theme)
                                              (assoc-in [:sse :connected?] false))]
                                 (theme/apply-theme! local-theme)
                                 (st/set-app! full)
                                 (swap! st/!session assoc :screen :app)
                                 (after-login!))))))
    (fn [_]
      (swap! st/!session assoc :screen :login
             :login-error "Не удалось связаться с сервером")))
   #(paint!))))

(defn login!
  []
  (let [pwd (:password @st/!session)]
    (api/pfinally
     (api/pcatch
      (api/pthen (js/fetch "/api/login"
                           #js {:method "POST"
                                :credentials "include"
                                :headers #js {"Content-Type" "application/edn"
                                              "Accept" "application/edn"}
                                :body (pr-str {:password pwd})})
                (fn [resp]
                  (if (= 204 (.-status resp))
                    (load-state!)
                    (api/pthen (.text resp)
                               (fn [text]
                                 (let [body (reader/read-string text)]
                                   (swap! st/!session assoc :login-error
                                          (get-in body [:error :message] "Ошибка входа"))))))))
      (fn [_]
        (swap! st/!session assoc :login-error "Ошибка сети")))
     #(paint!))))

(defn logout!
  []
  (api/pfinally
   (api/pthen (js/fetch "/api/logout" #js {:method "POST" :credentials "include"})
              (fn [_]
                (api/close-events!)
                (swap! st/!session assoc :screen :login :app nil :password "")))
   #(paint!)))

(defn init []
  (load-state!))

(defn refresh []
  (paint!))