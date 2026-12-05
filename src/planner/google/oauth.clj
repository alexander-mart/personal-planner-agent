(ns planner.google.oauth
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [planner.db :as db])
  (:import [java.net URLEncoder]
           [java.net.http HttpClient HttpRequest HttpResponse]
           [java.nio.charset StandardCharsets]))

(def ^:private calendar-account-id "normal")

(def ^:private google-scopes
  ["https://www.googleapis.com/auth/calendar"
   "https://www.googleapis.com/auth/tasks"])

(defn- url-encode [s]
  (URLEncoder/encode s StandardCharsets/UTF_8))

(defn redirect-uri
  [cfg]
  (let [raw (str/trim (:google-redirect-uri cfg))]
    (cond
      (str/blank? raw) (str (:app-base-url cfg) "/api/auth/google/callback")
      (str/includes? raw "/api/auth/google/callback") raw
      :else (str (str/replace raw #"/$" "") "/api/auth/google/callback"))))

(defn oauth-client-file
  [cfg]
  (str (:data-dir cfg) "/google-oauth-client.json"))

(defn write-oauth-client-file!
  [cfg]
  (let [path (oauth-client-file cfg)
        uri (redirect-uri cfg)
        payload {"web" {"client_id" (:google-client-id cfg)
                        "client_secret" (:google-client-secret cfg)
                        "auth_uri" "https://accounts.google.com/o/oauth2/auth"
                        "token_uri" "https://oauth2.googleapis.com/token"
                        "redirect_uris" [uri]}}]
    (spit path (json/write-str payload))))

(defn- calendar-token-json
  [{:keys [access-token refresh-token expires-at scope]}]
  {calendar-account-id (cond-> {"access_token" access-token
                                "refresh_token" refresh-token
                                "token_type" "Bearer"
                                "scope" scope}
                         expires-at (assoc "expiry_date" (* 1000 expires-at)))})

(defn write-tokens-file!
  [cfg creds]
  (let [path (:google-tokens-path cfg)]
    (when-let [parent (.getParent (io/file path))]
      (.mkdirs (io/file parent)))
    (spit path (json/write-str (calendar-token-json creds)))))

(defn- http-request!
  [{:keys [method uri headers body]}]
  (let [builder (HttpRequest/newBuilder)
        builder (doto builder (.uri (java.net.URI. uri)))
        builder (reduce (fn [b [k v]] (.header b k v)) builder headers)
        builder (case method
                  :get (.GET builder)
                  :post (.POST builder (java.net.http.HttpRequest$BodyPublishers/ofString body)))
        client (.build (HttpClient/newBuilder))
        response (.send client (.build builder)
                        (java.net.http.HttpResponse$BodyHandlers/ofString))]
    {:status (.statusCode response)
     :body (.body response)}))

(defn auth-url
  [cfg state]
  (let [params {"client_id" (:google-client-id cfg)
                "redirect_uri" (redirect-uri cfg)
                "response_type" "code"
                "scope" (str/join " " google-scopes)
                "access_type" "offline"
                "prompt" "consent"
                "state" state}
        query (str/join "&" (for [[k v] params]
                              (str (url-encode k) "=" (url-encode v))))]
    (str "https://accounts.google.com/o/oauth2/v2/auth?" query)))

(defn- parse-token-response
  [body]
  (json/read-str body :key-fn keyword))

(defn exchange-code!
  [cfg code]
  (let [form (str/join "&"
                       [(str "code=" (url-encode code))
                        (str "client_id=" (url-encode (:google-client-id cfg)))
                        (str "client_secret=" (url-encode (:google-client-secret cfg)))
                        (str "redirect_uri=" (url-encode (redirect-uri cfg)))
                        (str "grant_type=authorization_code")])
        {:keys [status body]} (http-request!
                               {:method :post
                                :uri "https://oauth2.googleapis.com/token"
                                :headers {"Content-Type" "application/x-www-form-urlencoded"}
                                :body form})]
    (when (<= 200 status 299)
      (parse-token-response body))))

(defn refresh-access-token!
  [cfg refresh-token]
  (let [form (str/join "&"
                       [(str "client_id=" (url-encode (:google-client-id cfg)))
                        (str "client_secret=" (url-encode (:google-client-secret cfg)))
                        (str "refresh_token=" (url-encode refresh-token))
                        (str "grant_type=refresh_token")])
        {:keys [status body]} (http-request!
                               {:method :post
                                :uri "https://oauth2.googleapis.com/token"
                                :headers {"Content-Type" "application/x-www-form-urlencoded"}
                                :body form})]
    (when (<= 200 status 299)
      (parse-token-response body))))

(defn fetch-email
  [access-token]
  (let [{:keys [status body]} (http-request!
                              {:method :get
                               :uri "https://www.googleapis.com/oauth2/v2/userinfo"
                               :headers {"Authorization" (str "Bearer " access-token)}})]
    (when (<= 200 status 299)
      (:email (json/read-str body :key-fn keyword)))))

(defn ensure-access-token
  [ds cfg]
  (when-let [row (db/get-google-credentials ds)]
    (let [now (quot (System/currentTimeMillis) 1000)
          expires (:expires-at row)]
      (if (and expires (> expires (+ now 60)))
        row
        (when-let [tokens (refresh-access-token! cfg (:refresh-token row))]
          (let [updated (db/save-google-credentials!
                         ds
                         (merge row
                                {:access-token (:access_token tokens)
                                 :refresh-token (or (:refresh_token tokens) (:refresh-token row))
                                 :expires-at (+ now (or (:expires_in tokens) 3600))
                                 :scope (:scope tokens (:scope row))}))]
            (write-tokens-file! cfg updated)
            updated))))))

(defn persist-oauth-tokens!
  [ds cfg tokens]
  (let [access (:access_token tokens)
        refresh (:refresh_token tokens)
        now (quot (System/currentTimeMillis) 1000)
        email (fetch-email access)
        creds (db/save-google-credentials!
               ds {:access-token access
                   :refresh-token refresh
                   :expires-at (+ now (or (:expires_in tokens) 3600))
                   :email email
                   :scope (:scope tokens (str/join " " google-scopes))})]
    (write-oauth-client-file! cfg)
    (write-tokens-file! cfg creds)
    creds))

(defn disconnect!
  [ds cfg]
  (db/delete-google-credentials! ds)
  (let [path (:google-tokens-path cfg)]
    (when (.exists (io/file path))
      (.delete (io/file path)))))

(defn status-map
  [ds]
  (if-let [row (db/get-google-credentials ds)]
    {:connected? true :email (:email row)}
    {:connected? false :email nil}))

(defn google-env-for-mcp
  [cfg creds]
  {"GOOGLE_OAUTH_CREDENTIALS" (oauth-client-file cfg)
   "GOOGLE_CALENDAR_MCP_TOKEN_PATH" (:google-tokens-path cfg)
   "GOOGLE_TASKS_CLIENT_ID" (:google-client-id cfg)
   "GOOGLE_TASKS_CLIENT_SECRET" (:google-client-secret cfg)
   "GOOGLE_TASKS_REFRESH_TOKEN" (:refresh-token creds)
   "GOOGLE_TASKS_ACCESS_TOKEN" (:access-token creds)})