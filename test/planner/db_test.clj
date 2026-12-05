(ns planner.db-test
  (:require [clojure.test :refer [deftest is]]
            [planner.db :as db]))

(deftest migration-creates-all-tables
  (let [tmp (java.io.File/createTempFile "planner-db-" ".db")
        _ (.delete tmp)
        path (.getAbsolutePath tmp)
        ds (db/datasource path)]
    (try
      (db/migrate! ds)
      (is (db/all-tables-present? ds))
      (finally
        (.delete (java.io.File. path))))))