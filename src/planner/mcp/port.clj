(ns planner.mcp.port)

(defprotocol McpPort
  (call-tool [this tool-name tool-args])
  (list-filtered-tools [this]))

(defn noop-port
  []
  (reify McpPort
    (call-tool [_ _ _]
      {:error "mcp unavailable"})
    (list-filtered-tools [_]
      [])))