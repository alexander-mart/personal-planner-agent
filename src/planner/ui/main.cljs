(ns planner.ui.main
  (:require [cljs.reader :as reader]
            [planner.ui.api :as api]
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
                 app (-> data
                         (assoc :theme local-theme)
                         (assoc-in [:sse :connected?] true))]
             (theme/apply-theme! local-theme)
             (st/set-app! app)
             (swap! st/!session assoc :screen :app)
             (-> (api/get-edn "/api/models")
                 (.then (fn [m]
                          (swap! st/!session assoc :models m
                                 :models-empty? (empty? (:stt m)))))
                 (.catch (fn [_] nil))))
    :delta (st/merge-app! data)
    nil)
  (paint!))

(defn- register-sw!
  []
  (when (and (exists? js/navigator) (.-serviceWorker js/navigator))
    (.catch (.register (.-serviceWorker js/navigator) "/sw.js")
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
  (-> (js/fetch "/api/state"
        #js {:credentials "include"
             :headers #js {"Accept" "application/edn"}})
      (.then (fn [resp]
               (if (= 401 (.-status resp))
                 (swap! st/!session assoc :screen :login :app nil)
                 (-> (.text resp)
                     (.then reader/read-string)
                     (.then (fn [app]
                              (let [local-theme (theme/read-theme)
                                    full (-> app
                                             (assoc :theme local-theme)
                                             (assoc-in [:sse :connected?] false))]
                                (theme/apply-theme! local-theme)
                                (st/set-app! full)
                                (swap! st/!session assoc :screen :app)
                                (after-login!))))))))
      (.catch (fn [_]
                (swap! st/!session assoc :screen :login
                       :login-error "Не удалось связаться с сервером")))
      (.finally #(paint!))))

(defn login!
  []
  (let [pwd (:password @st/!session)]
    (-> (js/fetch "/api/login"
          #js {:method "POST"
               :credentials "include"
               :headers #js {"Content-Type" "application/edn" "Accept" "application/edn"}
               :body (pr-str {:password pwd})})
        (.then (fn [resp]
                 (if (= 204 (.-status resp))
                   (load-state!)
                   (-> (.text resp)
                       (.then reader/read-string)
                       (.then (fn [body]
                                (swap! st/!session assoc :login-error
                                       (get-in body [:error :message] "Ошибка входа")))))))
        (.catch (fn [_]
                  (swap! st/!session assoc :login-error "Ошибка сети")))
        (.finally #(paint!))))))

(defn logout!
  []
  (-> (js/fetch "/api/logout" #js {:method "POST" :credentials "include"})
      (.then (fn [_]
               (api/close-events!)
               (swap! st/!session assoc :screen :login :app nil :password "")))
      (.finally #(paint!))))

(defn init []
  (load-state!))

(defn refresh []
  (paint!))