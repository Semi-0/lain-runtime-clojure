(ns workers.domain-trial
  (:require [workers.trial :as t]
            [workers.domains :as d]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.ddb.facts :as facts]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.compiler.lowering.application :as app]
            [propagators.infra.network :as net]))

(def revisions
  [[:initial (slurp "dev/workers/revisions.lain") 4 '[[increment]]]
   [:two "(ttms:send target 1 6)" 6 '[[double] [also-double]]]
   [:missing "(ttms:send target 2 12)" 12 []]
   [:added "(define transform ((hypo-net 'quad) [x] (* x 4)))" 12 '[[quad]]]
   [:restored "(ttms:send target 3 4)" 4 '[[increment]]]
   [:stale "(ttms:send target 1 6)" 4 '[[increment]]]])

(defn verify [label answers report]
  (assert (= [(if (seq answers) 'completed 'unsatisfiable) answers]
             [(:status report) (:answers report)])
          [label answers (select-keys report [:status :answers])]))

(defn live []
  (let [s (project/open-project {})]
    (try
      (mapv (fn [[label source target expected]]
              (let [r (project/submit-source! s {:source source :client-id "live"})
                    query (first (facts/questions @s))
                    report (-> @s :ddb/queries vals first :report)]
                (assert (and (nil? (:error r)) (empty? (:runtime/errors @s))) label)
                (assert (= target (get-in query [:checks 0 :expected])) label)
                (verify label expected report)
                [label @s query expected]))
            revisions)
      (finally (project/close! s)))))

(defn fixtures []
  (let [s (project/open-project {})]
    (try
      (loader/load-source! s "(load-lain \"lain:ddb\")")
      (mapv (fn [[label _ expected :as fixture]]
              (let [[root _] (t/prepare @s fixture)]
                [label root (first (facts/questions root)) expected]))
            (conj t/fixtures
                  [:sum "(domain a (range 1 4)) (domain b (range 1 4))
                         (define goal (= (+ a b) 7))" [[3 4] [4 3]]]
                  [:shared "(define goal (= (+ (f 2) (f 3)) 8))
                            (define f ((hypo-net 'inc1) [x] (+ x 1)))
                            (define f ((hypo-net 'twice) [x] (* x 2)))" []]))
      (finally (project/close! s)))))

(defn measure [ids phase label mode i f]
  (let [before (t/counters ids)
        result (f)
        [cpu bytes wall] (mapv - (t/counters ids) before)]
    (when (pos? i)
      (println (name label) (name phase) (name mode) i wall cpu bytes
               (get-in result [:report :tells] 0)))
    result))

(defn bench [[label root q expected] reverse?]
  (let [ids (long-array [(.getId (Thread/currentThread))])
        topology #(vec (app/application-topologies (:program/net root)))
        before (topology)
        {:keys [layers] :as relation} (:relation q)
        plan (d/install true layers)
        order [:ddb :unary :joint :reuse]]
    (assert (and (seq before) (seq layers) (every? seq layers)) label)
    (doseq [i (range -2 9)
            mode (if (= reverse? (odd? i)) order (reverse order))]
      (let [run (fn []
                  (let [ports (measure ids :infer label mode i
                                       #(#'ddb/upstream (:program/net root) (:program/env root)
                                          (:choices q) relation))
                        result (measure ids :solve label mode i #(ddb/evaluate root q nil))]
                    (verify label expected (:report result))
                    (assert (= ports (:ports result)) label)))]
        (if (= :ddb mode) (run) (d/experiment (not= mode :unary) (when (= :reuse mode) plan) run))))
    (assert (= before (topology)))))

(defn run [reverse?]
  (let [stages (live)]
    (d/experiment false nil live)
    (d/experiment true nil live)
    ;; Replay out of order against ONE graph and inspect both its base and forks.
    (let [qs (mapv #(get-in % [2 :relation]) (take 3 stages))
          layers (:layers (first qs))
          plan (d/install true layers)
          id (ffirst (:wanted (first qs)))
          read-goal #(net/network-cell-strongest % id)]
      (assert (every? #(= layers (:layers %)) qs))
      (d/with-domains
        #(let [snap (fn [i] (d/settle plan (first (:wanted (qs i)))))
               graphs (mapv snap [0 1 2 0])]
           (assert (= [#{4} #{6} #{} #{4}] (mapv read-goal graphs)))
           (assert (= #{4 6} (read-goal (first plan)))))))
    (doseq [item (concat (fixtures) (take 5 stages))]
      (bench item reverse?))))
