(ns planner.store
  (:require [clojure.data.json :as json]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs])
  (:import [java.time Instant Duration]))

(defn- now-iso []
  (.toString (Instant/now)))

(defn parse-json [s]
  (when (seq s)
    (try (json/read-str s {:key-fn keyword})
         (catch Exception _ nil))))

(defn write-json [m]
  (json/write-str (or m {})))

;; --- settings ---

(defn get-setting [ds key default]
  (if-let [row (jdbc/execute-one! ds
                                   ["SELECT value FROM settings WHERE key = ?" (name key)]
                                   {:builder-fn rs/as-unqualified-maps})]
    (let [v (:value row)]
      (if (clojure.string/blank? v) default v))
    default))

(defn upsert-setting! [ds key value]
  (jdbc/execute! ds
                 ["INSERT INTO settings (key, value) VALUES (?, ?)
                   ON CONFLICT(key) DO UPDATE SET value = excluded.value"
                  (name key) (str value)]))

;; --- chats ---

(defn list-chats [ds]
  (jdbc/execute! ds
                 ["SELECT id, title, last_active_at FROM chats ORDER BY last_active_at DESC"]
                 {:builder-fn rs/as-unqualified-maps}))

(defn create-chat! [ds {:keys [id title]}]
  (let [t (now-iso)]
    (jdbc/execute! ds
                   ["INSERT INTO chats (id, title, created_at, last_active_at) VALUES (?, ?, ?, ?)"
                    id (or title "Новый чат") t t])
    {:id id :title (or title "Новый чат") :last-active-at t}))

(defn touch-chat! [ds chat-id]
  (jdbc/execute! ds ["UPDATE chats SET last_active_at = ? WHERE id = ?" (now-iso) chat-id]))

(defn get-chat [ds chat-id]
  (jdbc/execute-one! ds ["SELECT * FROM chats WHERE id = ?" chat-id]
                     {:builder-fn rs/as-unqualified-maps}))

(defn cache-expired?
  [chat last-active-at ttl-sec]
  (when last-active-at
    (try
      (let [last (Instant/parse last-active-at)
            age (Duration/between last (Instant/now))]
        (>= (.getSeconds age) (long ttl-sec)))
      (catch Exception _ false))))

;; --- messages ---

(defn insert-message! [ds {:keys [id chat-id role content]}]
  (jdbc/execute! ds
                 ["INSERT INTO messages (id, chat_id, role, content, created_at) VALUES (?, ?, ?, ?, ?)"
                  id chat-id (name role) content (now-iso)]))

(defn recent-messages [ds chat-id n]
  (let [rows (jdbc/execute! ds
                            ["SELECT id, role, content FROM messages
                              WHERE chat_id = ? ORDER BY created_at DESC LIMIT ?"
                             chat-id n]
                            {:builder-fn rs/as-unqualified-maps})]
    (->> rows reverse vec)))

(defn messages->openai [rows]
  (mapv (fn [r] {:role (:role r) :content (:content r)}) rows))

;; --- proposed actions ---

(defn action-row->map [row]
  (when row
    {:id (:id row)
     :status (keyword (:status row))
     :domain (keyword (:domain row))
     :title (:title row)
     :fields (or (parse-json (:fields_json row)) [])
     :tool-name (:tool_name row)
     :tool-args (or (parse-json (:tool_args_json row)) {})
     :error (:error row)}))

(defn insert-action! [ds {:keys [id chat-id message-id status domain title fields tool-name tool-args]}]
  (let [t (now-iso)]
    (jdbc/execute! ds
                   ["INSERT INTO proposed_actions
                     (id, chat_id, message_id, status, domain, title, fields_json, tool_name, tool_args_json,
                      error, created_at, updated_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)"
                    id chat-id message-id (name (or status :pending)) (name domain) title
                    (write-json fields) tool-name (write-json tool-args) t t])
    (action-row->map (jdbc/execute-one! ds ["SELECT * FROM proposed_actions WHERE id = ?" id]
                                        {:builder-fn rs/as-unqualified-maps}))))

(defn get-action [ds id]
  (action-row->map
   (jdbc/execute-one! ds ["SELECT * FROM proposed_actions WHERE id = ?" id]
                      {:builder-fn rs/as-unqualified-maps})))

(defn list-pending-actions [ds chat-id]
  (map action-row->map
       (jdbc/execute! ds
                      ["SELECT * FROM proposed_actions WHERE chat_id = ? AND status = 'pending'
                        ORDER BY created_at ASC"
                       chat-id]
                      {:builder-fn rs/as-unqualified-maps})))

(defn update-action-status! [ds id status & {:keys [error]}]
  (jdbc/execute! ds
                 ["UPDATE proposed_actions SET status = ?, error = ?, updated_at = ? WHERE id = ?"
                  (name status) error (now-iso) id]))

(defn merge-fields-into-args [fields tool-args]
  (reduce (fn [args field]
            (let [k (or (:key field) (:label field))
                  kw (if (keyword? k) k (keyword (str k)))]
              (assoc args kw (:value field))))
          (or tool-args {})
          (or fields [])))

;; --- context cache ---

(defn upsert-context-cache! [ds {:keys [chat-id level intent target-lists estimated-tokens]}]
  (jdbc/execute! ds
                 ["INSERT INTO context_cache
                   (chat_id, level, intent, target_lists_json, estimated_tokens, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?)
                   ON CONFLICT(chat_id) DO UPDATE SET
                     level = excluded.level,
                     intent = excluded.intent,
                     target_lists_json = excluded.target_lists_json,
                     estimated_tokens = excluded.estimated_tokens,
                     updated_at = excluded.updated_at"
                  chat-id level (some-> intent name) (write-json target-lists) estimated-tokens (now-iso)]))

(defn get-context-cache [ds chat-id]
  (when-let [row (jdbc/execute-one! ds ["SELECT * FROM context_cache WHERE chat_id = ?" chat-id]
                                     {:builder-fn rs/as-unqualified-maps})]
    {:level (:level row)
     :intent (when (:intent row) (keyword (:intent row)))
     :target-lists (or (parse-json (:target_lists_json row)) [])
     :estimated-tokens (:estimated_tokens row)
     :updated-at (:updated_at row)}))