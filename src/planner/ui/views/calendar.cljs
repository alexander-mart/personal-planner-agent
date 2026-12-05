(ns planner.ui.views.calendar
  (:require [planner.ui.api :as api]
            [planner.ui.state :as st]))

(defn- today-iso []
  (let [d (js/Date.)]
    (.slice (.toISOString d) 0 10)))

(defn- add-days [iso n]
  (let [d (js/Date. (str iso "T12:00:00Z"))]
    (.setUTCDate d (+ (.getUTCDate d) n))
    (.slice (.toISOString d) 0 10)))

(defn- load-calendar!
  [paint-fn view-mode]
  (let [from (today-iso)
        to (if (= view-mode :week) (add-days from 7) (add-days from 2))]
    (st/swap-app! assoc-in [:calendar :loading?] true)
    (paint-fn)
    (api/pfinally
     (api/pcatch
      (api/pthen (api/get-edn (str "/api/calendar?from=" from "&to=" to))
                 (fn [data]
                   (st/swap-app! assoc-in [:calendar :days] (or (:days data) []))
                   (st/swap-app! assoc-in [:calendar :error] nil)))
      (fn [err]
        (st/swap-app! assoc-in [:calendar :error]
                      (if (string? err) err "Календарь недоступен"))))
     (fn [_]
       (st/swap-app! assoc-in [:calendar :loading?] false)
       (paint-fn)))))

(defn view
  [app paint-fn]
  (let [cal (:calendar app)
        mode (or (:view cal) :today)]
    [:div {:class ["flex" "flex-col" "h-full" "px-4" "py-3"]}
     [:div {:class ["flex" "items-center" "justify-between" "mb-3"]}
      [:h2 {:class ["font-semibold"]} "Календарь"]
      [:div {:class ["flex" "gap-1" "text-sm"]}
       [:button {:class ["px-2" "py-1" "rounded" (when (= mode :today) "bg-muted")]
                 :on {:click (fn [_]
                               (st/swap-app! assoc-in [:calendar :view] :today)
                               (load-calendar! paint-fn :today))}}
        "Сегодня"]
       [:button {:class ["px-2" "py-1" "rounded" (when (= mode :week) "bg-muted")]
                 :on {:click (fn [_]
                               (st/swap-app! assoc-in [:calendar :view] :week)
                               (load-calendar! paint-fn :week))}}
        "Неделя"]
       [:button {:class ["text-sm" "underline" "ml-2"]
                 :on {:click (fn [_] (load-calendar! paint-fn mode))}}
        "↻"]]]
     (cond
       (:loading? cal) [:p {:class ["text-sm" "text-muted-foreground"]} "Загрузка…"]
       (:error cal) [:p {:class ["text-sm" "text-amber-700"]} (:error cal)]
       (empty? (:days cal)) [:p {:class ["text-sm" "text-muted-foreground"]} "Нет событий или API ещё не подключён."]
       :else
       (for [day (:days cal)]
         ^{:key (:date day)}
         [:div {:class ["mb-4"]}
          [:h3 {:class ["text-sm" "font-semibold" "mb-2" "uppercase" "text-muted-foreground"]}
           (:date day)]
          (if (seq (:items day))
            (for [ev (:items day)]
              ^{:key (:id ev)}
              [:div {:class ["text-sm" "py-1" "border-b"]}
               [:span {:class ["text-muted-foreground" "mr-2"]}
                (str (:start ev) " – " (:end ev))]
               (:summary ev)])
            [:p {:class ["text-sm" "text-muted-foreground"]} "Нет запланированных событий"])]))]))