(ns planner.ui.shell
  (:require [planner.ui.state :as st]
            [planner.ui.theme :as theme]
            [planner.ui.views.calendar :as calendar]
            [planner.ui.views.chat :as chat]
            [planner.ui.views.settings :as settings]
            [planner.ui.views.tasks :as tasks]))

(defn- status-dot [ok?]
  [:span {:class ["inline-block" "w-2" "h-2" "rounded-full" "mr-1"
                  (if ok? "bg-green-500" "bg-gray-400")]}])

(defn- tab-btn [view id label paint-fn]
  [:button {:class ["flex-1" "py-3" "text-xs" "font-medium"
                    (if (= view id) "text-primary" "text-muted-foreground")]
            :on {:click (fn [_]
                          (st/swap-app! assoc :view id)
                          (paint-fn))}}
   label])

(defn app-shell
  [app paint-fn]
  (let [view (:view app)
        th (or (:theme app) :auto)]
    [:div {:class ["min-h-screen" "flex" "flex-col" "bg-background" "text-foreground"]}
     [:header {:class ["border-b" "px-4" "py-2" "flex" "items-center" "justify-between" "gap-2"
                        "sticky" "top-0" "z-30" "bg-background/95" "backdrop-blur"]}
      (when (= view :chat)
        [:button {:class ["text-sm" "font-medium" "shrink-0"]
                  :on {:click (fn [_]
                                (st/swap-app! update-in [:chats :sidebar-open?] not)
                                (paint-fn))}}
         "☰ Чаты"])
      [:h1 {:class ["text-base" "font-semibold" "flex-1" "text-center" "truncate"]}
       "AI Planner"]
      [:div {:class ["flex" "items-center" "gap-2" "shrink-0" "text-xs"]}
       [:span {:title "Google"}
        (status-dot (get-in app [:google :connected?]))
        "G"]
       [:button {:class ["px-2" "py-1" "rounded" "border" "text-xs"]
                 :on {:click (fn [_]
                               (let [next (theme/cycle-theme th)]
                                 (theme/save-theme! next)
                                 (theme/apply-theme! next)
                                 (st/swap-app! assoc :theme next)
                                 (paint-fn)))}}
        (theme/theme-label th)]]]
     (when (:error app)
       [:div {:class ["px-4" "py-2" "text-sm" "bg-red-100" "dark:bg-red-950" "text-red-800" "dark:text-red-200"]}
        (:error app)
        [:button {:class ["ml-2" "underline"]
                  :on {:click (fn [_]
                                (st/swap-app! assoc :error nil)
                                (paint-fn))}}
         "✕"]])
     [:main {:class ["flex-1" "flex" "flex-col" "min-h-0" "pb-16"]}
      (case view
        :chat (chat/view app paint-fn)
        :tasks (tasks/view app paint-fn)
        :calendar (calendar/view app paint-fn)
        :settings (settings/view app paint-fn)
        (chat/view app paint-fn))]
     [:nav {:class ["fixed" "bottom-0" "inset-x-0" "border-t" "bg-background" "flex" "z-30"]}
      (tab-btn view :chat "Чат" paint-fn)
      (tab-btn view :tasks "Задачи" paint-fn)
      (tab-btn view :calendar "Календарь" paint-fn)
      (tab-btn view :settings "Настройки" paint-fn)]]))