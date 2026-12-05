(ns planner.ai.budget-test
  (:require [clojure.test :refer [deftest is testing]]
            [planner.ai.budget :as budget]))

(deftest estimate-tokens-formula
  (is (= 3 (budget/estimate-tokens "12345"))))

(deftest synthetic-180-tasks-within-3000
  (testing "12×15 задач и 30 событий укладываются в лимит 3000 после сжатия уровня 1/2"
    (let [{:keys [events tasks]} (budget/synthetic-fixture-180)
          prefix (budget/build-prompt-prefix
                  {:events events
                   :tasks tasks
                   :max-tokens 3000
                   :user-text "Добавь молоко в покупки"
                   :jev-result {:target-lists ["Список-1" "Список-2"] :intent :create_task}})]
      (is (<= (:estimated-tokens prefix) 3000))
      (is (contains? #{0 1 2} (:level prefix))))))