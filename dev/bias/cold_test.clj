(ns bias.cold-test
  "Deterministic policy controls. No JVM timing or solver claims here."
  (:require [bias.policy :as policy]
            [clojure.test :refer [deftest is run-tests]]))

(defn- rank [history seed]
  (policy/rank-values history '{x 2} 'y [1 2] seed))

(def joint-failure
  ;; In x+y=3, x=1 with y=1 fails. Under x=2, y=1 is the only solution.
  '{:names [x y] :answers [] :nogoods [{:literals [[x 1] [y 1]]}]})

(def single-failure
  ;; For y=2 with x irrelevant, a failure of y=1 transfers across prefixes.
  '{:names [x y] :answers [] :nogoods [{:literals [[y 1]]}]})

(def first-answer
  ;; One cumulative report at an all-answer continuation, never an old solve.
  (assoc joint-failure :answers [[1 2]]))

(defn- first-count [report]
  (count (filter #(= 1 (first (rank (if report [report] []) %))) (range 4096))))

(deftest individual-credit
  (let [cold (first-count nil)
        joint (first-count joint-failure)
        single (first-count single-failure)
        extended (first-count first-answer)]
    (prn {:seeds 4096 :first-y-1 {:cold cold :joint joint :single single
                                  :joint-and-answer extended}})
    ;; The posterior treats a conditional failure and an unconditional one
    ;; identically. Its lower ranking of y=1 helps one fixture and hurts the other.
    (is (= single joint))
    (is (< extended joint cold))
    (is (< 1900 cold 2200))
    (is (< 1230 joint 1510))))

(defn- exhaust [seed]
  ;; Model only the proposal contract. Even if a failed value would be
  ;; attractive again, the next ranking must exclude every tried value.
  (loop [values '[one ten twenty] tried []]
    (if (empty? values)
      tried
      (let [failures (mapv (fn [x] {:literals [['a x]]}) tried)
            report {:names '[a b c] :answers [] :nogoods failures}
            order (policy/rank-values [report] {} 'a values (+ seed (count tried)))]
        (assert (= (frequencies values) (frequencies order)))
        (recur (subvec order 1) (conj tried (first order)))))))

(deftest cold-reset-and-domain-coverage
  (let [seeds (range 4096)
        runs (mapv exhaust seeds)
        unrelated '{:names [x] :answers [[1]] :nogoods [{:literals [[x 2]]}]}]
    (is (every? #(= '#{one ten twenty} (set %)) runs))
    (is (= 6 (count (distinct runs))))
    (is (every? #(= (rank [] %) (rank [unrelated] %)) seeds))
    (is (every? #(= (rank [joint-failure] %) (rank [single-failure] %)) seeds))
    (is (= runs (mapv exhaust seeds)))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'bias.cold-test)]
    (assert (zero? (+ fail error)))))
