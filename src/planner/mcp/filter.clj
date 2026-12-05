(ns planner.mcp.filter
  (:require [clojure.data.json :as json]
            [planner.ai.budget :as budget]))

(def whitelist
  #{"list_events" "create_event" "update_event"
    "list_tasklists" "list_tasks" "create_task" "update_task" "complete_task"
    "get_task"})

(def read-only #{"list_events" "list_tasklists" "list_tasks" "get_task"})

(def short-descriptions
  {"list_events" "События календаря за период."
   "create_event" "Создать событие (черновик, не вызывать)."
   "update_event" "Изменить событие (черновик, не вызывать)."
   "list_tasklists" "Списки Google Tasks."
   "list_tasks" "Задачи в списке."
   "get_task" "Одна задача по id."
   "create_task" "Создать задачу (черновик, не вызывать)."
   "update_task" "Изменить задачу (черновик, не вызывать)."
   "complete_task" "Завершить задачу (черновик, не вызывать)."})

(defn trim-tool [tool]
  (let [name (or (:name tool) (get tool "name"))
        schema (or (:inputSchema tool) (:input_schema tool) (get tool "inputSchema") {})]
    {:type "function"
     :function {:name name
                :description (get short-descriptions name "MCP tool.")
                :parameters (if (map? schema) schema {:type "object" :properties {}})}}))

(defn filter-tools [raw-tools]
  (->> raw-tools
       (filter #(contains? whitelist (or (:name %) (get % "name"))))
       (map trim-tool)
       vec))

(defn filtered-json-token-estimate [raw-tools]
  (budget/estimate-tokens (json/write-str (filter-tools raw-tools))))