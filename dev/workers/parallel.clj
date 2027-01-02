(in-ns 'workers.trial)
(require '[propagators.infra.experimental.runner.concurrent :as concurrent])

;; The split and installed strategy are invariant across pool sizes.
(defn octants [q]
  (for [a [0 1] b [0 1] c [0 1]]
    (-> q (half-domain 0 a) (half-domain 1 b) (half-domain 2 c))))

(defn run-slices [pool width root slices policies]
  (let [outputs (vec (repeatedly (count slices) ids/new-node-id))
        install (fn [[network tasks] [id slice]]
                  (let [step (fn [_ _ _]
                               [(msg/message id
                                  (assoc (local-search root slice policies)
                                         :thread (.getId (Thread/currentThread))))])
                        [pid g] ((prop/construct-propagator ::solve step [] [id]) network)]
                    [g (conj tasks pid)]))
        [g tasks] (reduce install [(nb/install-cells outputs) []]
                          (map vector outputs slices))
        result ((concurrent/runner pool width (set tasks)) {:network g :tasks tasks})
        _ (assert (and (= :completed (:status result)) (empty? (:failures result)))
                  (:error result))
        network (runner/completed-network result)
        parts (mapv #(net/network-cell-strongest network %) outputs)]
    (doseq [{:keys [pending status answers]} parts]
      (assert (and (empty? pending) (= status (if (seq answers) 'completed 'unsatisfiable)))))
    {:answers (vec (mapcat :answers parts))
     :tells (reduce + (map :tells parts))
     :threads (count (set (map :thread parts)))}))

(defn sharded [pool width root q policies]
  (run-slices pool width root (octants q) policies))

(defn pool-info [width]
  (let [pool (Executors/newFixedThreadPool width)
        gate (CyclicBarrier. width)
        task (fn [] (.await gate 20 TimeUnit/SECONDS) (.getId (Thread/currentThread)))
        jobs (mapv (fn [_] (.submit ^ThreadPoolExecutor pool ^Callable task)) (range width))
        ids (conj (mapv #(.get % 30 TimeUnit/SECONDS) jobs) (.getId (Thread/currentThread)))]
    (assert (= (inc width) (count (set ids))))
    [pool (long-array ids)]))

(defn measure-width [pools root kind n expected strategy trial width]
  (let [[pool threads] (pools (max 1 width))
        dispatch (when (pos? width) (partial sharded pool width))
        before (counters threads)
        out (binding [*parallel-dispatch* dispatch] (wired root strategy))
        [cpu bytes ns] (mapv - (counters threads) before)]
    (assert (= (frequencies expected) (frequencies (:answers out))) [kind n width out])
    (when (zero? width)
      (assert (and (empty? (:pending out))
                   (= (:status out) (if (seq expected) 'completed 'unsatisfiable)))))
    (when (pos? trial)
      (println n (name kind) strategy trial width (or (:threads out) 1) ns cpu bytes
               (:tells out) (count expected))
      (flush))))

(defn study [base pools n kind strategy reverse? sweep?]
  (let [[_ source answers] (problem kind n)
        root (submit (atom base) (str source " (ddb:solve-all goal) (ddb:close goal)"))
        topology #(vec (app/application-topologies (:program/net root)))
        snapshot (topology)
        widths [1 2 4 8]]
    (assert (seq snapshot))
    (hard-handlers
     (fn []
       (doseq [trial (range (if sweep? -2 0) 4)
               width (if (= (odd? trial) reverse?) widths (reverse widths))]
         (measure-width pools root kind n answers strategy trial width))
       ;; Above the direct join budget, screen the expensive unsplit path once.
       (when (and (not sweep?) (or (< n 20) (= kind :unsat) (not reverse?)))
         (doseq [trial (if (and (= n 20) (not= kind :unsat)) [1] (range 4))]
           (measure-width pools root kind n answers strategy trial 0)))))
    (assert (= snapshot (topology)))))

(if (#{"network" "choose" "stale" "async" "adaptive" "indexed"} (nth *command-line-args* 4 nil))
  (load-file "dev/workers/within.clj")
  (let [[size workload _ order strategy] *command-line-args*
      session (project/open-project {})
      pools (into {} (map #(vector % (pool-info %)) [1 2 4 8]))]
  (try
    (let [base (submit session (str "(load-lain \"lain:ddb\")\n" orders))
          kinds (if (= workload "batch") [:triples :chain :unsat] [(keyword workload)])
          sweep? (= strategy "sweep")
          policies (if sweep? '[declared newest narrow-first] [(symbol (or strategy "declared"))])
          cases (for [kind kinds policy policies] [kind policy])]
      (doseq [[kind policy] (if (= order "reverse") (reverse cases) cases)]
        (study base pools (parse-long size) kind policy (= order "reverse") sweep?)))
    (finally
      (doseq [[pool _] (vals pools)] (.shutdownNow ^ThreadPoolExecutor pool))
      (project/close! session)
      (shutdown-agents)))))
