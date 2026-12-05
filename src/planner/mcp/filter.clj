(ns planner.mcp.filter
  (:require [clojure.data.json :as json]
            [clojure.string :as str]))

;; имя SPEC (agent whitelist) → фактическое имя MCP
(def spec->mcp
  {"list_events" "list-events"
   "create_event" "create-event"
   "update_event" "update-event"
   "list_tasklists" "list_tasklists"
   "list_tasks" "list_tasks"
   "create_task" "create_task"
   "update_task" "update_task"
   "complete_task" "complete_task"
   "get_task" "get_task"})

(def whitelist (set (keys spec->mcp)))

(def mcp->spec (into {} (map (fn [[k v]] [v k]) spec->mcp)))

(defn estimate-tokens [s]
  (long (Math/ceil (* (count (str s)) 0.55))))

(defn- mcp-tool-name [tool]
  (or (:name tool) (get tool "name")))

(defn- short-phrase
  [s]
  (let [t (str/trim (or s ""))
        cut (or (first (str/split t #"[.!?\n]\s*" 2)) t)]
    (cond
      (str/blank? t) "Tool"
      (> (count cut) 18) (str (subs cut 0 15) "...")
      :else cut)))

(defn- shrink-property
  [node]
  {:type (or (:type node) (get node "type") "string")
   :description "Arg."})

(defn- shrink-schema
  [node]
  (when (map? node)
    (let [props (or (:properties node) (get node "properties"))
          req (vec (or (:required node) (get node "required")))
          keep (if (seq req)
                 (select-keys props req)
                 props)]
      {:type "object"
       :properties (into {}
                         (map (fn [[pk pv]] [pk (shrink-property pv)])
                              keep))})))

(defn- normalize-tool-name [tool-name]
  (or (get spec->mcp tool-name) tool-name))

(defn filter-tool
  [tool]
  (let [raw-name (mcp-tool-name tool)
        spec-name (or (get mcp->spec raw-name) raw-name)]
    (when (contains? whitelist spec-name)
      {:name (normalize-tool-name spec-name)
       :description (short-phrase (or (:description tool) (get tool "description")))
       :inputSchema (shrink-schema (or (:inputSchema tool) (get tool "inputSchema")))})))

(defn filter-tools
  [tools]
  (->> tools
       (keep filter-tool)
       (vec)))

(defn filtered-tools-json
  [tools]
  (json/write-str {:tools (filter-tools tools)} {:escape-unicode false}))

(defn filtered-under-token-limit?
  [tools max-tokens]
  (<= (estimate-tokens (filtered-tools-json tools)) max-tokens))

(def read-only #{"list_events" "list_tasklists" "list_tasks" "get_task"})
