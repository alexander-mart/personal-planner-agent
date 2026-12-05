(ns planner.ai.timeweb-test
  (:require [clojure.test :refer [deftest is testing]]
            [planner.ai.timeweb :as timeweb]))

(def fixture-body
  (slurp (clojure.java.io/resource "timeweb_cloud_models_fixture.json")))

(deftest catalog-api-models-includes-stt
  (let [entries (timeweb/parse-cloud-catalog fixture-body)
        api (timeweb/catalog-api-models entries)]
    (is (seq (:llm api)))
    (is (= #{"openai/gpt-4o-mini-transcribe"}
        (set (map :id (:stt api)))))))

(deftest fetch-cloud-catalog-result-errors
  (testing "missing token"
    (is (= {:error {:code :missing-token
                    :message "Не задан TIMEWEB_CLOUD_TOKEN на сервере"}}
           (timeweb/fetch-cloud-catalog-result nil))))
  (testing "upstream status"
    (let [http-fn (fn [_ _] {:status 401 :body "{}"})]
      (is (= {:error {:code :upstream
                      :message "Timeweb Cloud API ответил HTTP 401"}}
             (timeweb/fetch-cloud-catalog-result "tok" http-fn)))))
  (testing "success"
    (let [http-fn (fn [_ _] {:status 200 :body fixture-body})]
      (is (seq (:ok (timeweb/fetch-cloud-catalog-result "tok" http-fn)))))))