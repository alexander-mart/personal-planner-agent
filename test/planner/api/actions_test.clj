(ns planner.api.actions-test
  (:require [clojure.data.json :as json]
            [clojure.test :refer [deftest is testing]]
            [planner.test-support :as ts]
            [planner.ai.loop :as agent-loop]
            [planner.ai.timeweb-prices :as prices]
            [planner.api.actions :as actions]
            [planner.db :as db]
            [planner.mcp.port :as mcp-port]
            [planner.server :as server]
            [planner.store :as store])
  (:import [java.util UUID]))

(defn- fixture-catalog []
  (prices/parse-cloud-catalog
   (slurp (clojure.java.io/resource "timeweb_cloud_models_fixture.json"))))

(defn mock-mcp-port [calls-atom]
  (reify mcp-port/McpPort
    (call-tool [_ tool-name tool-args]
      (swap! calls-atom conj {:tool tool-name :args tool-args})
      {:ok true})
    (list-filtered-tools [_]
      [{:name "create_task" :inputSchema {:type "object"}}])))

(defn mock-llm-http [_ _ body]
  {:status 200
   :body (json/write-str
          {:choices [{:message {:content
                                (json/write-str
                                 {:assistant_text "Готово"
                                  :proposed_actions
                                  [{:domain "tasks"
                                    :title "Новая задача"
                                    :fields [{:key "title" :label "Задача" :value "Молоко"}]
                                    :tool_name "create_task"
                                    :tool_args {:listId "list-1" :title "Молоко"}}]})}
                     :finish_reason "stop"}]
           :usage {:prompt_tokens 50 :completion_tokens 20}})})

(deftest message-to-draft-to-approve-calls-mcp
  (testing "цикл агента создаёт pending, approve вызывает MCP"
    (let [tmp (java.io.File/createTempFile "actions-" ".db")
          _ (.delete tmp)
          db-path (.getAbsolutePath tmp)
          cfg (assoc (ts/test-config db-path)
                     :timeweb-ai-base-url "https://gw.example/v1"
                     :timeweb-ai-api-key "key")
          calls (atom [])
          mcp (mock-mcp-port calls)
          {:keys [context datasource]} (server/create-app cfg {:mcp-port mcp
                                                                :catalog (fixture-catalog)
                                                                :http-fn mock-llm-http})
          chat-id (str (UUID/randomUUID))]
      (try
        (store/create-chat! datasource {:id chat-id})
        (let [turn (agent-loop/run-agent-turn
                    {:cfg cfg
                     :catalog (fixture-catalog)
                     :mcp mcp
                     :messages []
                     :prefix-text "Контекст\n\nЗапрос: купить молоко"
                     :max-tool-calls 8
                     :http-fn mock-llm-http
                     :model "openai/gpt-4o-mini"})
              draft (first (:proposed-actions turn))]
          (is (some? draft))
          (let [aid (str (UUID/randomUUID))
                _ (store/insert-action! datasource (assoc draft
                                                          :id aid
                                                          :chat-id chat-id
                                                          :message-id (str (UUID/randomUUID))
                                                          :status :pending))
                res (actions/approve! (assoc context :datasource datasource)
                                      aid [{:key :title :label "Задача" :value "Молоко 2.5%"}])]
            (is (= 200 (:status res)))
            (is (= :approved (:status (:body res))))
            (is (= 1 (count @calls)))
            (is (= "create_task" (:tool (first @calls))))
            (is (= "Молоко 2.5%" (get-in (first @calls) [:args :title])))))
        (finally
          (.delete tmp))))))