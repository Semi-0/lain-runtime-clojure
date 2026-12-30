(ns propagators.runtime.live-dashboard-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [propagators.runtime.live-dashboard :as dashboard]
            [propagators.runtime.inspection.live-trace :as trace]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- wait-for-view [file ready?]
  (loop [tries 80]
    (let [view (edn/read-string (slurp file :encoding "UTF-8"))]
      (cond
        (ready? view) view
        (pos? tries) (do (Thread/sleep 100) (recur (dec tries)))
        :else (throw (ex-info "Live dashboard view did not reach the expected state" {}))))))

(deftest publishes-evidence-and-a-live-topology-change
  (let [path (Files/createTempFile "lain-view-test-" ".edn" (make-array FileAttribute 0))
        file (.toFile path)
        session (project/open-project {:console-writer (fn [_])})
        labels #(mapv :label (get-in % [:views :topology :nodes]))]
    (try
      (loader/load-source! session "(define beat (time:forever))
                                    (define related (+ beat 10))
                                    (define diagram (trace:observe-live beat 'both))
                                    (define dashboard-cells (list \"related\" \"beat\"))
                                    (define custom-layout (list (list \"stream\") (list \"timeline\" \"tree\")))")
      (project/start! session)
      (let [stop (dashboard/publish! session {:file file :cell-label "beat" :trace-label "diagram"
                                              :layout-label "custom-layout"})]
        (try
          (let [before (wait-for-view file #(seq (get-in % [:cell :support])))]
            (is (= [["stream"] ["timeline" "tree"]] (:layout before)))
            (is (= ["related" "beat"] (mapv :label (get-in before [:views :timeline-lanes]))))
            (is (not-any? #{"console:echo"} (labels before)))
            (is (some #{":clock-1-enabled"} (mapcat :premises (get-in before [:cell :support]))))
            (loader/load-source! session "(-> beat (console:echo \"late observer\"))")
            (let [after (wait-for-view file #(some #{"console:echo"} (labels %)))
                  topology (get-in after [:views :topology])
                  selected (some #(when (= (:selected topology) (:id %)) %) (:nodes topology))
                  history (get-in after [:views :timeline])]
              (is (= (:session before) (:session after)))
              (is (< (:revision before) (:revision after)))
              (is (= (get-in before [:cell :id]) (get-in after [:cell :id])))
              (is (apply < (map :sample-id history)))
              (is (every? pos-int? (map :observedAt history)))
              (is (some :numeric-value history))
              (is (some #(= #{"beat" "related"} (set (map :label %)))
                        (vals (group-by :observation-id history))))
              (is (= "beat" (:label selected)))))
          (finally (stop))))
      (finally
        (project/close! session)
        (Files/deleteIfExists path)))))

(deftest projects-nested-live-compound-slots
  (let [session (project/open-project {:console-writer (fn [_])})
        tree #(get-in (trace/sample @session "reading" "diagram") [:cell :value-tree])
        slot (fn [value key] (some #(when (= key (:key %)) (:value %)) (:entries value)))]
    (try
      (loader/load-source! session "(define pulse (time:forever))
                                    (define reading (struct 'pulse pulse 'adjusted (+ pulse 10) 'sensor
                                                           (struct 'name \"Demo\" 'labels (list \"live\"))))
                                    (define diagram (tracer:high-level reading))")
      (project/start! session)
      (let [pulse (loop [tries 60]
                    (let [sample (slot (tree) "pulse")]
                      (if (or (:numeric-value sample) (zero? tries))
                        sample
                        (do (Thread/sleep 100) (recur (dec tries))))))
            sensor (slot (tree) "sensor")]
        (is (= "object" (:kind (tree))))
        (is (= "object" (:kind (edn/read-string (pr-str (tree))))))
        (is (= "\"Demo\"" (:text (slot sensor "name"))))
        (is (= "\"live\"" (:text (slot (slot sensor "labels") "car"))))
        (is (number? (:numeric-value pulse)))
        (is (some #{":clock-1-enabled"} (mapcat :premises (:support pulse)))))
      (finally (project/close! session)))))
