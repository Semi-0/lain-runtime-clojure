(ns workers.learning
  "Bounded replay on immutable snapshots from one live, closed, two-input question."
  (:require [clojure.set :as sets]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.ddb.facts :as facts]
            [propagators.infra.datastructures.event :as event]
            [propagators.runtime.project :as project])
  (:import [java.lang.management ManagementFactory]))

(def stages
  [[:initial (slurp "dev/workers/learning.lain") '[[increment twice]] 0]
   [:change-x "(ttms:send x 1 6)" '[[double twice]] 1]
   [:change-y "(ttms:send y 1 4)" '[[double plus]] 1]
   [:restore-x "(ttms:send x 2 4)" '[[increment plus]] 1]
   [:stale "(ttms:send x 1 6)" '[[increment plus]] 2]
   [:same-value-new-revision "(ttms:send x 3 4)" '[[increment plus]] 1]
   [:impossible "(ttms:send y 2 12)" [] 1]
   [:restore-y "(ttms:send y 3 6)" '[[increment twice]] 1]])

(defn snapshot [s [label source expected keep-count]]
  (let [result (project/submit-source! s {:source source :client-id "live"})
        state @s
        q (first (facts/questions state))]
    (assert (and (nil? (:error result)) (empty? (:runtime/errors state))) label)
    (assert (= expected (-> state :ddb/queries vals first :report :answers)) label)
    (assert (and (:all? q) (:closed? q) (nil? (:relation q))))
    [label source expected keep-count state q]))

(defn capture []
  (let [s (project/open-project {})]
    (try (mapv #(snapshot s %) stages)
         (finally (project/close! s)))))

(defn active [state q]
  (into #{} (mapcat #(event/combined-evidence
                      [(facts/base (:program/net state) (:right %))]))
        (:checks q)))

(defn fixed-shape [q]
  (-> q (dissoc :context) (update :checks #(mapv (fn [check] (dissoc check :expected)) %))))

(defn eligible [state q source {:keys [previous nogoods]}]
  ;; The harness only admits one observed TTMS send after an identical program.
  ;; Arbitrary changes require an independently established validity condition.
  (if (and previous (= (fixed-shape previous) (fixed-shape q))
           (re-matches #"\(ttms:send [a-z]+ [0-9]+ [0-9]+\)" source)
           (= (:context previous) (pop (:context q)))
           (= source (:source (peek (:context q)))))
    (let [current (active state q)]
      (filterv (fn [{:keys [evidence]}]
                 (and (seq evidence) (sets/subset? evidence current))) nogoods))
    []))

(defn solve [mode prior [_ source _ _ state q]]
  (let [proofs (case mode
                 :cold []
                 :selective (eligible state q source prior)
                 :unsafe (:nogoods prior))
        result (ddb/evaluate state q {:nogoods proofs})]
    (assoc result :previous q :retained (count proofs))))

(defn check [mode [label _ expected keep-count state q] result]
  (let [{:keys [answers status]} (:report result)]
    (assert (= expected answers) [mode label expected answers])
    (assert (= (if (seq expected) 'completed 'unsatisfiable) status))
    (assert (= (if (= mode :cold) 0 keep-count) (:retained result)) label)
    (assert (every? #(and (seq (:evidence %))
                          (sets/subset? (:evidence %) (active state q))) (:nogoods result)) label)))

(def clock (ManagementFactory/getThreadMXBean))

(defn counters []
  [(System/nanoTime) (.getCurrentThreadCpuTime clock)
   (.getThreadAllocatedBytes clock (.getId (Thread/currentThread)))])

(defn trial [snapshots order trial]
  (loop [items snapshots prior nil]
    (when-let [[label :as stage] (first items)]
      (let [results (into {} (for [mode order]
                               (let [start (counters)
                                     result (solve mode prior stage)
                                     timing (mapv - (counters) start)]
                                 (check mode stage result)
                                 (when (pos? trial)
                                   (apply println (name label) (name mode) trial
                                          (:retained result) (get-in result [:report :tells]) timing))
                                 [mode result])))
            learned (:selective results)]
        (when (and (zero? trial) (= label :change-x))
          (let [unsafe (solve :unsafe prior stage)]
            (assert (= 'unsatisfiable (get-in unsafe [:report :status])))
            (assert (= [] (get-in unsafe [:report :answers])))))
        (recur (next items) learned)))))

(defn -main [& args]
  (let [snapshots (capture)]
    (doseq [i (range -1 5)]
      (trial snapshots (if (= (odd? i) (= "reverse" (first args)))
                         [:selective :cold] [:cold :selective]) i))))
