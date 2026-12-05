(ns planner.test-support
  (:require [planner.server :as server]))

(defn test-config
  [db-path]
  (let [db-file (java.io.File. db-path)
        parent (.getParent db-file)]
    {:port 39999
     :app-env "development"
     :app-base-url "http://localhost:39999"
     :app-auth-secret "test-secret"
     :data-dir parent
     :db-path db-path
     :google-tokens-path (str parent "/google-tokens.json")
   :timeweb-ai-base-url ""
   :timeweb-ai-api-key ""
   :timeweb-cloud-token ""
   :default-llm-model "test-llm"
   :stt-model "test-stt"
   :google-client-id ""
   :google-client-secret ""
   :google-redirect-uri ""
   :cache-ttl-sec 300
   :max-context-tokens 16000
   :max-tool-calls-per-turn 8
     :public-dir (str (System/getProperty "user.dir") "/public")}))

(defn with-handler
  [f]
  (let [tmp (java.io.File/createTempFile "planner-test-" ".db")
        _ (.delete tmp)
        db-path (.getAbsolutePath tmp)
        cfg (test-config db-path)
        {:keys [handler]} (server/create-app cfg)]
    (try
      (f handler cfg)
      (finally
        (.delete (java.io.File. db-path))))))