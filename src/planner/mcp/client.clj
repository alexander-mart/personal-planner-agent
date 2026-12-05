(ns planner.mcp.client
  (:require [clojure.data.json :as json]
            [planner.google.oauth :as oauth]
            [planner.mcp.filter :as filter]
            [planner.mcp.port :as port]))

(def ^:private calendar-tools #{"list-events" "create-event" "update-event"})
(def ^:private tasks-tools #{"list_tasklists" "list_tasks" "create_task" "update_task"
                             "complete_task" "get_task"})

(defonce ^:private pool (atom {:calendar nil :tasks nil :env-sig nil}))
(defonce ^:private plumcp-loaded? (atom false))

(defn- jdk21+?
  []
  (try
    (>= (Integer/parseInt (System/getProperty "java.specification.version")) 21)
    (catch Exception _ false)))

(defn- ensure-plumcp!
  []
  (when-not @plumcp-loaded?
    (require '[plumcp.core.api.entity-support :as es]
             '[plumcp.core.api.mcp-client :as mcp]
             '[plumcp.core.client.stdio-client-transport :as stdio])
    (reset! plumcp-loaded? true)))

(defn- plumcp-var [qualified-sym]
  (ensure-plumcp!)
  (let [ns-sym (symbol (namespace qualified-sym))
        var-sym (symbol (name qualified-sym))]
    (require ns-sym)
    (or (ns-resolve ns-sym var-sym)
        (throw (ex-info "PluMCP var not found" {:sym qualified-sym})))))

(defn- env-signature [env]
  (pr-str (sort env)))

(defn- parse-tool-content
  [result]
  (when result
    (let [content (or (:content result) (get result "content"))]
      (when (sequential? content)
        (some (fn [chunk]
                (let [text (or (:text chunk) (get chunk "text"))]
                  (when (seq text)
                    (try
                      (json/read-str text :key-fn keyword)
                      (catch Exception _ text)))))
              content)))))

(defn- start-client!
  [id command-tokens env]
  (when-not (jdk21+?)
    (throw (ex-info "PluMCP требует JDK 21+" {:java (System/getProperty "java.version")})))
  (let [stdio (plumcp-var 'plumcp.core.client.stdio-client-transport/run-command)
        make-mcp-client (plumcp-var 'plumcp.core.api.mcp-client/make-mcp-client)
        init! (plumcp-var 'plumcp.core.api.mcp-client/initialize-and-notify!)
        make-info (plumcp-var 'plumcp.core.api.entity-support/make-info)
        transport (stdio {:command-tokens command-tokens
                          :env env
                          :on-stderr-text (fn [line]
                                            (println (str "[MCP " id " stderr] " line)))
                          :on-server-exit (fn [code]
                                            (println (str "[MCP " id " exit] " code)))})
        client (make-mcp-client {:info (make-info (str "planner-" (name id)) "0.0.1")
                             :client-transport transport
                             :print-banner? false
                             :run-list-notifier? false})]
    (when-not (init! client {:on-jsonrpc-response-error-throw! true})
      (throw (ex-info "MCP initialize failed" {:server id})))
    client))

(defn stop-all!
  []
  (when @plumcp-loaded?
    (let [disconnect! (resolve 'plumcp.core.api.mcp-client/disconnect!)]
      (swap! pool (fn [{:keys [calendar tasks] :as p}]
                    (doseq [c [calendar tasks]]
                      (when (and c disconnect!)
                        (try (disconnect! c) (catch Exception _ nil))))
                    (assoc p :calendar nil :tasks nil :env-sig nil))))))

(defn restart!
  [cfg creds]
  (stop-all!)
  (let [env (oauth/google-env-for-mcp cfg creds)
        sig (env-signature env)
        calendar (start-client! :calendar
                              ["npx" "-y" "@cocal/google-calendar-mcp" "start"]
                              env)
        tasks (start-client! :tasks
                             ["npx" "-y" "mcp-google-tasks"]
                             env)]
    (reset! pool {:calendar calendar :tasks tasks :env-sig sig})
    {:calendar calendar :tasks tasks}))

(defn ensure-started!
  [ds cfg]
  (when-let [creds (oauth/ensure-access-token ds cfg)]
    (let [env (oauth/google-env-for-mcp cfg creds)
          sig (env-signature env)]
      (when (or (nil? (:calendar @pool))
                (not= sig (:env-sig @pool)))
        (restart! cfg creds))
      creds)))

(defn- pick-client [mcp-tool-name]
  (cond
    (contains? calendar-tools mcp-tool-name) (:calendar @pool)
    (contains? tasks-tools mcp-tool-name) (:tasks @pool)
    :else nil))

(defn- call-tool!*
  [ds cfg spec-tool-name args]
  (when-not (ensure-started! ds cfg)
    (throw (ex-info "Google not connected" {:code :conflict})))
  (let [mcp-name (get filter/spec->mcp spec-tool-name spec-tool-name)
        client (pick-client mcp-name)
        call-tool (plumcp-var 'plumcp.core.api.mcp-client/call-tool)]
    (when-not client
      (throw (ex-info "Unknown tool server" {:tool spec-tool-name})))
    (let [wire-args (into {}
                          (map (fn [[k v]]
                                 [(if (keyword? k) (name k) (str k)) v])
                               args))
          result (call-tool client mcp-name wire-args
                            {:on-jsonrpc-response-error-throw! true})]
      (or (parse-tool-content result) result))))

(defn list-all-tools
  [ds cfg]
  (when (ensure-started! ds cfg)
    (let [list-tools (plumcp-var 'plumcp.core.api.mcp-client/list-tools)]
      (concat
       (or (some-> (:calendar @pool) (list-tools {:on-jsonrpc-response-error-throw! true})
                   :tools)
           [])
       (or (some-> (:tasks @pool) (list-tools {:on-jsonrpc-response-error-throw! true})
                   :tools)
           [])))))

(defn call-tool!
  ([mcp tool-name tool-args]
   (port/call-tool mcp tool-name tool-args))
  ([ds cfg spec-tool-name args]
   (call-tool!* ds cfg spec-tool-name args)))

(defn list-tools-for-llm
  [mcp]
  (mapv (fn [{:keys [name description inputSchema]}]
          {:type "function"
           :function {:name (or (get filter/mcp->spec name) name)
                      :description (or description "MCP tool.")
                      :parameters (or inputSchema {:type "object" :properties {}})}})
        (filter/filter-tools (port/list-filtered-tools mcp))))

(defn read-only-tool?
  [name]
  (contains? filter/read-only name))

(defn live-port
  "McpPort для прод-сервера: вызовы через STDIO PluMCP (нужен JDK 21+)."
  [ds cfg]
  (reify port/McpPort
    (call-tool [_ tool-name tool-args]
      (try
        (call-tool!* ds cfg tool-name tool-args)
        (catch Exception e
          {:error (.getMessage e)})))
    (list-filtered-tools [_]
      (try
        (filter/filter-tools (or (list-all-tools ds cfg) []))
        (catch Exception e
          (println (str "[MCP list-tools] " (.getMessage e)))
          [])))))
