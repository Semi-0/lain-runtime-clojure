(ns autonomous.probe
  (:require [clojure.java.io :as io]
            [propagators.compiler.model.env :as env]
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

(defn resolve-step [s name]
  (let [n (:program/net s)]
    (facts/base n (env/resolve-binding-id n (:program/env s) name))))

(defn path-order [a b]
  (let [n (min (count a) (count b))
        k (compare (subvec a 0 n) (subvec b 0 n))]
    (if (zero? k) (compare (count a) (count b)) k)))

(defn run-jobs
  "Single-thread deterministic transport for a tree of independent messages.
   Workers supply all branching, recipients, emitted values and continuations.
   Each call uses a fresh plan table and mailboxes scoped to that call."
  [n initial start collect schedule]
  (let [plans (volatile! {})
        call (fn [{:keys [next] :as s}]
               (let [plan (or (get @plans next)
                              (let [p (#'continuation/application n next 1)]
                                (vswap! plans assoc next p)
                                p))
                     out (#'continuation/invoke plan [s])]
                 (assert (and (map? out) (:next out)) (type out))
                 out))]
    (loop [queue [[[] (assoc initial :next start)]] knowledge [] log {}]
      (if-let [[address packet] (peek queue)]
        (let [out (loop [job (assoc packet :knowledge knowledge)]
                    (let [v (call job)]
                      (if (or (:fan v) (= 'done (:next v))) v (recur v))))
              payload (dissoc out :fan :knowledge :send)
              jobs (map-indexed (fn [i x] [(conj address i) (assoc payload :item x)]) (:fan out))]
          (recur (into (pop queue) (if (= schedule :reverse) jobs (reverse jobs)))
                 (if (= schedule :silent) knowledge (into knowledge (:send out)))
                 (if (seq address)
                   (assoc log address (select-keys out [:status :assignment :proof :row]))
                   log)))
        (let [ordered (mapv log (sort path-order (keys log)))]
          (loop [s (assoc initial :tree ordered :next collect)]
            (if (= 'done (:next s)) s (recur (call s)))))))))

(defn solve [s mode]
  (let [q (first (facts/questions s))
        run continuation/run]
    (assert (and (:all? q) (seq (:choices q)) (nil? (:limit q))))
    (if (= :stock mode)
      (ddb/evaluate s q nil)
      (with-redefs [continuation/run
                    (fn [net init]
                      (if (:choices init)
                        (run-jobs net init (resolve-step s 'local:open)
                                  (resolve-step s 'local:collect) mode)
                        (run net init)))]
        (ddb/evaluate s q nil)))))

(def sum "(domain x (list 1 2)) (domain y (list 1 2))
          (define goal (= (+ x y) 3)) (ddb:solve-all goal) (ddb:close goal)")

(def tests
  [[:sum sum [[1 2] [2 1]] 'completed]
   [:transfer "(domain spare (list 1 2)) (domain x (list 1 2))
               (define goal (data:pick (= x 2) true false))
               (ddb:solve-all goal) (ddb:close goal)" [[1 2] [2 2]] 'completed]
   [:closed "(domain x (list 1 2)) (define goal (= x 3))
             (ddb:solve-all goal) (ddb:close goal)" [] 'unsatisfiable]
   [:open "(domain x (list 1 2)) (define goal (= x 3))
           (ddb:solve-all goal)" [] 'pending]
   [:extended "(domain x (list 1 2 3)) (define goal (= x 3))
               (ddb:solve-all goal) (ddb:close goal)" [[3]] 'completed]
   [:missing "(define f ((hypo-net 'late) [x] (+ x unknown)))
              (define goal (= (f 2) 6)) (ddb:solve-all goal) (ddb:close goal)" [] 'pending]
   [:chain "(define result (c (b (a 5)))) (<-> result 41)
            (define report (ddb:solve-all result))
            (define a ((hypo-net 'plus-one) [x] (+ x 1)))
            (define a ((hypo-net 'plus-ten) [x] (+ x 10)))
            (define b ((hypo-net 'double) [x] (* x 2)))
            (define b ((hypo-net 'triple) [x] (* x 3)))
            (define c ((hypo-net 'minus-one) [x] (- x 1)))
            (define c ((hypo-net 'minus-four) [x] (- x 4)))"
    '[[plus-ten triple minus-four]] 'completed]])

(def clock (java.lang.management.ManagementFactory/getThreadMXBean))

(defn sample [s mode]
  (let [^com.sun.management.ThreadMXBean c clock
        bytes (.getCurrentThreadAllocatedBytes c)
        cpu (.getCurrentThreadCpuTime c)
        t (System/nanoTime)
        out (solve s mode)]
    [out [(- (.getCurrentThreadAllocatedBytes c) bytes)
          (- (.getCurrentThreadCpuTime c) cpu) (- (System/nanoTime) t)]]))

(defn progress-test [file]
  (load-file file)
  (let [frontier (resolve 'differential-dataflow.frontier/frontier)
        lte? (resolve 'differential-dataflow.frontier/frontier-lte-version?)
        complete? (fn [q1 q2 transit t] (not (lte? (frontier (concat q1 q2 transit)) t)))]
    (assert (not (complete? [] [] [3] 3)))
    (assert (not (complete? [] [3] [] 3)))
    (assert (complete? [] [] [4] 3))
    (assert (complete? [] [] [] 3))
    (prn :frontier :passed)))

(defn verify [s id answers status]
  (let [baseline (solve s :stock)
        candidate (solve s :forward)
        reverse-run (solve s :reverse)
        report (:report baseline)]
    (assert (= [answers status] ((juxt :answers :status) report)) [id report])
    (assert (= baseline candidate) [id report (:report candidate)])
    (if (= id :transfer)
      (do
        (assert (= (update baseline :report dissoc :tree)
                   (update reverse-run :report dissoc :tree)))
        (assert (not= (:tree report) (get-in reverse-run [:report :tree]))))
      (assert (= baseline reverse-run) id))
    (prn :trace id report)
    (when (= id :transfer)
      (let [silent (:report (solve s :silent))]
        (prn :delivery-disabled silent)
        (assert (= (:answers silent) answers))
        (assert (< (:tells report) (:tells silent)))))
    baseline))

(defn -main [frontier-file & [order]]
  (progress-test frontier-file)
  (let [session (project/open-project {})]
    (try
      (loader/load-source! session "(load-lain \"lain:ddb\")")
      (loader/load-source! session (slurp (io/resource "autonomous/choice.lain")))
      (doseq [[id src answers status] (if (= "reverse" order) (reverse tests) tests)]
        (let [s (prepare @session src)
              n (:program/net s)
              topology (app/application-topologies n)
              expected (verify s id answers status)]
          (assert (app/compiler-callable? (resolve-step s 'local:choose)))
          (when order
            (doseq [i (range 8)
                    mode (if (= (even? i) (= order "reverse"))
                           [:forward :stock] [:stock :forward])]
              (let [[out cost] (sample s mode)]
                (assert (= expected out))
                (when (>= i 3) (prn :sample id mode (- i 3) cost)))))
          (assert (= topology (app/application-topologies n)))))
      (finally (project/close! session) (shutdown-agents)))))
