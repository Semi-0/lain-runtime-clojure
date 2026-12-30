(ns propagators.runtime.live-dashboard
  "Publish read-only resolved views from an explicitly selected Lain session."
  (:require [clojure.java.io :as io]
            [propagators.runtime.inspection.live-trace :as trace]
            [propagators.runtime.inspection.live-view :as view]
            [propagators.runtime.project :as project])
  (:import [java.nio.file Files StandardCopyOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]
           [java.util UUID]
           [java.util.concurrent Executors ThreadFactory TimeUnit]))

(defn- write-snapshot! [file document]
  (let [permissions (PosixFilePermissions/asFileAttribute
                     (PosixFilePermissions/fromString "rw-------"))
        temp (Files/createTempFile (.toPath (.getParentFile file))
                                   ".lain-view-" ".edn" (into-array FileAttribute [permissions]))]
    (try
      (spit (.toFile temp) (pr-str document) :encoding "UTF-8")
      (Files/move temp (.toPath file)
                  (into-array StandardCopyOption [StandardCopyOption/ATOMIC_MOVE
                                                 StandardCopyOption/REPLACE_EXISTING]))
      (finally (Files/deleteIfExists temp)))))

(defn- observe-cells [previous cells now]
  (let [limit (quot 128 (count cells))
        changed (remove #(= % (get (:cells previous) (:id %))) cells)
        added (map-indexed (fn [index cell]
                             (assoc cell :sample-id (+ (:last-sample previous) index 1)
                                         :observation-id (inc (:revision previous)) :observedAt now))
                           changed)
        histories (group-by :id (into (:history previous) added))]
    {:last-sample (+ (:last-sample previous) (count added))
     :history (->> cells
                   (mapcat #(take-last limit (get histories (:id %))))
                   (sort-by :sample-id)
                   vec)}))

(defn publish!
  "Publish the named cell and trace to FILE. Return an idempotent close function.
  The caller owns SESSION. The destination directory must already exist."
  [session {:keys [file cell-label trace-label layout-label timeline-label]
            :or {layout-label "dashboard-layout" timeline-label "dashboard-cells"}}]
  (let [destination (.getAbsoluteFile (io/file file))
        session-id (str (UUID/randomUUID))
        state (atom {:revision 0 :last-sample 0 :history []})
        publish-current!
        (fn []
          (let [snapshot @session
                network (:program/net snapshot)
                previous @state]
            (when-not (identical? network (:network previous))
              (let [{:keys [cell graph] :as sample} (trace/sample snapshot cell-label trace-label)
                    bindings (view/timeline-bindings snapshot timeline-label graph)
                    primary (trace/binding-id snapshot cell-label)
                    labels (into {} bindings)
                    cell-ids (vec (distinct (map first bindings)))
                    cell-ids (if (some #{primary} cell-ids) cell-ids (into [primary] (take 7 cell-ids)))
                    cells (mapv #(if (= primary %) cell (trace/sample-cell network % (labels %))) cell-ids)
                    now (System/currentTimeMillis)
                    {:keys [history] :as observations} (observe-cells previous cells now)
                    document {:cell cell :views (assoc (view/project sample history)
                                                       :timeline-lanes (mapv #(select-keys % [:id :label]) cells))
                              :layout (view/layout snapshot layout-label)}
                    changed? (not= document (:document previous))
                    revision (if changed? (inc (:revision previous)) (:revision previous))]
                (when changed?
                  (write-snapshot! destination
                                   (assoc document :schema 1 :session session-id :revision revision
                                                   :observedAt (System/currentTimeMillis))))
                (reset! state (assoc observations :revision revision :document document :network network
                                                  :cells (into {} (map (juxt :id identity)) cells)))))))
        executor (Executors/newSingleThreadScheduledExecutor
                  (reify ThreadFactory
                    (newThread [_ runnable]
                      (doto (Thread. runnable "lain-live-dashboard")
                        (.setDaemon true)))))]
    (try
      (publish-current!)
      (.scheduleWithFixedDelay
       executor
       ^Runnable (fn []
                   (try
                     (publish-current!)
                     (catch Exception error
                       (binding [*out* *err*]
                         (println "Lain view publication failed:" (ex-message error))))))
       100 100 TimeUnit/MILLISECONDS)
      #(.shutdownNow executor)
      (catch Exception error
        (.shutdownNow executor)
        (throw error)))))

(defn -main [& args]
  (when-not (= 4 (count args))
    (throw (ex-info "Usage: live-dashboard PROJECT CELL TRACE OUTPUT.edn" {})))
  (let [[file cell-label trace-label output] args
        session (project/open-project {:file file :console-writer (fn [_])})]
    (try
      (project/start! session)
      (let [stop (publish! session {:file output :cell-label cell-label :trace-label trace-label})]
        (try
          @(promise)
          (finally (stop))))
      (finally (project/close! session)))))
