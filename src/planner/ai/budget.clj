(ns planner.ai.budget
  (:require [clojure.string :as str])
  (:import [java.time LocalDate ZonedDateTime ZoneOffset]))

(defn estimate-tokens
  [s]
  (long (Math/ceil (* (count (or s "")) 0.55))))

(defn- open-task? [task]
  (not= :completed (:status task)))

(defn format-event-level-0 [e]
  (str "- " (:summary e)
       " | " (:start e) " — " (:end e)
       (when (seq (:location e)) (str " | " (:location e)))
       (when (seq (:description e)) (str " | " (:description e)))))

(defn format-event-level-1 [e]
  (str "- " (:summary e) " | " (:start e) " — " (:end e)))

(defn format-event-level-2 [e]
  (let [start (:start e)
        end (:end e)
        d (when start (subs start 0 (min 10 (count start))))
        t1 (when (and start (> (count start) 11)) (subs start 11 (min 16 (count start))))
        t2 (when (and end (> (count end) 11)) (subs end 11 (min 16 (count end))))]
    (str d " " t1 "-" t2 " [Занято]")))

(defn format-task-level-0 [t]
  (str "- [" (:list-title t) "] " (:title t)
       (when (seq (:due t)) (str " (до " (:due t) ")"))
       (when (seq (:notes t)) (str " — " (:notes t)))))

(defn format-task-level-2 [t]
  (str "- " (:title t) (when (seq (:due t)) (str " (до " (:due t) ")"))))

(defn events-in-window
  [events days]
  (let [zone (ZoneOffset/UTC)
        today (.toLocalDate (ZonedDateTime/now zone))
        end (.plusDays today (long days))]
    (filter (fn [e]
              (when-let [s (:start e)]
                (try
                  (let [d (LocalDate/parse (subs s 0 10))]
                    (and (not (.isBefore d today))
                         (.isBefore d end)))
                  (catch Exception _ true))))
            events)))

(defn filter-tasks-by-lists
  [tasks list-titles]
  (let [titles (set (map str list-titles))]
    (filter #(contains? titles (:list-title %)) tasks)))

(defn build-context-text
  [{:keys [events tasks level target-lists]}]
  (let [open-tasks (filter open-task? tasks)
        tasks* (if (and (pos? level) (seq target-lists))
                 (filter-tasks-by-lists open-tasks target-lists)
                 open-tasks)
        fmt-event (case level 2 format-event-level-2 1 format-event-level-1 format-event-level-0)
        fmt-task (if (= level 2) format-task-level-2 format-task-level-0)
        cal (str "Календарь (7 дней):\n"
                 (str/join "\n" (map fmt-event events)))
        tsk (str "Задачи:\n"
                 (if (seq tasks*)
                   (str/join "\n" (map fmt-task tasks*))
                   "нет"))]
    (str cal "\n\n" tsk)))

(defn build-prompt-prefix
  [{:keys [system user-text events tasks max-tokens jev-result]}]
  (let [try-level (fn [level]
                    (let [text (build-context-text
                                {:events events
                                 :tasks tasks
                                 :level level
                                 :target-lists (:target-lists jev-result)})
                          full (str "Контекст Google:\n" text
                                    "\n\nЗапрос пользователя:\n" user-text)]
                      {:level level :text full :estimated-tokens (estimate-tokens full)}))
        l0 (try-level 0)]
    (cond
      (<= (:estimated-tokens l0) max-tokens) l0
      :else (let [l1 (try-level 1)]
              (if (<= (:estimated-tokens l1) max-tokens)
                l1
                (try-level 2))))))

(defn synthetic-fixture-180
  "12 списков × 15 задач + 30 событий для теста лимита 3000."
  []
  (let [lists (mapv (fn [i] {:id (str "list-" i) :title (str "Список-" i)}) (range 1 13))
        tasks (vec (for [l lists
                         i (range 1 16)]
                     {:id (str (:id l) "-t" i)
                      :list-id (:id l)
                      :list-title (:title l)
                      :title (str "Задача " i " в " (:title l) " с достаточно длинным описанием для нагрузки")
                      :notes (str "Заметка " i " " (:title l) " детали и уточнения")
                      :due "2026-12-10"
                      :status :needs-action}))
        events (vec (for [i (range 1 31)]
                      {:id (str "ev-" i)
                       :summary (str "Встреча " i)
                       :start (str "2026-12-" (format "%02d" (+ 5 (mod i 5))) "T10:00:00Z")
                       :end (str "2026-12-" (format "%02d" (+ 5 (mod i 5))) "T11:00:00Z")
                       :location (str "Офис " i)
                       :description (str "Повестка встречи " i)}))]
    {:tasklists lists :tasks tasks :events (events-in-window events 7)}))