(ns planner.db
  (:require [clojure.java.io :as io]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs])
  (:import [java.time Instant]))

(def ^:private expected-tables
  #{"schema_migrations" "settings" "google_credentials" "chats" "messages"
    "proposed_actions" "usage_events" "context_cache"})

(defn datasource [db-path]
  {:datasource (str "jdbc:sqlite:" db-path)})

(defn- now-iso []
  (.toString (Instant/now)))

(defn- migration-sql []
  (slurp (io/resource "migrations/001_init.sql")))

(defn- split-statements [sql]
  (->> (clojure.string/split sql #";")
       (map clojure.string/trim)
       (remove clojure.string/blank?)))

(defn list-tables
  [ds]
  (set (map :name
            (jdbc/execute! ds
                           ["SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'"]
                           {:builder-fn rs/as-unqualified-maps}))))

(defn migrate!
  [ds]
  (jdbc/execute! ds ["PRAGMA foreign_keys = ON"])
  (when-not (contains? (list-tables ds) "schema_migrations")
    (jdbc/with-transaction [tx ds]
      (doseq [stmt (split-statements (migration-sql))]
        (jdbc/execute! tx [stmt])))))

(defn all-tables-present?
  [ds]
  (= expected-tables (list-tables ds)))

(defn- parse-long* [s default]
  (try
    (Long/parseLong s)
    (catch Exception _ default)))

(defn get-setting
  [ds key default]
  (if-let [row (jdbc/execute-one! ds
                                 ["SELECT value FROM settings WHERE key = ?" (name key)]
                                 {:builder-fn rs/as-unqualified-maps})]
    (let [v (:value row)]
      (if (clojure.string/blank? v) default v))
    default))

(defn insert-usage-event!
  [ds {:keys [source model input-tokens output-tokens cost-rub audio-seconds chat-id]}]
  (jdbc/execute! ds
                 ["INSERT INTO usage_events (id, created_at, source, model, input_tokens, output_tokens, audio_seconds, cost_rub, chat_id)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                  (str (java.util.UUID/randomUUID))
                  (now-iso)
                  (name source)
                  model
                  (long (or input-tokens 0))
                  (long (or output-tokens 0))
                  audio-seconds
                  (double (or cost-rub 0.0))
                  chat-id]))

(defn settings->app-map
  [ds cfg]
  {:llm-model (get-setting ds :llm_model (:default-llm-model cfg))
   :stt-model (get-setting ds :stt_model (:stt-model cfg))
   :max-context-tokens (parse-long* (get-setting ds :max_context_tokens
                                                 (str (:max-context-tokens cfg)))
                                    (:max-context-tokens cfg))
   :cache-ttl-sec (parse-long* (get-setting ds :cache_ttl_sec
                                              (str (:cache-ttl-sec cfg)))
                                 (:cache-ttl-sec cfg))
   :usage {:today {:rub 0.0 :stt-rub 0.0 :llm-rub 0.0 :jev-rub 0.0 :tokens 0}
           :month {:rub 0.0 :tokens 0}}})

(defn- row->google-creds
  [row]
  (when row
    {:access-token (:access_token row)
     :refresh-token (:refresh_token row)
     :expires-at (:expires_at row)
     :email (:email row)
     :scope (:scope row)}))

(defn get-google-credentials
  [ds]
  (row->google-creds
   (jdbc/execute-one! ds
                      ["SELECT access_token, refresh_token, expires_at, email, scope
                        FROM google_credentials WHERE id = 1"]
                      {:builder-fn rs/as-unqualified-maps})))

(defn save-google-credentials!
  [ds {:keys [access-token refresh-token expires-at email scope]}]
  (let [updated-at (now-iso)]
    (jdbc/execute! ds
                   ["INSERT INTO google_credentials
                     (id, access_token, refresh_token, expires_at, email, scope, updated_at)
                     VALUES (1, ?, ?, ?, ?, ?, ?)
                     ON CONFLICT(id) DO UPDATE SET
                       access_token = excluded.access_token,
                       refresh_token = excluded.refresh_token,
                       expires_at = excluded.expires_at,
                       email = excluded.email,
                       scope = excluded.scope,
                       updated_at = excluded.updated_at"
                    access-token refresh-token expires-at email scope updated-at])
    (get-google-credentials ds)))

(defn delete-google-credentials!
  [ds]
  (jdbc/execute! ds ["DELETE FROM google_credentials WHERE id = 1"]))