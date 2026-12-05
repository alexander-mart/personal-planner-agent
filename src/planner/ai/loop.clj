(ns planner.ai.loop
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [planner.ai.timeweb :as timeweb]
            [planner.mcp.client :as mcp]
            [planner.mcp.filter :as mcp-filter])
  (:import [java.util UUID]))

(defn- new-id [] (str (UUID/randomUUID)))

(defn system-prompt []
  (str "Ты личный планировщик. Мутирующие Google Tools вызывать запрещено. "
       "Верни JSON в content: {\"assistant_text\":\"...\", \"proposed_actions\":[...]}. "
       "Каждая proposed_action: domain (calendar|tasks), title, fields [{key,label,value}], "
       "tool_name, tool_args. Read-only tools допустимы."))

(defn parse-assistant-json [content]
  (when (seq content)
    (try
      (json/read-str content {:key-fn keyword})
      (catch Exception _
        (when-let [m (re-find #"\{[\s\S]*\}" content)]
          (try (json/read-str (first m) {:key-fn keyword})
               (catch Exception _ nil)))))))

(defn normalize-proposed-action [raw]
  (when (map? raw)
    {:domain (keyword (or (:domain raw) :tasks))
     :title (or (:title raw) "Действие")
     :fields (vec (or (:fields raw) []))
     :tool-name (or (:tool_name raw) (:tool-name raw))
     :tool-args (or (:tool_args raw) (:tool-args raw) {})}))

(defn extract-proposed-actions [body]
  (let [content (get-in body [:choices 0 :message :content])]
    (when-let [parsed (parse-assistant-json content)]
      (->> (or (:proposed_actions parsed) (:proposed-actions parsed) [])
           (map normalize-proposed-action)
           (remove nil?)
           vec))))

(defn tool-calls [body]
  (or (get-in body [:choices 0 :message :tool_calls])
      (get-in body [:choices 0 :message :tool-calls])
      []))

(defn run-agent-turn
  [{:keys [cfg catalog mcp messages prefix-text max-tool-calls http-fn model]}]
  (let [tools (mcp/list-tools-for-llm mcp)
        base-msgs (into [{:role "system" :content (system-prompt)}
                         {:role "user" :content prefix-text}]
                        messages)
        loop-fn (fn loop* [msgs tool-count]
                  (let [res (timeweb/chat-completions
                             {:base-url (:timeweb-ai-base-url cfg)
                              :api-key (:timeweb-ai-api-key cfg)
                              :model model
                              :messages msgs
                              :tools (when (seq tools) tools)}
                             :http-fn http-fn)
                        status (or (:status res) 0)
                        body (if (string? (:body res))
                               (json/read-str (:body res) {:key-fn keyword})
                               (:body res))]
                    (cond
                      (not= 200 status)
                      {:error {:code :gateway :message (str "chat " status)}
                       :usage nil :proposed-actions [] :assistant-text nil}

                      (seq (tool-calls body))
                      (let [tcs (tool-calls body)
                            assistant-msg (get-in body [:choices 0 :message])
                            tool-msgs (for [tc tcs
                                            :let [fn-name (get-in tc [:function :name])
                                                  args-str (get-in tc [:function :arguments])
                                                  args (try (json/read-str args-str {:key-fn keyword})
                                                            (catch Exception _ {}))]]
                                        (if (contains? mcp-filter/read-only fn-name)
                                          (let [result (mcp/call-tool! mcp fn-name args)]
                                            {:role "tool"
                                             :tool_call_id (:id tc)
                                             :content (json/write-str result)})
                                          {:role "tool"
                                           :tool_call_id (:id tc)
                                           :content (json/write-str
                                                     {:error "mutations disabled in agent loop"})}))
                            next-msgs (into msgs [assistant-msg] tool-msgs)
                            next-count (+ tool-count (count tcs))]
                        (if (>= next-count (or max-tool-calls 8))
                          {:assistant-text "Достигнут лимит read-only tool calls."
                           :proposed-actions []
                           :usage (timeweb/usage-from-response body)
                           :raw-body body}
                          (recur next-msgs next-count)))

                      :else
                      (let [parsed (parse-assistant-json (get-in body [:choices 0 :message :content]))
                            actions (extract-proposed-actions body)]
                        {:assistant-text (or (:assistant_text parsed)
                                             (:assistant-text parsed)
                                             (get-in body [:choices 0 :message :content]))
                         :proposed-actions actions
                         :usage (timeweb/usage-from-response body)
                         :raw-body body}))))]
    (loop-fn base-msgs 0)))