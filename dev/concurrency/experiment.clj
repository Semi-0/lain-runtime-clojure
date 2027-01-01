(ns concurrency.experiment
  (:require [propagators.compiler.lowering.application :as app]
            [propagators.infra.cells.value :as value]
            [propagators.infra.ids :as ids]
            [propagators.infra.message :as msg]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.network-patch :as patch]
            [propagators.infra.propagator :as prop]
            [propagators.infra.runner :as runner]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.ddb.facts :as facts]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader])
  (:import [java.util.concurrent Callable CyclicBarrier Executors ThreadPoolExecutor TimeUnit]
           [java.lang.management ManagementFactory]))

(defn pair [^ThreadPoolExecutor pool f g]
  (let [a (.submit pool ^Callable f)
        b (.submit pool ^Callable g)]
    [(.get a 60 TimeUnit/SECONDS) (.get b 60 TimeUnit/SECONDS)]))

(defn settle [n op]
  (let [[tasks updated] (patch/apply-root-patch op n)]
    (runner/completed-network (runner/run-network tasks updated))))

(defn publish [ref op ^CyclicBarrier gate]
  ;; Only replay pure declarations/messages. Side effects must never run on retries.
  (loop [retries 0]
    (let [before @ref after (settle before op)]
      (when (and gate (zero? retries)) (.await gate 10 TimeUnit/SECONDS))
      (if (compare-and-set! ref before after) retries (recur (inc retries))))))

(defn witness []
  (let [[x y p] (repeatedly 3 ids/new-node-id)
        base (nb/install-cells [x y])
        install (patch/declare-propagator
                 p :increment [x] [y]
                 (prop/concrete-propagator
                  (fn [[in] [out] n]
                    [(msg/message out (inc (net/network-cell-strongest n in)))])))
        write (msg/message x 41)
        read-net (fn [n] [(net/net-graph n) (net/net-dict n) (net/net-relationship n)
                          (set (keys (net/net-env n)))
                          (mapv #(net/network-lookup-cell n %) [x y])
                          (some-> (net/network-lookup-propagator n p) prop/prop-name)])
        normal (settle (settle base install) write)
        written (settle base write)
        ;; Negative control: read before the write, link after it, drop initial activation.
        [_ broken] (patch/apply-root-patch install written)]
    (assert (value/nothing? (net/network-cell-strongest base x)))
    (assert (= 41 (net/network-cell-strongest broken x)))
    (assert (value/nothing? (net/network-cell-strongest broken y)))
    (assert (= 42 (net/network-cell-strongest normal y)))
    (assert (= (read-net normal) (read-net (settle written install))
               (read-net (settle (settle normal install) write))))
    (assert (= [p] (vec (nb/neighbor-propagator-ids normal x))))
    (assert (value/contradiction?
             (net/network-cell-strongest (settle normal (msg/message y 43)) y)))
    {:base base :install install :write write :read-net read-net :gold (read-net normal)}))

(defn race [pool {:keys [base install write read-net gold]} forced?]
  (let [ref (atom base)
        gate (when forced? (CyclicBarrier. 2))
        retries (reduce + (pair pool #(publish ref install gate) #(publish ref write gate)))]
    (when forced? (assert (= 1 retries)))
    (assert (= gold (read-net @ref)))
    retries))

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

(defn solve [pool state mode]
  ;; Same full-domain relation. Assign disjoint ranges of the first choice to
  ;; intact World continuations. No local failure ever crosses the partition.
  (let [q (first (facts/questions state))
        run (fn [question] (:report (ddb/evaluate state question nil)))
        xs (get-in q [:choices 0 :values])
        cut (quot (count xs) 2)
        left #(run (assoc-in q [:choices 0 :values] (subvec xs 0 cut)))
        right #(run (assoc-in q [:choices 0 :values] (subvec xs cut)))
        reports (case mode
                  :stock [(run q)]
                  :serial [(left) (right)]
                  :parallel (pair pool left right))]
    {:reports reports :answers (into [] (mapcat :answers) reports)}))

(def ^com.sun.management.ThreadMXBean clock (ManagementFactory/getThreadMXBean))

(defn counters [^longs threads]
  (let [time (reduce + (.getThreadCpuTime clock threads))
        bytes (reduce + (.getThreadAllocatedBytes clock threads))]
    [time bytes (System/nanoTime)]))

(defn sample [threads f]
  (let [before (counters threads)
        result (f)
        after (counters threads)]
    [result (mapv - after before)]))

(defn benchmark [pool threads base [label _ expected :as fixture] reverse?]
  (let [[root reference] (prepare base fixture)
        topology #(app/application-topologies (:program/net root))
        snapshot (vec (topology))
        split (solve pool root :serial)
        modes [:stock :serial :parallel]]
    (assert (seq snapshot))
    (assert (= expected (:answers split)))
    (doseq [i (range 10)
            mode (if (= reverse? (odd? i)) modes (reverse modes))]
      (let [[out [cpu bytes wall]] (sample threads #(solve pool root mode))
            reports (:reports out)]
        (assert (and (= snapshot (vec (topology))) (= expected (:answers out))))
        (if (= mode :stock)
          (assert (= [reference] reports))
          (assert (= split out)))
        (when (>= i 3)
          (prn {:case label :mode mode :trial (- i 3) :cpu-ns cpu :bytes bytes :wall-ns wall
                :children (reduce + (map :tells reports)) :pruned (reduce + (map :pruned reports))
                :conflicts (reduce + (map :recoveries reports))
                :same-tree (= (:tree reference) (vec (mapcat :tree reports)))}))))))

(let [pool (Executors/newFixedThreadPool 2)
      gate (CyclicBarrier. 2)
      id #(do (.await gate 10 TimeUnit/SECONDS) (.getId (Thread/currentThread)))
      threads (long-array (conj (pair pool id id) (.getId (Thread/currentThread))))
      session (project/open-project {})]
  (try
    (assert (and (.isThreadCpuTimeEnabled clock) (.isThreadAllocatedMemoryEnabled clock)
                 (= 3 (count (distinct threads)))))
    (let [w (witness)]
      (doseq [forced? [true false]]
        (prn {:forced forced? :races 1000
              :retries (reduce + (repeatedly 1000 #(race pool w forced?)))})))
    (loader/load-source! session "(load-lain \"lain:ddb\")")
    (doseq [fixture fixtures]
      (benchmark pool threads @session fixture (= "reverse" (first *command-line-args*))))
    (finally (.shutdownNow pool) (project/close! session) (shutdown-agents))))
