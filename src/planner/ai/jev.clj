(ns planner.ai.jev
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [planner.ai.timeweb :as timeweb]))

(def jev-model "jev-latest")

(defn jev-system-prompt []
  "Классифицируй намерение пользователя. Ответь строго JSON:
{\"intent\":\"create_task|move_event|plan_day|query\",\"target_lists\":[\"имя списка\"]}
target_lists — 1–2 названия из переданного списка.")

(defn route
  [{:keys [base-url api-key user-text list-titles http-fn]}]
  (let [messages [{:role "system" :content (jev-system-prompt)}
                  {:role "user"
                   :content (str "Списки задач: " (pr-str list-titles)
                                 "\nЗапрос: " user-text)}]
        res (timeweb/chat-completions
             {:base-url base-url :api-key api-key :model jev-model :messages messages
              :response-format {:type "json_object"}}
             :http-fn http-fn)]
    (when res
      (let [status (or (:status res) 0)
            body (if (string? (:body res))
                   (json/read-str (:body res) {:key-fn keyword})
                   (:body res))]
        (when (= 200 status)
          (let [content (get-in body [:choices 0 :message :content])
                parsed (try
                         (json/read-str content {:key-fn keyword})
                         (catch Exception _))
                intent-kw (keyword (or (:intent parsed) :query))
                lists (vec (map str (or (:target_lists parsed)
                                         (:target-lists parsed)
                                         [])))
                usage (timeweb/usage-from-response body)]
            {:intent intent-kw
             :target-lists lists
             :usage usage
             :raw-body body}))))))

(defn parse-or-default [jev-result]
  (or jev-result {:intent :query :target-lists [] :usage {:input-tokens 0 :output-tokens 0}}))