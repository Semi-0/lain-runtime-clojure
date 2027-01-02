(load-file "dev/workers/trial.clj")
(in-ns 'workers.trial)
(require '[workers.individual :as ind] '[workers.conditional :as dep] '[workers.repair :as repair])

(defn random-order [_ _ _ values seed]
  (let [rng (java.util.Random. seed)]
    (mapv second (sort-by first (mapv #(vector (.nextDouble rng) %) values)))))

(def arms [[:relay nil] [:local nil] [:peer nil] [:random random-order]
           [:individual ind/rank-values] [:conditional dep/rank-values] [:repair repair/rank-values]])

(defn policies [threads base [label _ expected :as fixture] reverse? parallel]
  (let [[root reference] (prepare base fixture)
        q (first (facts/questions root))
        topology #(vec (app/application-topologies (:program/net root)))
        before (topology)]
    (assert (and (:all? q) (:closed? q) (:relation q) (seq before)))
    (doseq [i (range 6)
            [mode rank] (if (= reverse? (odd? i)) arms (reverse arms))]
      (let [seed (+ i (if reverse? 100 0))
            opts {:mode mode :rank rank :seed seed}
            start (counters threads)
            out (execute root q opts parallel)
            [cpu alloc wall] (mapv - (counters threads) start)
            counts (check out expected)]
        (assert (= before (topology)))
        (when (zero? i) (assert (= out (execute root q opts serial))))
        (when (>= i 3)
          (prn (merge {:case label :mode mode :trial seed :bytes alloc
                       :wall-ns wall :cpu-ns cpu} counts))
          (flush))))))

(main true (= "reverse" (second *command-line-args*)) policies)
