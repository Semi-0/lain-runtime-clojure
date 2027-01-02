(ns workers.generic-trial
  (:require [workers.trial :as t]
            [workers.domain-trial :as test]
            [workers.domains :as tables]
            [workers.generic :as g]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.ddb.facts :as facts]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.infra.network :as net]))

(defn with-mode [mode run]
  (case mode
    :ddb (run)
    :table (tables/experiment true nil run)
    :direct (g/experiment run)))

(defn bench [[label root _ expected] reverse?]
  (let [threads (long-array [(.getId (Thread/currentThread))])
        modes [:ddb :table :direct]]
    (doseq [i (range -2 9)
            mode (if (= reverse? (odd? i)) modes (reverse modes))]
      (with-mode mode
        (fn []
          (let [infer (fn []
                        (let [q (first (facts/questions root))]
                          (#'ddb/upstream (:program/net root) (:program/env root) (:choices q) (:relation q))))
                solve #(ddb/evaluate root (first (facts/questions root)) nil)
                ports (test/measure threads :infer label mode i infer)
                result (test/measure threads :solve label mode i solve)]
            (test/verify label expected (:report result))
            (assert (= (or ports {}) (:ports result)) [label mode])
            (when (= mode :direct)
              (assert (seq ports) label))))))))

(defn multi []
  (let [s (project/open-project {})]
    (try
      (loader/load-source! s "(load-lain \"lain:ddb\")")
      (mapv (fn [[label _ expected :as item]]
              (let [[root _] (t/prepare @s item)]
                (assert (nil? (:relation (first (facts/questions root)))))
                [label root nil expected]))
            [[:ordered "(domain a (range 1 4)) (domain b (range 1 4))
                        (require (< a b)) (define goal (= (+ a b) 7))" [[3 4]]]
             [:odd-cycle "(domain a (range 1 2)) (domain b (range 1 2)) (domain c (range 1 2))
                          (require (= (+ a b) 3)) (require (= (+ b c) 3))
                          (define goal (= (+ c a) 3))" []]])
      (finally (project/close! s)))))

(defn check-support [[label root _ expected]]
  (let [{:keys [relation choices]} (first (facts/questions root))
        graph (g/settle (:program/net root) (:program/env root) choices relation)
        keys-in-order (mapv :cell choices)
        surviving (fn [id] (keys (:by-support (net/network-cell-strongest graph id))))
        check-id (fn [id] (get (:definitions relation) id id))]
    (doseq [{:keys [left]} (:checks relation)
            :let [supports (set (surviving (check-id left)))]]
      (case label
        :odd-cycle (assert (= 2 (count supports)))
        :ordered (assert (some #(g/compatible? % (zipmap keys-in-order [3 4])) supports))
        (assert (= (set expected) (set (map #(mapv % keys-in-order) supports))) label)))
    (when (= label :sum)
      (doseq [id keys-in-order]
        (assert (= #{3 4} (set (map #(get % id) (surviving id)))))))))

(defn run [reverse?]
  (let [stages (test/live)
        cases (concat (test/fixtures) (take 5 stages) (multi))]
    (g/experiment test/live)
    (doseq [item cases]
      (g/experiment #(check-support item))
      (bench item reverse?))))
