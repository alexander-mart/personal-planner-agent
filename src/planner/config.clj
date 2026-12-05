(ns planner.config
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

(defonce ^:private dotenv-cache (atom {}))

(defn- load-dotenv!
  []
  (when (.exists (io/file ".env"))
    (reset! dotenv-cache
            (into {}
                  (for [line (line-seq (io/reader ".env"))
                        :let [line (str/trim line)]
                        :when (and (seq line) (not (str/starts-with? line "#")))
                        :let [[_ k v] (re-matches #"([^=]+)=(.*)" line)]]
                    [(str/trim k) (str/trim v)])))))

(defn- getenv [k default]
  (or (get @dotenv-cache k)
      (System/getenv k)
      default))

(defn- parse-int* [s default]
  (try
    (Integer/parseInt s)
    (catch Exception _ default)))

(defn- parse-long* [s default]
  (try
    (Long/parseLong s)
    (catch Exception _ default)))

(defn load-config
  []
  (load-dotenv!)
  (let [data-dir (getenv "DATA_DIR" "/data")
        db-path (getenv "DB_PATH" "/data/app.db")]
    (.mkdirs (io/file data-dir))
    (when-let [parent (.getParent (io/file db-path))]
      (.mkdirs (io/file parent)))
    {:port (parse-int* (getenv "PORT" "3000") 3000)
     :app-env (getenv "APP_ENV" "production")
     :app-base-url (getenv "APP_BASE_URL" "http://localhost:3000")
     :app-auth-secret (getenv "APP_AUTH_SECRET" "")
     :data-dir data-dir
     :db-path db-path
     :google-tokens-path (getenv "GOOGLE_TOKENS_PATH" "/data/google-tokens.json")
     :timeweb-ai-base-url (getenv "TIMEWEB_AI_BASE_URL" "")
     :timeweb-ai-api-key (getenv "TIMEWEB_AI_API_KEY" "")
     :timeweb-cloud-token (getenv "TIMEWEB_CLOUD_TOKEN" "")
     :default-llm-model (getenv "DEFAULT_LLM_MODEL" "")
     :stt-model (getenv "STT_MODEL" "")
     :google-client-id (getenv "GOOGLE_CLIENT_ID" "")
     :google-client-secret (getenv "GOOGLE_CLIENT_SECRET" "")
     :google-redirect-uri (getenv "GOOGLE_REDIRECT_URI" "")
     :cache-ttl-sec (parse-int* (getenv "CACHE_TTL_SEC" "300") 300)
     :max-context-tokens (parse-int* (getenv "MAX_CONTEXT_TOKENS" "16000") 16000)
     :max-tool-calls-per-turn (parse-int* (getenv "MAX_TOOL_CALLS_PER_TURN" "8") 8)
     :public-dir (str (System/getProperty "user.dir") "/public")}))