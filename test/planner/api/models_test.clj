(ns planner.api.models-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [planner.auth :as auth]
            [planner.server :as server]
            [planner.test-support :as ts]))

(defn- session-cookie [res]
  (or (get-in res [:cookies auth/cookie-name :value])
      (let [raw (or (get-in res [:headers "Set-Cookie"])
                    (get-in res [:headers "set-cookie"]))
            header (if (coll? raw) (first raw) raw)]
        (when header
          (second (re-find (re-pattern (str "^" auth/cookie-name "=([^;]+)"))
                           header))))))

(defn- response-body [res]
  (let [b (:body res)]
    (cond
      (map? b) b
      (string? b) (edn/read-string b)
      (instance? java.io.InputStream b) (edn/read-string (slurp b))
      :else b)))

(defn- ring-req [method path & {:keys [cookie body]}]
  (let [headers (cond-> {"accept" "application/edn"}
                  body (assoc "content-type" "application/edn"))]
    (cond-> {:request-method method
             :uri path
             :scheme :http
             :headers headers}
      body (assoc :body (pr-str body))
      cookie (assoc-in [:cookies auth/cookie-name] {:value cookie}))))

(def fixture-body
  (slurp (clojure.java.io/resource "timeweb_cloud_models_fixture.json")))

(deftest models-refresh-updates-catalog
  (let [tmp (java.io.File/createTempFile "planner-models-" ".db")
        _ (.delete tmp)
        db-path (.getAbsolutePath tmp)
        cfg (assoc (ts/test-config db-path) :timeweb-cloud-token "cloud-token")
        http-fn (fn [_ _] {:status 200 :body fixture-body})
        {:keys [handler]} (server/create-app cfg {:http-fn http-fn})
        cookie (session-cookie (handler (ring-req :post "/api/login"
                                                  :body {:password "test-secret"})))]
    (try
      (let [refresh (handler (ring-req :post "/api/models/refresh"
                                       :cookie cookie :body {}))
            body (response-body refresh)
            cached (response-body (handler (ring-req :get "/api/models" :cookie cookie)))]
        (is (= 200 (:status refresh)))
        (is (= #{"openai/gpt-4o-mini-transcribe"} (set (map :id (:stt body)))))
        (is (= #{"openai/gpt-4o-mini-transcribe"} (set (map :id (:stt cached))))))
      (finally
        (.delete (java.io.File. db-path))))))