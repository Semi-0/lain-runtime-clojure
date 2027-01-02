(ns propagators.runtime.ttms-test
  (:require [clojure.test :refer [deftest is]]
            [propagators.compiler.model.env :as env]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.network :as net]
            [propagators.runtime.project :as project]))

(defn- submit [s text]
  (let [r (project/submit-source! s {:source text :client-id "test"})]
    (is (nil? (:error r)) (:error r))))

(defn- sample [s sym]
  (let [n (:program/net @s)
        id (env/resolve-binding-id n (:program/env @s) sym)
        facts (event/active-facts (net/network-cell-content n id))]
    (is (= 1 (count facts)))
    (event/event-value (first facts))))

(defn- series [source inputs names]
  (let [printed (atom [])
        s (project/open-project {:console-writer #(swap! printed conj %)})
        read-values #(mapv (partial sample s) names)]
    (try
      (submit s (str "(load-lain \"lain:ttms\") " source))
      [(into [(read-values)]
             (for [[name rev value] inputs]
               (do (submit s (str "(ttms:send " name " " rev " " value ")"))
                   (read-values))))
       @printed]
      (finally (project/close! s)))))

(deftest step-networks-are-values-and-delivery-follows-event-evidence
  (let [[states output]
        (series "(define incoming (console:in))
                 (define advance (network [x] (+ x 1)))
                 (define twice (network [x] (* x 2)))
                 (define counter (ttms:init 1 0))
                 (ttms:scan incoming ttms:apply-step counter)
                 (console:out counter)"
                '[[incoming 1 advance] [incoming 2 twice] [incoming 2 twice]
                  [incoming 3 advance] [incoming 1 advance] [incoming 4 advance]]
                '[counter])]
    (is (= [[1] [2] [4] [4] [5] [5] [6]] states))
    (is (= [1 2 4 5 6] (mapv :value output)))
    (is (= [0 1 2 3 4] (mapv :timestamp output)))
    (is (= #{'counter} (set (map :source output))))))

(deftest an-event-derived-from-an-input-can-drive-a-reducer
  (let [[states]
        (series "(define reading (let-cell [port] port))
                 (define counter (ttms:init 1 7))
                 (define accumulate (network [previous delta] (+ previous delta)))
                 (ttms:scan (* reading 2) accumulate counter)
                 (define doubled (* counter 2))"
                '[[reading 1 3] [reading 2 3] [reading 2 3] [reading 1 3] [reading 3 -2]]
                '[counter doubled])]
    (is (= [[1 2] [7 14] [13 26] [13 26] [13 26] [9 18]] states))))

(deftest the-selected-branch-follows-both-inputs
  (let [[states output]
        (series "(define a (ttms:init 2 1))
                 (define b (ttms:init 5 1))
                 (define largest (if (< a b) b a))
                 (define band (cond [(< a b) 10 (= a b) 15 else 20]))
                 (console:out largest)"
                '[[a 2 8] [b 2 8] [b 3 9] [b 4 7] [a 3 3]]
                '[largest band])]
    (is (= [[5 10] [8 20] [8 15] [9 10] [8 20] [7 10]] states))
    (is (= '#{[a 3] [b 4]} (:event-dependencies (last output))))))

(deftest console-inputs-are-independent-and-wait-for-delivery
  (let [printed (atom [])
        s (project/open-project {:console-writer #(swap! printed conj %)})]
    (try
      (submit s "(define a (console:in)) (define b (console:in))
                 (console:out (* a 3)) (console:out b)")
      (is (empty? @printed))
      (submit s "(load-lain \"lain:ttms\")")
      (submit s "(ttms:send a 1 4)")
      (submit s "(ttms:send b 1 5)")
      (submit s "(ttms:send a 2 7)")
      (is (= [12 5 21] (mapv :value @printed)))
      (is (= [7 5] (mapv #(sample s %) '[a b])))
      (finally (project/close! s)))))

(deftest ports-follow-the-host-and-preserve-ttms-evidence
  (let [terminal (atom [])
        inline (atom [])
        s (project/open-project {:console-writer #(swap! terminal conj %)
                                 :port-writer #(swap! inline conj %)})]
    (try
      (submit s "(load-lain \"lain:ttms\") (define reading (port:in))
                 (|> reading port:out) (console:out 5)")
      (is (empty? @inline))
      (submit s "(ttms:send reading 1 7)")
      (submit s "(ttms:send reading 2 9)")
      (is (= [5] (mapv :value @terminal)))
      (is (= [[7 1 'reading] [9 2 'reading]]
             (mapv (juxt :value :timestamp :source) @inline)))
      (finally (project/close! s))))
  (let [[_ printed] (series "(port:out 42)" [] [])]
    (is (= [42] (mapv :value printed)))))
