(ns run-tests
  (:require [cognitect.test-runner.api :as runner]))

(defn -main
  [& _]
  (let [code (runner/test {:dirs ["test"]})]
    (System/exit (if (number? code) code 0))))