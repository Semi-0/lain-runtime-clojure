(ns bias.cold-test
  "Deterministic policy controls for cold, first-answer DDB.
   Run with the alpha.3 JRE and classpath lib/*:dev, clojure.main -m bias.cold-test."
  (:require [bias.policy :as policy]))

(defn history [clause]
  [{:names '[spare x y] :answers [] :nogoods [{:literals (vec clause)}]}])

(defn penalty [clause prefix name]
  (second (#'policy/observations (history clause) prefix name)))

(defn logical-match? [clause assignment]
  (= clause (select-keys assignment (keys clause))))

(defn check-coverage []
  ;; Each of the 26 nonempty clauses specifies a value for some subset
  ;; of the three decisions. Enumerate all seven proper prefixes of the
  ;; binary decision tree, including prefixes already blocked by a proof.
  (let [choices '[spare x y]
        clauses (for [a [nil 1 2] b [nil 1 2] c [nil 1 2]
                      :let [clause (into {} (filter val (zipmap choices [a b c])))]
                      :when (seq clause)] clause)
        counts (frequencies
                (for [clause clauses
                      prefix '[{} {spare 1} {spare 2} {spare 1 x 1}
                               {spare 1 x 2} {spare 2 x 1} {spare 2 x 2}]
                      :let [name (choices (count prefix))]
                      v [1 2]
                      :let [penalized (contains? (penalty clause prefix name) v)
                            blocked (logical-match? clause (assoc prefix name v))]]
                  (do
                    (assert (= penalized (and blocked (contains? clause name))))
                    (cond penalized :penalized-and-blocked
                          blocked :prefix-already-blocked
                          :else :eligible))))]
    (assert (= 364 (reduce + (vals counts))))
    counts))

(defn check-rank [prefix name values proof seed]
  (let [order (policy/rank-values proof prefix name values seed)]
    (assert (= order (policy/rank-values proof prefix name values seed)))
    (assert (= (frequencies order) (frequencies values)))
    order))

(defn cold-step [seed]
  ;; A partial failure (b=1,c=2) learned under a=1 transfers to a=2.
  ;; It is misleading if applied to b=2. Before a proof is learned,
  ;; compare the exact same seed, prefix and domain without bias.
  (let [values [1 2 3]
        prefix '{a 2 b 1}
        h '[{:names [a b c] :answers [] :nogoods [{:literals [[b 1] [c 2]]}]}]
        rank #(check-rank %1 'c values %2 seed)
        cold (rank prefix [])
        warm (rank prefix h)
        viable #(first (remove #{2} %))]
    (assert (= cold (rank '{a 2 b 2} h) (rank '{a 2} h)))
    (assert (= warm (rank '{a 1 b 1} h)))
    ;; After a conflict at y, that y is gone from this frame. Moving up
    ;; to x removes y from the prefix, so neither step can use the proof.
    (let [past (history '{x 1 y 1})]
      (assert (= (check-rank '{x 1} 'y [2 3] past seed)
                 (check-rank '{x 1} 'y [2 3] [] seed)))
      (assert (= (check-rank {} 'x [1 2 3] past seed)
                 (check-rank {} 'x [1 2 3] [] seed))))
    ;; Sequentially rank the untried values exactly once per proposal.
    ;; No positive probability assumption is needed to exhaust this frame.
    (loop [left values tried []]
      (if (seq left)
        (let [[v & rest] (check-rank prefix 'c left h (+ seed (count tried)))]
          (recur (vec rest) (conj tried v)))
        (assert (= (sort tried) values))))
    ;; A symbolic chain with a missing third literal cannot penalize
    ;; the second choice in this policy.
    (let [sym '[{:names [a b c] :answers []
                 :nogoods [{:literals [[a one] [b double] [c minus-one]]}]}]]
      (assert (= (check-rank '{a one} 'b '[double triple] sym seed)
                 (check-rank '{a one} 'b '[double triple] [] seed))))
    {:cold-first (first cold) :after-first (first warm)
     :cold-eligible-first (viable cold) :after-eligible-first (viable warm)}))

(defn -main [& _]
  (assert (policy/self-test))
  (prn (check-coverage))
  (let [rows (mapv cold-step (range 4096))]
    (doseq [k [:cold-first :after-first :cold-eligible-first :after-eligible-first]]
      (prn k (frequencies (map k rows))))))
