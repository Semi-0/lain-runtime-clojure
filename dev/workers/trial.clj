(ns workers.trial
  (:require [propagators.compiler.lowering.application :as app]
            [propagators.infra.cells.value :as value]
            [propagators.infra.ids :as ids]
            [propagators.infra.message :as msg]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.infra.runner :as runner]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.ddb.facts :as facts]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader])
  (:import [java.util.concurrent Callable CyclicBarrier Executors ThreadPoolExecutor TimeUnit]
           [java.lang.management ManagementFactory]))

(def fixtures
  [[:triples "(domain a (range 1 5)) (domain b (range 1 5)) (domain c (range 1 5))
              (define goal (= (+ (* a a) (* b b)) (* c c)))" [[3 4 5] [4 3 5]]]
   [:unsat "(domain a (range 1 3)) (domain b (range 1 3)) (domain c (range 1 3))
            (define goal (> b (* b c)))" []]
   [:chain "(define goal (= (c (b (a 5))) 41))
            (define a ((hypo-net 'one) [x] (+ x 1)))
            (define a ((hypo-net 'ten) [x] (+ x 10)))
            (define b ((hypo-net 'double) [x] (* x 2)))
            (define b ((hypo-net 'triple) [x] (* x 3)))
            (define c ((hypo-net 'minus-one) [x] (- x 1)))
            (define c ((hypo-net 'minus-four) [x] (- x 4)))" '[[ten triple minus-four]]]])

(defn prepare [base [_ src expected]]
  ;; Capture the exact input of the installed evaluator before launching any workers.
  (let [session (atom base) observed (atom nil) original ddb/evaluate
        submission (with-redefs [ddb/evaluate (fn [s q prior]
                                                (reset! observed s)
                                                (original s q prior))]
                     (project/submit-source! session
                       {:source (str src " (ddb:solve-all goal) (ddb:close goal)")
                        :client-id "probe"}))
        report (-> @session :ddb/queries vals first :report)]
    (assert (and (nil? (:error submission)) (empty? (:runtime/errors @session))
                 (= expected (:answers report)) (empty? (:ddb/queries @observed)))
            [(:error submission) report])
    [@observed report]))


(def partial-fixture
  [:partial "(domain a (range 1 3)) (domain b (range 1 3)) (domain c (range 1 3))
             (define goal (= b (* b c)))"
   (vec (for [a (range 1 4) b (range 1 4)] [a b 1]))])

;; Only the unmodified solver's observations from this exact fixed root are eligible.
;; No import from mutable/live problems. A local exhaustion is never a proof.
(defn certificates [scope question packets]
  (let [domains (into {} (map (juxt :cell (comp set :values)) (:choices question)))]
    (vec (distinct
          (for [packet packets :when (identical? scope (:scope packet))
                {:keys [literals evidence] :as proof} (:proofs packet)
                :when (and (seq literals) (empty? evidence)
                           (every? (fn [[k v]] (contains? (domains k) v)) literals))]
            proof)))))

(defn verify-receipt []
  (let [q {:choices [{:cell :a :values [0 1]}]}
        scope (Object.)
        proof {:literals {:a 1} :observed [false] :expected true}
        packet {:scope scope :proofs [proof]}
        stale (assoc packet :scope (Object.))]
    (assert (= [proof] (certificates scope q [packet packet])))
    (assert (empty? (certificates scope q [stale (assoc packet :proofs
                                                        [{:literals {}}
                                                         {:literals {:x 4}}
                                                         {:literals {:a 2}}
                                                         (assoc proof :evidence [:clock])])])))))

(defn half-domain [q axis side]
  (update-in q [:choices axis :values]
             (fn [xs]
               (let [cut (quot (count xs) 2)]
                 (assert (pos? cut))
                 (if (zero? side) (subvec xs 0 cut) (subvec xs cut))))))

(defn run-question [root slice proofs]
  (let [result (ddb/evaluate root slice {:nogoods proofs})]
    {:report (:report result) :proofs (subvec (:nogoods result) (count proofs))
     :accepted (count proofs)}))

(defn reorder [slice packets rank seed]
  ;; Rank at handoff only. The prefix contains forced choices preceding this axis.
  (if (and rank (seq packets))
    (let [choices (:choices slice)
          names (mapv :name choices)
          history (mapv #(assoc (:report %) :names names) packets)]
      (assoc slice :choices
             (mapv (fn [i {:keys [name values] :as choice}]
                     (let [forced (take-while #(= 1 (count (:values %))) (take i choices))
                           prefix (into {} (map (juxt :name (comp first :values))) forced)
                           order (rank history prefix name values (+ seed i))]
                       (assert (= (frequencies values) (frequencies order)))
                       (assoc choice :values order)))
                   (range) choices)))
    slice))

(defn dag [root q {:keys [mode rank seed run-slice]}]
  ;; Each of the two first-wave propagators emits exactly one result, including
  ;; an empty proof vector. Each second-wave worker consumes both messages.
  (let [scope (Object.)
        cells (vec (repeatedly 4 ids/new-node-id))
        senders (subvec cells 0 2)
        install
        (fn [[n ids] i]
          (let [first-wave? (< i 2)
                slice (-> q (half-domain 0 (quot i 2)) (half-domain 1 (mod i 2)))
                step
                (fn [inputs [out] n]
                  (let [messages (mapv #(net/network-cell-strongest n %) inputs)]
                    (when (every? #(not (value/unusable? %)) messages)
                      (let [packets (case mode
                                      :silent []
                                      :local (when-not first-wave? [(messages (mod i 2))])
                                      :peer (when-not first-wave? [(messages (- 1 (mod i 2)))])
                                      messages)
                            proofs (if (seq packets) (certificates scope q packets) [])
                            ordered (reorder slice packets rank (+ (or seed 0) (* i 13)))]
                        [(msg/message out (assoc (if run-slice
                                                 (run-slice root ordered proofs packets i)
                                                 (run-question root ordered proofs)) :scope scope))]))))
                [id n] ((prop/construct-propagator ::shard step
                                                    (if first-wave? [] senders)
                                                    [(cells i)]) n)]
            [n (conj ids id)]))
        [n ids] (reduce install [(nb/install-cells cells) []] (range 4))]
    {:network n :tasks (subvec ids 0 2) :cells cells :ids (set ids)}))

(defn execute [root q mode run]
  (if (= mode :single)
    [(run-question root q [])]
    (let [{:keys [network tasks cells ids]} (dag root q (if (map? mode) mode {:mode mode}))
          execution (run ids {:network network :tasks tasks})
          settled (runner/completed-network execution)]
      (mapv #(dissoc (net/network-cell-strongest settled %) :scope) cells))))

(defn serial [_ {:keys [network tasks]}] (runner/run-network tasks network))

(defn check
  ([cases expected] (check cases expected #{(quote completed) (quote unsatisfiable)}))
  ([cases expected statuses]
  (let [reports (map :report cases)]
    (assert (every? #(statuses (:status %)) reports))
    (assert (= (frequencies expected) (frequencies (mapcat :answers reports))))
    (let [lookup (for [{:keys [nogoods]} reports
                       {:keys [literals]} nogoods]
                   (into {} literals))]
      (doseq [row expected
              proof lookup]
        (assert (not-every? (fn [[k v]] (= v (get (zipmap '[a b c] row) k))) proof))))
    (into {:delivered (reduce + (map :accepted cases))}
          (for [k [:tells :recoveries :pruned]] [k (reduce + (map k reports))])))))

(def ^com.sun.management.ThreadMXBean clock (ManagementFactory/getThreadMXBean))

(defn counters [^longs threads]
  [(reduce + (.getThreadCpuTime clock threads))
   (reduce + (.getThreadAllocatedBytes clock threads))
   (System/nanoTime)])

(defn benchmark [threads base [label _ expected :as fixture] reverse? parallel]
  (let [[root reference] (prepare base fixture)
        topology #(app/application-topologies (:program/net root))
        snapshot (vec (topology))
        q (first (facts/questions root))
        _ (assert (and (:all? q) (:closed? q) (nil? (:limit q)) (:relation q)))
        run (fn [mode executor] (execute root q mode executor))
        modes [:single :silent :relay]
        controls (into {} (for [mode modes]
                             (let [r (run mode serial)]
                               (check r expected)
                               [mode r])))
        arms (cond-> [[:single serial] [:silent serial] [:relay serial]]
               parallel (into [[:silent parallel] [:relay parallel]]))]
    (assert (seq snapshot))
    (assert (= reference (-> controls :single first :report)))
    (doseq [i (range 6)
            [mode executor] (if (= reverse? (odd? i)) arms (reverse arms))]
      (let [before (counters threads)
            out (run mode executor)
            [cpu bytes wall] (mapv - (counters threads) before)
            counts (check out expected)]
        (assert (= snapshot (vec (topology))))
        (assert (= out (controls mode)))
        (when (>= i 3)
          (prn (merge {:case label :mode mode :runner (if (= executor serial) :serial :concurrent)
                       :trial (- i 3) :cpu-ns cpu :bytes bytes :wall-ns wall}
                      counts))
          (flush))))))

(defn main [parallel? reverse? bench]
  (let [pool (Executors/newFixedThreadPool 2)
        gate (CyclicBarrier. 2)
        id (fn [] (.await gate 10 TimeUnit/SECONDS) (.getId (Thread/currentThread)))
        fs (repeatedly 2 #(.submit ^ThreadPoolExecutor pool ^Callable id))
        threads (long-array (conj (mapv #(.get % 30 TimeUnit/SECONDS) (vec fs))
                                  (.getId (Thread/currentThread))))
        session (project/open-project {})]
    (try
      (assert (and (.isThreadCpuTimeEnabled clock) (.isThreadAllocatedMemoryEnabled clock)
                   (= 3 (count (distinct threads)))))
      (loader/load-source! session "(load-lain \"lain:ddb\")")
      (let [parallel (when parallel?
                       (let [make (requiring-resolve 'propagators.infra.experimental.runner.concurrent/runner)]
                         (fn [ids state] ((make pool 2 ids) state (get state :budget Long/MAX_VALUE)))))]
        (doseq [fixture (conj fixtures partial-fixture)]
          (bench threads @session fixture reverse? parallel)))
      (finally (.shutdownNow pool) (project/close! session) (shutdown-agents)))))

(verify-receipt)
(when-not (= "policies" (first *command-line-args*))
  (main (= "parallel" (first *command-line-args*)) (= "reverse" (second *command-line-args*)) benchmark))
