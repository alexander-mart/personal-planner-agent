(ns planner.events
  (:require [clojure.set :as set]
            [org.httpkit.server :refer [send! open?]]))

(defn make-hub
  []
  (atom #{}))

(defn subscribe!
  [hub ch]
  (swap! hub conj ch)
  #(swap! hub disj ch))

(defn sse-chunk [event data]
  (str "event: " (name event) "\n"
       "data: " (pr-str data) "\n\n"))

(defn broadcast!
  [hub event data]
  (doseq [ch @hub]
    (when (open? ch)
      (send! ch (sse-chunk event data) false))))

(defn broadcast-delta!
  [hub delta]
  (broadcast! hub :delta delta))