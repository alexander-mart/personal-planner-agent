(ns planner.api.chat
  (:require [clojure.string :as str]
            [org.httpkit.server :refer [with-channel send! open? close]]
            [planner.ai.budget :as budget]
            [planner.ai.jev :as jev]
            [planner.ai.loop :as agent-loop]
            [planner.ai.usage :as usage]
            [planner.db :as db]
            [planner.events :as events]
            [planner.google.snapshot :as gsnap]
            [planner.store :as store])
  (:import [java.util UUID]))

(defn- new-id [] (str (UUID/randomUUID)))

(defn- request-body-map
  "EDN/JSON body как map — muuntaja не всегда кладёт application/edn в :body-params."
  [req]
  (let [b (or (:body-params req) (:body req))]
    (cond
      (map? b) b
      (string? b) (try (read-string b) (catch Exception _ {}))
      (instance? java.io.InputStream b)
      (try (read-string (slurp b)) (catch Exception _ {}))
      :else {})))

(defn- sse-send! [ch event data]
  (when (open? ch)
    (send! ch (events/sse-chunk event data) false)))

(defn- finish-error! [ch event data]
  (sse-send! ch event data)
  (sse-send! ch :done {})
  (close ch))

(defn effective-settings [ds cfg]
  (db/settings->app-map ds cfg))

(defn run-chat-pipeline!
  [ctx ch {:keys [chat-id text on-cache-expired]}]
  (let [{:keys [datasource config mcp-port catalog-ref http-fn event-hub]} ctx
        settings (effective-settings datasource config)
        ttl (long (:cache-ttl-sec settings))
        max-toks (long (:max-context-tokens settings))
        chat (store/get-chat datasource chat-id)]
    (cond
      (nil? chat)
      (finish-error! ch :error {:code :not-found :message "чат не найден"})

      (and (store/cache-expired? nil (:last_active_at chat) ttl)
           (nil? on-cache-expired))
      (finish-error! ch :error {:code :cache-expired :chat-id chat-id :message "кэш истёк"})

      :else
      (try
        (let [effective-chat-id
              (if (and (store/cache-expired? nil (:last_active_at chat) ttl)
                       (= on-cache-expired :new-chat))
                (let [nid (new-id)]
                  (store/create-chat! datasource {:id nid})
                  (:id (store/get-chat datasource nid)))
                chat-id)
              history (if (and (store/cache-expired? nil (:last_active_at chat) ttl)
                               (= on-cache-expired :continue))
                        (store/recent-messages datasource chat-id 20)
                        [])
              user-msg-id (new-id)]
          (store/insert-message! datasource {:id user-msg-id
                                             :chat-id effective-chat-id
                                             :role :user
                                             :content text})
          (store/touch-chat! datasource effective-chat-id)
          (sse-send! ch :status {:phase :routing})
          (let [google (gsnap/load-google-data mcp-port)
                list-titles (mapv :title (:tasklists google))
                l0-prefix (budget/build-prompt-prefix
                           {:events (:events google)
                            :tasks (:tasks google)
                            :max-tokens max-toks
                            :user-text text
                            :jev-result nil})
                jev-res (when (> (:estimated-tokens l0-prefix) max-toks)
                          (jev/route {:base-url (:timeweb-ai-base-url config)
                                      :api-key (:timeweb-ai-api-key config)
                                      :user-text text
                                      :list-titles list-titles
                                      :http-fn http-fn}))
                jev* (jev/parse-or-default jev-res)
                prefix (budget/build-prompt-prefix
                        {:events (:events google)
                         :tasks (:tasks google)
                         :max-tokens max-toks
                         :user-text text
                         :jev-result jev*})
                catalog @catalog-ref]
            (when jev-res
              (let [evt (usage/record-from-gateway!
                         datasource catalog config
                         {:id (new-id) :source :jev :model jev/jev-model
                          :chat-id effective-chat-id
                          :usage (:usage jev-res)})]
                (sse-send! ch :usage evt)
                (events/broadcast-delta! event-hub {:settings {:usage (usage/summarize datasource)}})))
            (store/upsert-context-cache!
             datasource {:chat-id effective-chat-id
                         :level (:level prefix)
                         :intent (:intent jev*)
                         :target-lists (:target-lists jev*)
                         :estimated-tokens (:estimated-tokens prefix)})
            (sse-send! ch :status {:phase :context})
            (sse-send! ch :cache {:active? true
                                  :expired? false
                                  :level (:level prefix)
                                  :estimated-tokens (:estimated-tokens prefix)
                                  :ttl-remaining-sec ttl})
            (sse-send! ch :status {:phase :model})
            (let [llm-model (or (not-empty (:llm-model settings))
                                (:default-llm-model config))
                  turn (agent-loop/run-agent-turn
                        {:cfg config
                         :catalog catalog
                         :mcp mcp-port
                         :messages (store/messages->openai history)
                         :prefix-text (:text prefix)
                         :max-tool-calls (:max-tool-calls-per-turn config)
                         :http-fn http-fn
                         :model llm-model})]
              (when-let [u (:usage turn)]
                (let [evt (usage/record-from-gateway!
                           datasource catalog config
                           {:id (new-id) :source :llm :model llm-model
                            :chat-id effective-chat-id :usage u})]
                  (sse-send! ch :usage evt)
                  (events/broadcast-delta! event-hub {:settings {:usage (usage/summarize datasource)}})))
              (when-let [err (:error turn)]
                (sse-send! ch :error err))
              (when-let [content (:assistant-text turn)]
                (let [mid (new-id)]
                  (store/insert-message! datasource {:id mid
                                                     :chat-id effective-chat-id
                                                     :role :assistant
                                                     :content content})
                  (sse-send! ch :message {:id mid :role :assistant :content content})))
              (doseq [pa (:proposed-actions turn)]
                (let [aid (new-id)]
                  (sse-send! ch :action
                             (store/insert-action!
                              datasource (assoc pa
                                              :id aid
                                              :chat-id effective-chat-id
                                              :message-id user-msg-id
                                              :status :pending))))))
            (sse-send! ch :done {})
            (close ch)))
        (catch Exception e
          (finish-error! ch :error {:code :internal :message (.getMessage e)}))))))

