(ns planner.auth
  (:require [clojure.string :as str]
            [ring.util.response :refer [set-cookie]])
  (:import [javax.crypto Mac]
           (javax.crypto.spec SecretKeySpec)))

(def cookie-name "planner_session")
(def session-max-age 2592000)

(defn- hmac-hex [secret message]
  (let [mac (Mac/getInstance "HmacSHA256")
        ks (SecretKeySpec. (.getBytes secret "UTF-8") "HmacSHA256")]
    (.init mac ks)
    (apply str (map #(format "%02x" %) (.doFinal mac (.getBytes message "UTF-8"))))))

(defn session-token
  [secret expiry-epoch]
  (str expiry-epoch "." (hmac-hex secret (str expiry-epoch))))

(defn valid-token?
  [secret token]
  (when (and (seq secret) (seq token))
    (let [[expiry sig] (str/split token #"\." 2)]
      (when (and expiry sig)
        (let [exp (try (Long/parseLong expiry) (catch Exception _ -1))]
          (and (pos? exp)
               (> exp (quot (System/currentTimeMillis) 1000))
               (= sig (hmac-hex secret expiry))))))))

(defn parse-cookie
  [req]
  (some-> req :cookies (get cookie-name) :value))

(defn authenticated?
  [req secret]
  (valid-token? secret (parse-cookie req)))

(defn secure-cookie?
  [req cfg]
  (or (= "https" (some-> req :scheme (name)))
      (str/starts-with? (:app-base-url cfg) "https")))

(defn- cookie-opts
  [req cfg max-age]
  (cond-> {:path "/"
           :http-only true
           :same-site :strict
           :max-age max-age}
    (secure-cookie? req cfg) (assoc :secure true)))

(defn set-session-cookie
  [response req cfg]
  (let [expiry (+ (quot (System/currentTimeMillis) 1000) session-max-age)
        token (session-token (:app-auth-secret cfg) expiry)]
    (set-cookie response cookie-name token (cookie-opts req cfg session-max-age))))

(defn clear-session-cookie
  [response req cfg]
  (set-cookie response cookie-name "" (assoc (cookie-opts req cfg 0) :max-age 0)))