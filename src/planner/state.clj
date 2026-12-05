(ns planner.state
  (:require [planner.db :as db]
            [planner.google.oauth :as oauth]))

(defn app-state
  [ds cfg]
  {:view :chat
   :theme :auto
   :auth {:logged-in? true}
   :google (oauth/status-map ds)
   :cache {:active? false :expired? false :ttl-remaining-sec 0
           :level 0 :estimated-tokens 0}
   :chats {:items [] :active-id nil :sidebar-open? false}
   :messages []
   :composer {:text "" :recording? false :recording-sec 0
              :stt-model nil :stt-models [] :llm-model nil}
   :actions []
   :tasks {:lists [] :active-list-id :all :items [] :loading? false :error nil}
   :calendar {:view :today :days []}
   :settings (db/settings->app-map ds cfg)
   :sse {:connected? false}
   :error nil})