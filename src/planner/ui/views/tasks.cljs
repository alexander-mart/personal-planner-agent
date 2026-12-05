(ns planner.ui.views.tasks
  (:require [planner.ui.api :as api]
            [planner.ui.state :as st]))

(defn- load-tasks!
  [paint-fn]
  (st/swap-app! assoc-in [:tasks :loading?] true :error nil)
  (paint-fn)
  (api/pfinally
   (api/pcatch
    (api/pthen (api/get-edn "/api/tasks?list-id=all")
               (fn [data]
                 (st/swap-app! assoc-in [:tasks :items] (or (:items data) []))
                 (st/swap-app! assoc-in [:tasks :loading?] false)))
    (fn [err]
      (st/swap-app! assoc-in [:tasks :loading?] false)
      (st/swap-app! assoc-in [:tasks :error]
                    (if (string? err) err "Не удалось загрузить задачи"))))
   (fn [_] (paint-fn))))

(defn view
  [app paint-fn]
  (let [tasks (:tasks app)]
    [:div {:class ["flex" "flex-col" "h-full" "px-4" "py-3"]}
     [:div {:class ["flex" "items-center" "justify-between" "mb-3"]}
      [:h2 {:class ["font-semibold"]} "Задачи"]
      [:div {:class ["flex" "gap-2"]}
       [:button {:class ["text-sm" "px-2" "py-1" "border" "rounded"]
                 :on {:click (fn [_] (load-tasks! paint-fn))}}
        "↻"]
       [:button {:class ["text-sm" "px-2" "py-1" "rounded" "bg-primary" "text-primary-foreground"]
                 :on {:click (fn [_]
                               (api/pfinally
                                (api/pcatch
                                 (api/post-edn "/api/tasks" {:title "Новая задача"})
                                 (fn [err]
                                   (st/swap-app! assoc :error
                                                 (if (string? err) err "Не удалось создать задачу"))))
                                (fn [_] (load-tasks! paint-fn))))}}
        "+ Новая"]]]
     (cond
       (:loading? tasks) [:p {:class ["text-sm" "text-muted-foreground"]} "Загрузка…"]
       (:error tasks) [:p {:class ["text-sm" "text-amber-700" "dark:text-amber-400"]} (:error tasks)]
       (empty? (:items tasks)) [:p {:class ["text-sm" "text-muted-foreground"]} "Список пуст или API ещё не подключён."]
       :else
       (for [t (:items tasks)]
         ^{:key (:id t)}
         [:div {:class ["border-b" "py-3" "text-sm"]}
          [:p {:class ["font-medium"]}
           (if (= :completed (:status t)) "✓ " "☐ ")
           (:title t)]
          [:p {:class ["text-xs" "text-muted-foreground" "mt-1"]}
           (str "Срок: " (or (:due t) "—") " · Список: " (or (:list-title t) "—"))]]))]))