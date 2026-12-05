(ns planner.state
  (:require [planner.ai.usage :as usage]
            [planner.db :as db]
            [planner.google.oauth :as oauth]
            [planner.store :as store]))

(defn app-state
  [ds cfg & {:keys [chat-id]}]
  (let [settings (assoc (db/settings->app-map ds cfg)
                        :usage (usage/summarize ds))
        chats (store/list-chats ds)
        active (or chat-id (some-> chats first :id))
        actions (if active (store/list-pending-actions ds active) [])
        cache (when active (store/get-context-cache ds active))]
    {:view :chat
     :theme :auto
     :auth {:logged-in? true}
     :google (oauth/status-map ds)
     :cache (if cache
              {:active? true :expired? false :ttl-remaining-sec (:cache-ttl-sec settings)
               :level (:level cache) :estimated-tokens (:estimated-tokens cache)}
              {:active? false :expired? false :ttl-remaining-sec 0
               :level 0 :estimated-tokens 0})
     :chats {:items (mapv (fn [c] {:id (:id c) :title (:title c)
                                   :last-active-at (:last_active_at c)})
                          chats)
             :active-id active :sidebar-open? false}
     :messages []
     :composer {:text "" :recording? false :recording-sec 0
                :stt-model nil :stt-models [] :llm-model (:llm-model settings)}
     :actions (vec actions)
     :tasks {:lists [] :active-list-id :all :items [] :loading? false :error nil}
     :calendar {:view :today :days []}
     :settings settings
     :sse {:connected? false}
     :error nil}))
