(ns planner.api.tasks
  (:require [clojure.string :as str]
            [planner.mcp.client :as mcp]))

(defn- error-response [e]
  (let [data (ex-data e)
        code (or (:code data) :mcp-error)]
    (cond
      (= code :conflict)
      {:status 409 :body {:error {:code :conflict :message "Google не подключён"}}}
      :else
      {:status 502 :body {:error {:code :mcp-error :message (.getMessage e)}}})))

(defn- task-status [s]
  (if (= s "completed") :completed :needs-action))

(defn- due-date [due]
  (when (seq (str due))
    (if-let [m (re-find #"^(\d{4}-\d{2}-\d{2})" (str due))]
      (second m)
      (str due))))

(defn- normalize-task [task list-id list-title]
  {:id (or (:id task) (get task "id"))
   :list-id list-id
   :list-title list-title
   :title (or (:title task) (get task "title") "")
   :notes (or (:notes task) (get task "notes"))
   :due (due-date (or (:due task) (get task "due")))
   :status (task-status (or (:status task) (get task "status")))})

(defn- tasklists [ds cfg]
  (let [raw (mcp/call-tool! ds cfg "list_tasklists" {})]
    (cond
      (sequential? raw) raw
      (map? raw) (or (:items raw) (:tasklists raw) (:tasks raw) [raw])
      :else [])))

(defn- tasks-for-list [ds cfg list-id]
  (let [raw (mcp/call-tool! ds cfg "list_tasks" {:tasklist_id list-id})]
    (cond
      (sequential? raw) raw
      (map? raw) (or (:items raw) (:tasks raw) [])
      :else [])))

(defn list-tasklists-handler
  [{:keys [datasource config]}]
  (try
    (let [lists (tasklists datasource config)]
      {:status 200
       :body {:items (mapv (fn [tl]
                             {:id (or (:id tl) (get tl "id"))
                              :title (or (:title tl) (get tl "title") "")})
                           lists)}})
    (catch Exception e
      (error-response e))))

(defn list-tasks-handler
  [{:keys [datasource config query-params]}]
  (try
    (let [list-id (or (get query-params "list-id") (get query-params "list_id") "all")
          lists (tasklists datasource config)
          pairs (if (or (str/blank? list-id) (= list-id "all"))
                  (map (fn [tl]
                         [(or (:id tl) (get tl "id"))
                          (or (:title tl) (get tl "title") "")])
                       lists)
                  (let [match (first (filter #(= list-id (str (or (:id %) (get % "id")))) lists))]
                    (if match
                      [[(or (:id match) (get match "id"))
                        (or (:title match) (get match "title") "")]]
                      [])))
          items (mapcat (fn [[id title]]
                          (map #(normalize-task % id title)
                               (tasks-for-list datasource config id)))
                        pairs)]
      {:status 200 :body {:items items}})
    (catch Exception e
      (error-response e))))

(defn- mcp-args-create [body]
  (cond-> {}
    (:list-id body) (assoc :tasklist_id (:list-id body))
    (:title body) (assoc :title (:title body))
    (:notes body) (assoc :notes (:notes body))
    (:due body) (assoc :due (:due body))))

(defn create-task-handler
  [{:keys [datasource config body]}]
  (try
    (let [b (or body {})
          task (mcp/call-tool! datasource config "create_task" (mcp-args-create b))
          list-id (:list-id b)
          lists (tasklists datasource config)
          list-title (or (:title (first (filter #(= list-id (str (or (:id %) (get % "id")))) lists)))
                         "")]
      {:status 200
       :body (normalize-task task list-id list-title)})
    (catch Exception e
      (error-response e))))

(defn patch-task-handler
  [{:keys [datasource config path-params body]}]
  (try
    (let [id (:id path-params)
          b (or body {})
          tasklist-id (or (:list-id b) (:tasklist_id b) "@default")
          args (cond-> {:task_id id :tasklist_id tasklist-id}
                 (:title b) (assoc :title (:title b))
                 (:notes b) (assoc :notes (:notes b))
                 (:due b) (assoc :due (:due b)))
          task (mcp/call-tool! datasource config "update_task" args)]
      {:status 200
       :body (normalize-task task tasklist-id "")})
    (catch Exception e
      (error-response e))))

(defn complete-task-handler
  [{:keys [datasource config path-params query-params]}]
  (try
    (let [id (:id path-params)
          tasklist-id (or (get query-params "list-id") (get query-params "tasklist_id") "@default")
          task (mcp/call-tool! datasource config "complete_task"
                               {:task_id id :tasklist_id tasklist-id})]
      {:status 200
       :body (normalize-task task tasklist-id "")})
    (catch Exception e
      (error-response e))))