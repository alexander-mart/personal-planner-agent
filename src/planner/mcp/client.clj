(ns planner.mcp.client
  (:require [planner.mcp.filter :as filter]
            [planner.mcp.port :as port]))

(defn call-tool!
  [mcp tool-name tool-args]
  (port/call-tool mcp tool-name tool-args))

(defn list-tools-for-llm
  [mcp]
  (filter/filter-tools (port/list-filtered-tools mcp)))

(defn read-only-tool?
  [name]
  (contains? filter/read-only name))