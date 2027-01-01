(ns bias.cold-test
  "Deterministic decision replays only. No timing or solver substitution."
  (:require [bias.policy :as policy]
            [clojure.test :refer [deftest is run-tests]]))

(defn- learn [history literals]
  (conj history {:nogoods [{:literals literals}]
                 :tree [{:status 'conflict :path literals}]}))

(defn- rank [history prefix choice values]
  (policy/rank-values history prefix choice values 0))

(deftest cold-and-remaining
  (is (policy/self-test))
  (is (= '[one ten] (rank [] {} 'a '[one ten])))
  ;; A failed value at the current choice is already consumed by DFS.
  (let [h (learn [] '[[a one] [b double]])]
    (is (= '[triple] (rank h {'a 'one} 'b '[triple])))
    (is (= '[minus-one minus-four] (rank h {} 'c '[minus-one minus-four])))
    (is (empty? (rank h {'a 'one} 'b [])))))

(deftest proof-vs-preference
  ;; (= b (* b c)) in the partial fixture. The learned pairs apply for
  ;; any a. For b=2 the finite relation already excludes c=2 and c=3.
  (let [h (reduce learn [] '[[[b 1] [c 2]] [[b 1] [c 3]]])]
    ;; c=2 and c=3 tie on penalty. Anchor c=3 wins that tie.
    (is (= [1 3 2] (rank h {'a 2 'b 1} 'c [1 2 3])))
    (is (= [3 1 2] (rank h {'a 2 'b 2} 'c [1 2 3])))
    (is (= [1] (rank h {'a 2 'b 2} 'c [1])))))

(def first-slice
  ;; All four failures encountered under a=1 in the alpha.3
  ;; multiple-constraints fixture. Its only answer is [2 1 1].
  (reduce learn [] '[[[a 1] [b 1] [c 1]] [[a 1] [b 1] [c 2]]
                     [[a 1] [b 2] [c 1]] [[a 1] [b 2] [c 2]]]))

(deftest misleading-joint-evidence
  ;; Both b values remain eligible at a=2. Retaining b=2 from the last
  ;; conflict puts the valid b=1 second even though no clause matches.
  (is (= [2 1] (rank first-slice {'a 2} 'b [1 2])))
  (is (= [2 1] (rank (learn first-slice '[[other foo]]) {'a 2} 'b [1 2])))
  (is (= [1] (rank first-slice {'a 2} 'b [1]))))

(deftest helpful-joint-evidence
  ;; x+y=5 with x,y in 1..3. After x=1 fails the last y=3
  ;; completes the next prefix x=2 immediately.
  (let [h (reduce learn [] '[[[x 1] [y 1]] [[x 1] [y 2]] [[x 1] [y 3]]])]
    (is (= [3 1 2] (rank h {'x 2} 'y [1 2 3])))
    (is (= [2 3] (rank h {} 'x [2 3])))))

(deftest seed-and-permutation
  (let [orders (frequencies
                (for [seed (range 4096)]
                  (policy/rank-values first-slice {'a 2} 'b [1 2] seed)))]
    (is (= {[2 1] 4096} orders))
    (prn :multiple-after-first-slice orders))
  ;; Exhausting a finite frame is possible because each proposal consumes
  ;; one distinct value. This says nothing about asynchronous fairness.
  (loop [h [] remaining [1 2 3] taken []]
    (if (seq remaining)
      (let [order (rank h {'a 2} 'b remaining)]
        (is (= (frequencies remaining) (frequencies order)))
        (recur (learn h [['a 2] ['b (first order)]]) (subvec order 1)
               (conj taken (first order))))
      (is (= #{1 2 3} (set taken))))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'bias.cold-test)]
    (assert (zero? (+ fail error)))))
