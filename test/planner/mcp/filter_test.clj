(ns planner.mcp.filter-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [planner.mcp.filter :as filter]))

(defn- load-fixture []
  (-> "mcp_tools_list_fixture.json"
      io/resource
      slurp
      (json/read-str :key-fn keyword)))

(deftest filter-keeps-whitelist-only
  (let [tools (:tools (load-fixture))
        filtered (filter/filter-tools tools)
        names (set (map :name filtered))]
    (is (= #{"list-events" "create-event" "update-event" "list_tasklists" "list_tasks"
             "create_task" "update_task" "complete_task" "get_task"}
           names)
        "оставляет только инструменты из белого списка")
    (is (every? #(not (re-find #"\n.{40,}" (:description %))) filtered))))

(deftest filtered-json-under-600-tokens
  (let [tools (:tools (load-fixture))]
    (is (filter/filtered-under-token-limit? tools 600))
    (testing "оценка токенов"
      (let [json (filter/filtered-tools-json tools)
            est (filter/estimate-tokens json)]
        (is (< est 600) (str "получилось " est))))))