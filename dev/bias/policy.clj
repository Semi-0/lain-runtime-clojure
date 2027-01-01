(ns bias.policy
  "Experimental individual-premise ordering for the alpha.3 research harness."
  (:import [java.util SplittableRandom]))

(defn- observations [history choice]
  (reduce
   (fn [counts {:keys [names answers nogoods]}]
     (let [i (.indexOf ^java.util.List names choice)
           wins (if (neg? i)
                  counts
                  (reduce (fn [m row]
                            (update-in m [(nth row i) :wins] (fnil inc 0)))
                          counts answers))]
       (reduce (fn [m {:keys [literals]}]
                 (if-let [entry (find (into {} literals) choice)]
                   (update-in m [(val entry) :losses] (fnil inc 0))
                   m))
               wins nogoods)))
   {} history))

(defn- gamma [^SplittableRandom rng n]
  ;; Gamma(n,1) for positive integer n is a sum of n independent exponentials.
  (loop [left (long n) total 0.0]
    (if (zero? left)
      total
      (recur (dec left) (- total (Math/log (- 1.0 (.nextDouble rng))))))))

(defn- draw [rng {:keys [wins losses] :or {wins 0 losses 0}}]
  (let [a (gamma rng (inc wins))
        b (gamma rng (inc losses))]
    (if (zero? (+ a b)) 0.5 (/ a (+ a b)))))

(defn rank-values [history _prefix name values seed]
  (let [counts (observations history name)
        rng (SplittableRandom. (long seed))
        scored (mapv (fn [v] [v (draw rng (get counts v))]) values)]
    (mapv first (sort-by second > scored))))

(defn self-test []
  (let [report '{:names [y x] :answers [[3 good] [4 good]]
                 :nogoods [{:literals [[x bad] [y 3]]}
                           {:literals [[y 3]]}]}
        unrelated '{:names [y] :answers [[1]] :nogoods [{:literals [[y 2]]}]}
        values '[bad good new]
        rank #(rank-values %1 %2 'x values %3)]
    (assert (= '{good {:wins 2} bad {:losses 1}} (observations [report] 'x)))
    (assert (= [] (rank-values [] {} 'x [] 0)))
    (assert (= {2 2 3 1} (frequencies (rank-values [] {} 'x [2 3 2] 0))))
    (doseq [seed (range 64)]
      (let [order (rank [report] {} seed)]
        (assert (= (frequencies values) (frequencies order)))
        (assert (= order (rank [report] {} seed)
                   (rank [report unrelated] '{y 9} seed)))))
    (let [prior (vec (repeat 12 report))]
      (assert (> (count (filter #(= 'good (first (rank prior {} %))) (range 100))) 85)))
    true))
