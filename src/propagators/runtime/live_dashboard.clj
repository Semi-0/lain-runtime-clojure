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

(defn publish!
  "Publish the named cell and trace to FILE. Return an idempotent close function.
  The caller owns SESSION. The destination directory must already exist."
  [session {:keys [file cell-label trace-label layout-label]
            :or {layout-label "dashboard-layout"}}]
  (let [destination (.getAbsoluteFile (io/file file))
        session-id (str (UUID/randomUUID))
        state (atom {:revision 0 :history []})
        publish-current!
        (fn []
          (let [snapshot @session
                network (:program/net snapshot)
                previous @state]
            (when-not (identical? network (:network previous))
              (let [sample (trace/sample snapshot cell-label trace-label)
                    cell (:cell sample)
                    history (if (= cell (:cell previous))
                              (:history previous)
                              (let [observation (assoc cell
                                                       :sample-id (inc (or (:sample-id (peek (:history previous))) 0))
                                                       :observedAt (System/currentTimeMillis))]
                                (vec (take-last 128 (conj (:history previous) observation)))))
                    document {:cell cell :views (view/project sample history)
                              :layout (view/layout snapshot layout-label)}
                    changed? (not= document (:document previous))
                    revision (if changed? (inc (:revision previous)) (:revision previous))]
                (when changed?
                  (write-snapshot! destination
                                   (assoc document :schema 1 :session session-id :revision revision
                                                   :observedAt (System/currentTimeMillis))))
                (reset! state {:revision revision :history history
                               :cell cell :document document :network network})))))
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
