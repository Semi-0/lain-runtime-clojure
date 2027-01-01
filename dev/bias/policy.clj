(ns bias.policy
  "Diagnostic ordering only. The installed solver checks every proposed choice."
  (:import [java.util SplittableRandom]))

(defn- extends-assignment? [row required]
  (every? (fn [[k v]] (= v (get row k ::missing))) required))

(defn- observations [history prefix name]
  (reduce
   (fn [[wins losses] {:keys [names answers nogoods]}]
     [(reduce (fn [counts answer]
                (let [row (zipmap names answer)]
                  (if (and (contains? row name) (extends-assignment? row prefix))
                    (update counts (row name) (fnil inc 0))
                    counts)))
              wins answers)
      (reduce (fn [counts {:keys [literals]}]
                (let [clause (into {} literals)]
                  (if (and (contains? clause name)
                           (extends-assignment? prefix (dissoc clause name)))
                    (update counts (clause name) (fnil inc 0))
                    counts)))
              losses nogoods)])
   [{} {}] history))

(defn- gamma [^SplittableRandom rng n]
  (loop [left (long n) total 0.0]
    (if (zero? left)
      total
      (recur (dec left) (- total (Math/log (- 1.0 (.nextDouble rng))))))))

(defn rank-values [history prefix name values seed]
  (let [[wins losses] (observations history prefix name)
        rng (SplittableRandom. (long seed))
        score (fn [v]
                (let [a (gamma rng (inc (get wins v 0)))
                      b (gamma rng (inc (get losses v 0)))]
                  [v (/ a (+ a b))]))]
    (mapv first (sort-by second > (mapv score values)))))

(defn self-test []
  (let [history '[{:names [a b spare]
                   :answers [[1 left 2] [2 right 1]]
                   :nogoods [{:literals [[a 1] [b right]]}
                             {:literals [[spare 2]]}]}]
        values '[left right]]
    (assert (= '[{left 1} {right 1}] (observations history '{a 1} 'b)))
    (assert (= '[{right 1} {}] (observations history '{a 2} 'b)))
    (assert (= '[{left 1 right 1} {}] (observations history {} 'b)))
    (assert (= '[{} {right 1}] (observations history '{a 1 spare 1} 'b)))
    (assert (= '[{1 1 2 1} {2 1}] (observations history {} 'spare)))
    (let [irrelevant '[{:names [a] :answers [[1]] :nogoods [{:literals [[a 2]]}]}]
          rank #(rank-values % '{a 1} 'b values 37)]
      (assert (= (rank history) (rank (into history irrelevant)) (rank history)))
      (assert (= (frequencies values) (frequencies (rank history)))))
    true))
