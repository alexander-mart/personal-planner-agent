(ns planner.ai.usage-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [next.jdbc :as jdbc]
            [planner.ai.timeweb-prices :as prices]
            [planner.ai.usage :as usage]
            [planner.db :as db])
  (:import [java.util UUID]))

(defn- fixture-catalog []
  (prices/parse-cloud-catalog
   (slurp (io/resource "timeweb_cloud_models_fixture.json"))))

(deftest tiered-cost-resolution
  (testing "price_tiers подменяют cost_in/cost_out, кэш из parameter_values"
    (let [entry (first (filter #(= "openai/gpt-4o-mini" (:model-name %)) (fixture-catalog)))
          rates-128 (prices/resolve-tier-rates (:parameter-values entry) (:price-tiers entry) 128000)
          rates-272 (prices/resolve-tier-rates (:parameter-values entry) (:price-tiers entry) 300000)]
      (is (= 0.00002 (:cost-in rates-128)))
      (is (= 0.00054 (:cost-in rates-272)))
      (is (= 0.000005 (:cost-cache-read rates-272)))))

(deftest jev-cost-only-input
  (let [rates {:cost-in 0.000001 :cost-out 0.99 :cost-cache-read 0.1 :cost-cache-write 0.1}
        cost (prices/compute-cost-rub {:source :jev :input-tokens 1000 :output-tokens 500
                                      :cache-read 100 :cache-write 50}
                                     rates)]
    (is (= 0.001 cost))))

(deftest usage-persisted-in-sqlite
  (let [tmp (java.io.File/createTempFile "usage-" ".db")
        _ (.delete tmp)
        ds (db/datasource (.getAbsolutePath tmp))]
    (try
      (db/migrate! ds)
      (let [catalog (fixture-catalog)
            cfg {}
            id (str (UUID/randomUUID))
            recorded (usage/record-from-gateway!
                      ds catalog cfg
                      {:id id
                       :source :llm
                       :model "openai/gpt-4o-mini"
                       :chat-id nil
                       :usage {:input-tokens 300000
                               :output-tokens 1000
                               :cache-read 0
                               :cache-write 0}})]
        (is (pos? (:cost-rub recorded)))
        (let [row (jdbc/execute-one! ds ["SELECT cost_rub, input_tokens FROM usage_events WHERE id = ?" id])]
          (is (= 300000 (:input_tokens row)))
          (is (= (:cost-rub recorded) (:cost_rub row)))))
      (finally
        (.delete tmp))))))