(defn handle-chat-sse
  [ctx req]
  (let [body (request-body-map req)
        chat-id (or (:chat-id body) (get body "chat-id"))
        text (or (:text body) (get body "text"))
        on-cache-expired (some-> (or (:on-cache-expired body) (get body "on-cache-expired")) keyword)
        {:keys [datasource config]} ctx
        settings (effective-settings datasource config)
        ttl (long (:cache-ttl-sec settings))
        chat (when (seq (str chat-id)) (store/get-chat datasource chat-id))]
    (cond
      (or (str/blank? (str chat-id)) (str/blank? (str text)))
      {:status 400 :body {:error {:code :validation :message "нужны chat-id и text"}}}

      (nil? chat)
      {:status 404 :body {:error {:code :not-found :message "чат не найден"}}}

      (and (store/cache-expired? nil (:last_active_at chat) ttl)
           (nil? on-cache-expired))
      {:status 409
       :body {:error {:code :cache-expired
                      :chat-id chat-id
                      :message "кэш истёк"}}}

      :else
      (with-channel req ch
        (future (run-chat-pipeline! ctx ch {:chat-id chat-id
                                            :text text
                                            :on-cache-expired on-cache-expired}))))))

(defn list-chats [datasource]
  {:items (mapv (fn [c] {:id (:id c)
                         :title (:title c)
                         :last-active-at (:last_active_at c)})
                (store/list-chats datasource))})

(defn create-chat [datasource body]
  (let [title (or (:title body) (get body "title"))
        id (new-id)]
    (store/create-chat! datasource {:id id :title title})))