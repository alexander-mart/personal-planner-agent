(ns planner.google.snapshot
  (:require [planner.ai.budget :as budget]
            [planner.mcp.port :as port]))

(defn fetch-calendar-events
  [mcp]
  (let [res (port/call-tool mcp "list_events" {:days 7})]
    (or (:events res) (:items res) [])))

(defn fetch-tasks
  [mcp]
  (let [lists-res (port/call-tool mcp "list_tasklists" {})
        lists (or (:items lists-res) (:tasklists lists-res) [])
        all-tasks (mapcat (fn [l]
                            (let [list-id (:id l)
                                  title (:title l)
                                  tr (port/call-tool mcp "list_tasks" {:taskListId list-id
                                                                        :list-id list-id})]
                              (for [t (or (:items tr) (:tasks tr) [])]
                                (assoc t
                                       :list-id list-id
                                       :list-title title
                                       :status (keyword (or (:status t) "needs-action"))))))
                          lists)]
    {:tasklists lists :tasks (vec all-tasks)}))

(defn load-google-data
  [mcp]
  (let [{:keys [tasks tasklists]} (fetch-tasks mcp)
        events (budget/events-in-window (fetch-calendar-events mcp) 7)]
    {:events events :tasks tasks :tasklists tasklists}))