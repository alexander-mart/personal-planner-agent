(ns planner.ui.theme)

(def storage-key "planner-theme")

(defn read-theme
  []
  (let [v (.getItem js/localStorage storage-key)]
    (case v
      "dark" :dark
      "light" :light
      :auto)))

(defn save-theme!
  [theme]
  (.setItem js/localStorage storage-key (name theme)))

(defn- system-dark?
  []
  (.. js/window (matchMedia "(prefers-color-scheme: dark)") -matches))

(defn effective-dark?
  [theme]
  (case theme
    :dark true
    :light false
    :auto (system-dark?)))

(defn apply-theme!
  [theme]
  (let [root (.-documentElement js/document)
        dark? (effective-dark? theme)]
    (if dark?
      (.add (.-classList root) "dark")
      (.remove (.-classList root) "dark"))))

(defn cycle-theme
  [current]
  (case current
    :auto :light
    :light :dark
    :dark :auto
    :auto))

(defn theme-label
  [theme]
  (case theme
    :dark "Тёмная"
    :light "Светлая"
    "Авто"))