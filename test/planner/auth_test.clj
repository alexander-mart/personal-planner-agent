(ns planner.auth-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [planner.auth :as auth]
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

(defn- ring-req
  [method path & {:keys [cookie body]}]
  (let [headers (cond-> {"accept" "application/edn"}
                  body (assoc "content-type" "application/edn"))]
    (cond-> {:request-method method
             :uri path
             :scheme :http
             :headers headers}
      body (assoc :body (pr-str body))
      cookie (assoc-in [:cookies auth/cookie-name] {:value cookie}))))

(defn- api-get [handler path & {:keys [cookie]}]
  (handler (ring-req :get path :cookie cookie)))

(defn- api-post-edn [handler path body & {:keys [cookie]}]
  (handler (ring-req :post path :cookie cookie :body body)))

(deftest health-without-cookie
  (ts/with-handler
    (fn [handler _]
      (let [res (api-get handler "/api/health")]
        (is (= 200 (:status res)))
        (is (= {:status "ok"} (response-body res)))))))

(deftest wrong-password-401
  (ts/with-handler
    (fn [handler _]
      (let [res (api-post-edn handler "/api/login" {:password "wrong"})]
        (is (= 401 (:status res)))
        (is (= :unauthorized (get-in (response-body res) [:error :code])))))))

(deftest correct-password-sets-cookie
  (ts/with-handler
    (fn [handler cfg]
      (let [res (api-post-edn handler "/api/login" {:password (:app-auth-secret cfg)})]
        (is (= 204 (:status res)))
        (is (some? (session-cookie res)))))))

(deftest state-without-cookie-401
  (ts/with-handler
    (fn [handler _]
      (let [res (api-get handler "/api/state")]
        (is (= 401 (:status res)))))))

(deftest state-with-valid-cookie
  (ts/with-handler
    (fn [handler cfg]
      (let [login (api-post-edn handler "/api/login" {:password (:app-auth-secret cfg)})
            cookie (session-cookie login)
            res (api-get handler "/api/state" :cookie cookie)]
        (is (= 200 (:status res)))
        (is (true? (get-in (response-body res) [:auth :logged-in?])))))))

(deftest google-login-applies-api-status-code
  (ts/with-handler
    (fn [handler cfg]
      (let [login (api-post-edn handler "/api/login" {:password (:app-auth-secret cfg)})
            cookie (session-cookie login)
            res (api-get handler "/api/auth/google/login" :cookie cookie)]
        (is (= 400 (:status res)))
        (is (= :validation (get-in (response-body res) [:error :code])))))))