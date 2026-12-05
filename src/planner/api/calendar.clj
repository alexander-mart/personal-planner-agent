(ns planner.api.calendar
  (:require [clojure.string :as str]
            [planner.mcp.client :as mcp]))

(defn- event->item [ev]
  {:id (or (:id ev) (get ev "id"))
   :summary (or (:summary ev) (get ev "summary") "")
   :start (or (get-in ev [:start :dateTime])
              (get-in ev [:start :date])
              (get-in ev ["start" "dateTime"])
              (get-in ev ["start" "date"]))
   :end (or (get-in ev [:end :dateTime])
            (get-in ev [:end :date])
            (get-in ev ["end" "dateTime"])
            (get-in ev ["end" "date"]))
   :location (or (:location ev) (get ev "location"))
   :description (or (:description ev) (get ev "description"))})

(defn- events-raw [ds cfg from to]
  (let [args (cond-> {:calendarId "primary"}
               from (assoc :timeMin (str from "T00:00:00"))
               to (assoc :timeMax (str to "T23:59:59")))
        raw (mcp/call-tool! ds cfg "list_events" args)]
    (cond
      (sequential? raw) raw
      (map? raw) (or (:events raw) (:items raw) [])
      :else [])))

(defn- day-key [start]
  (when start
    (first (str/split (str start) #"T"))))

(defn list-calendar-handler
  [{:keys [datasource config query-params]}]
  (try
    (let [from (get query-params "from")
          to (get query-params "to")
          events (map event->item (events-raw datasource config from to))
          grouped (group-by #(day-key (:start %)) events)
          days (mapv (fn [[date items]]
                       {:date date :items items})
                     (sort-by key grouped))]
      {:status 200 :body {:days days}})
    (catch Exception e
      (let [data (ex-data e)]
        (if (= (:code data) :conflict)
          {:status 409 :body {:error {:code :conflict :message "Google не подключён"}}}
          {:status 502 :body {:error {:code :mcp-error :message (.getMessage e)}}})))))