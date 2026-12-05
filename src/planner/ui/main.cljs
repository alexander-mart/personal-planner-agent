(ns planner.ui.main
  (:require [cljs.reader :as reader]
            [replicant.dom :as r]))

(declare login! logout!)

(defonce !ui
  (atom {:password ""
         :error nil
         :loading? true
         :app nil}))

(defn- fetch-edn [url opts]
  (-> (js/fetch url (clj->js opts))
      (.then #(.text %))
      (.then reader/read-string)))

(defn- set-password! [v]
  (swap! !ui assoc :password v :error nil))

(defn- render-root [ui]
  (if (:loading? ui)
    [:div {:class ["flex" "min-h-screen" "items-center" "justify-center" "p-4"]}
     [:p {:class ["text-sm" "text-gray-500"]} "Загрузка…"]]
    (if (get-in ui [:app :auth :logged-in?])
    [:div {:class ["min-h-screen" "flex" "flex-col"]}
     [:header {:class ["border-b" "px-4" "py-3" "flex" "items-center" "justify-between"]}
      [:h1 {:class ["text-lg" "font-semibold"]} "AI Planner"]
      [:button {:class ["text-sm" "underline"]
                :on {:click (fn [_] (logout!))}}
       "Выйти"]]
     [:main {:class ["p-4" "text-sm" "text-gray-600"]}
      "Каркас загружен. Вкладки чата и настроек — этапы 3–4."]]
    [:div {:class ["flex" "min-h-screen" "items-center" "justify-center" "p-4"]}
     [:form {:class ["w-full" "max-w-sm" "space-y-4" "border" "rounded-lg" "p-6" "shadow-sm"]
             :on {:submit (fn [e]
                             (.preventDefault e)
                             (login!))}}
      [:h1 {:class ["text-xl" "font-semibold" "text-center"]} "AI Planner"]
      [:p {:class ["text-sm" "text-gray-500" "text-center"]} "Вход по паролю"]
      [:input {:type "password"
               :name "password"
               :placeholder "Пароль"
               :class ["w-full" "border" "rounded" "px-3" "py-2"]
               :value (:password ui)
               :on {:input (fn [e]
                             (set-password! (.. e -target -value)))}}]
      (when (:error ui)
        [:p {:class ["text-sm" "text-red-600"]} (:error ui)])
      [:button {:type "submit"
                :class ["w-full" "rounded" "bg-black" "text-white" "py-2" "font-medium"]}
       "Войти"]]])))

(defn- paint! []
  (when-let [el (js/document.getElementById "app")]
    (r/render el (render-root @!ui))))

(defn load-state!
  []
  (swap! !ui assoc :loading? true)
  (-> (js/fetch "/api/state"
        #js {:credentials "include"
             :headers #js {"Accept" "application/edn"}})
      (.then (fn [resp]
               (if (= 401 (.-status resp))
                 (swap! !ui assoc :loading? false :app nil :error nil)
                 (-> (.text resp)
                     (.then reader/read-string)
                     (.then (fn [app]
                              (swap! !ui assoc :loading? false :app app :error nil)))))))
      (.catch (fn [_]
                (swap! !ui assoc :loading? false :error "Не удалось связаться с сервером")))
      (.finally #(paint!))))

(defn login!
  []
  (let [pwd (:password @!ui)]
    (-> (js/fetch "/api/login"
          #js {:method "POST"
               :credentials "include"
               :headers #js {"Content-Type" "application/edn"
                             "Accept" "application/edn"}
               :body (pr-str {:password pwd})})
        (.then (fn [resp]
                 (if (= 204 (.-status resp))
                   (load-state!)
                   (-> (.text resp)
                       (.then reader/read-string)
                       (.then (fn [body]
                                (swap! !ui assoc :error (get-in body [:error :message] "Ошибка входа"))
                                (paint!)))))))
        (.catch (fn [_]
                  (swap! !ui assoc :error "Ошибка сети")
                  (paint!))))))

(defn logout!
  []
  (-> (js/fetch "/api/logout"
        #js {:method "POST"
             :credentials "include"})
      (.then (fn [_]
               (swap! !ui assoc :app nil :password "" :error nil)
               (paint!)))))

(defn init
  []
  (load-state!))

(defn refresh
  []
  (paint!))