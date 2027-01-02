(ns workers.stale-test
  (:require [clojure.set :as sets]
            [clojure.test :refer [deftest is]]
            [workers.generic :as g]))

;; Two distinct proofs can have the same scalar result.
(def universe (into {} (for [x [1 2] y [1 2]] [{:x x :y y} (+ x y)])))
(def supports (vec (keys universe)))
(def subsets (for [mask (range 16)]
               (set (keep-indexed (fn [i s] (when (bit-test mask i) s)) supports))))

(deftest stale-restrictions-preserve-support-and-rejections
  (let [initial (g/->Domain (g/->Possible universe) #{})]
    (doseq [a subsets b subsets
            left [(g/->Possible (select-keys universe a))
                  (g/->Restrict (fn [s _] (contains? a s)))]
            right [(g/->Possible (select-keys universe b))
                   (g/->Restrict (fn [s _] (contains? b s)))]]
      (let [live (sets/intersection a b)
            expected (g/->Domain (g/->Possible (select-keys universe live))
                                 (sets/difference (set supports) live))]
        (is (= expected (reduce g/narrow initial [left right left])
                        (reduce g/narrow initial [right left right])))))))
