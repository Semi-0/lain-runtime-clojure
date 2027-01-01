(ns bias.probe
  (:require [bias.policy :as policy]
            [propagators.compiler.lowering.application :as app]
            [propagators.runtime.ddb.facts :as facts]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.continuation :as continuation]
            [propagators.runtime.session.file-loader :as loader]))

(defn prepare [base src]
  (let [session (atom base)
        entry (atom nil)
        actual ddb/evaluate
        result (with-redefs [ddb/evaluate (fn [s q prior]
                                            (reset! entry s)
                                            (actual s q prior))]
                 (project/submit-source! session {:source src :client-id "fixture"}))]
    (assert (and (nil? (:error result)) (empty? (:runtime/errors @session)) @entry)
            [(:error result) (:runtime/errors @session)])
    @entry))

(defn sum-question [target]
  (str "(domain x (list 1 2 3)) (domain y (list 1 2 3))
        (define goal (data:pick (= (+ x y) " target ") true false))
        (ddb:solve-all goal) (ddb:close goal)"))

(def chain
  "(define result (c (b (a 5)))) (<-> result 41)
   (ddb:solve-all result)
   (define a ((hypo-net 'one) [x] (+ x 1)))
   (define a ((hypo-net 'ten) [x] (+ x 10)))
   (define b ((hypo-net 'double) [x] (* x 2)))
   (define b ((hypo-net 'triple) [x] (* x 3)))
   (define c ((hypo-net 'minus-one) [x] (- x 1)))
   (define c ((hypo-net 'minus-four) [x] (- x 4)))
   (ddb:close result)")

(def fixtures
  [[:repeat 5 [[2 3] [3 2]]]
   [:nearby 6 [[3 3]]]
   [:shift 2 [[1 1]]]
   [:impossible 7 []]
   [:chain nil '[[ten triple minus-four]]]])

(defn solve [s history seed arm all?]
  (let [q (assoc (first (facts/questions s)) :all? all?)
        names (into {} (map (juxt :cell :name)) (:choices q))
        original @#'continuation/invoke
        rerank (fn [plan [in :as args]]
                 (let [out (original plan args)]
                   (if (and (:choices in) (= (inc (count (:stack in))) (count (:stack out))))
                     (let [i (dec (count (:stack out)))
                           {:keys [cell remaining prefix]} (peek (:stack out))
                           p (into {} (map (fn [[k v]] [(names k) v])) prefix)
                           salt (bit-and 2147483647 (hash [seed i p]))
                           order (policy/rank-values history p (names cell) remaining salt)]
                       (assert (and (vector? order) (= (frequencies remaining) (frequencies order))))
                       (assoc-in out [:stack i :remaining] order))
                     out)))]
    (if (= arm :stock) (ddb/evaluate s q nil)
        (with-redefs-fn {#'continuation/invoke rerank} #(ddb/evaluate s q nil)))))

(def ^com.sun.management.ThreadMXBean clock (java.lang.management.ManagementFactory/getThreadMXBean))

(defn check [out expected names]
  (let [{:keys [answers nogoods status premises]} (:report out)]
    (assert (if (seq expected)
              (and (= 'satisfied status) (= 1 (count answers)) (some #{(first answers)} expected)
                   (= (mapv second premises) (first answers)))
              (and (= 'unsatisfiable status) (empty? answers))) [answers status])
    (doseq [proof nogoods row expected]
      (let [a (zipmap names row)]
        (assert (not-every? (fn [[k v]] (= (a k) v)) (:literals proof)))))))

(defn bench [base prior [label target expected] backward?]
  (let [s (prepare base (if target (sum-question target) chain))
        topo #(app/application-topologies (:program/net s))
        before (topo)
        names (mapv :name (:choices (first (facts/questions s))))
        history [(assoc (:report (solve (if target prior s) [] 0 :stock false)) :names names)]
        reference (solve s history 0 :stock true)]
    (assert (= expected (get-in reference [:report :answers])))
    (prn :training label (select-keys (first history) [:answers :nogoods]))
    (doseq [i (range 8)
            arm (if (= (even? i) backward?) [:rank :stock] [:stock :rank])]
      (let [seed (+ i (if backward? 100 0))
            b (.getCurrentThreadAllocatedBytes clock) c (.getCurrentThreadCpuTime clock) t (System/nanoTime)
            out (solve s history seed arm false)
            elapsed (- (System/nanoTime) t) cpu (- (.getCurrentThreadCpuTime clock) c)
            alloc (- (.getCurrentThreadAllocatedBytes clock) b)
            report (:report out)]
        (check out expected names)
        (when (>= i 3)
          (prn :sample label arm seed alloc cpu elapsed (:tells report) (:recoveries report) (:answers report)))))
    (let [r (solve s history 123 :rank true)]
      (assert (= (frequencies expected) (frequencies (get-in r [:report :answers]))))
      (assert (= before (topo)))
      (prn :all label :full-match (= reference r) :ordered (= expected (get-in r [:report :answers]))))))

(defn -main [& [order]]
  (policy/self-test)
  (let [session (project/open-project {}) rev (= order "reverse")]
    (try
      (loader/load-source! session "(load-lain \"lain:ddb\")")
      (let [prior (prepare @session (sum-question 5))]
        (doseq [f (if rev (reverse fixtures) fixtures)] (bench @session prior f rev)))
      (finally (project/close! session) (shutdown-agents)))))
