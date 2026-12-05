(ns planner.transcribe-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [planner.auth :as auth]
            [planner.test-support :as ts]))

(defn- session-cookie [res]
  (let [raw (or (get-in res [:headers "Set-Cookie"])
                (get-in res [:headers "set-cookie"]))
        header (if (coll? raw) (first raw) raw)]
    (when header
      (second (re-find (re-pattern (str "^" auth/cookie-name "=([^;]+)"))
                       header)))))

(defn- response-body [res]
  (let [b (:body res)]
    (cond
      (map? b) b
      (string? b) (edn/read-string b)
      (instance? java.io.InputStream b) (edn/read-string (slurp b))
      :else b)))

(deftest transcribe-without-api-key-502
  (ts/with-handler
    (fn [handler cfg]
      (let [login (handler {:request-method :post
                            :uri "/api/login"
                            :scheme :http
                            :headers {"content-type" "application/edn" "accept" "application/edn"}
                            :body (pr-str {:password (:app-auth-secret cfg)})})
            cookie (session-cookie login)
            boundary "----testbound"
            body (str "--" boundary "\r\n"
                      "Content-Disposition: form-data; name=\"audio\"; filename=\"a.webm\"\r\n"
                      "Content-Type: audio/webm\r\n\r\n"
                      "fake-audio\r\n"
                      "--" boundary "--\r\n")
            res (handler {:request-method :post
                          :uri "/api/transcribe"
                          :scheme :http
                          :headers {"content-type" (str "multipart/form-data; boundary=" boundary)
                                    "accept" "application/edn"}
                          :cookies {auth/cookie-name {:value cookie}}
                          :body (java.io.ByteArrayInputStream.
                                 (.getBytes body "UTF-8"))})]
        (is (= 502 (:status res)))
        (is (= :gateway-unconfigured (get-in (response-body res) [:error :code])))))))