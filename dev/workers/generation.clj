(ns workers.generation
  (:require [propagators.compiler.model.env :as env]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.network :as net]
            [propagators.infra.ids :as ids]
            [propagators.runtime.project :as project]
            [workers.domains :as d]))

(defn submit [s text]
  (let [r (project/submit-source! s {:source text :client-id "generation"})]
    (assert (and (nil? (:error r)) (empty? (:runtime/errors @s))) [text (:error r)])
    (-> @s :ddb/queries vals first :report (select-keys [:status :answers :premises]))))

(defn factor [s]
  (let [n (:program/net @s)
        id (env/resolve-binding-id n (:program/env @s) 'factor)
        facts (event/active-facts (net/network-cell-content n id))]
    (assert (= 1 (count facts)))
    (let [k (event/event-value (first facts))]
      (assert (pos-int? k))
      k)))

(defn propose [s]
  (let [k (factor s)]
    (let [report (submit s (format "(define transform ((hypo-net 'times-%d) [x] (* x %d)))" k k))]
      (assert (some? (-> @s :ddb/queries vals first :query :relation)))
      report)))

(defn generate [s revision report fuel]
  (loop [i revision r report left fuel trace []]
    (if (or (seq (:answers r)) (zero? left) (not= 'pending (:status r)))
      [i r trace]
      (do (submit s (format "(ttms:send demand %d 1)" i))
          (let [next-r (propose s)]
            (recur (inc i) next-r (dec left) (conj trace [(factor s) next-r])))))))

(defn live []
  (let [s (project/open-project {})]
    (try
      (submit s (slurp "dev/workers/propose.lain"))
      (let [initial (propose s)
            [next-id waiting history] (generate s 1 initial 2)
            [i found more] (generate s next-id waiting 5)
            previous (submit s "(ttms:send target 1 9)")
            absent (submit s "(ttms:send target 2 15)")
            closed (submit s "(ddb:close goal)")
            _ (submit s (format "(ttms:send demand %d 1)" i))
            expanded (propose s)
            pending '{:status pending :answers []}
            witness (fn [label]
                      {:status 'completed :answers [[label]] :premises [['transform label 1]]})]
        (assert (= initial pending waiting absent))
        (assert (= [[2 pending] [3 pending]] history))
        (assert (= [[4 (witness 'times-4)]] more))
        (assert (= found (witness 'times-4)))
        (assert (= previous (witness 'times-3)))
        (assert (= closed '{:status unsatisfiable :answers []}))
        (assert (= expanded (witness 'times-5)))
        [initial history more previous absent closed expanded])
      (finally (project/close! s)))))

(defn cycle-check []
  (let [[u v w goal] (repeatedly 4 ids/new-node-id)
        edge (fn [x y]
               (mapv (fn [[a b]]
                       {:inputs [[x a] [y b]] :to [goal true] :decision {x a y b}})
                     [[1 2] [2 1]]))
        layers [(edge u v) (edge v w) (edge w u)]
        [base _ pairs :as plan] (d/install true layers)
        g (d/with-domains #(d/settle plan [goal true]))
        read-at (fn [n] (mapv #(net/network-cell-strongest n %) (into [u v w] pairs)))
        s (project/open-project {})]
    (try
      (let [sizes (mapv count (read-at g))
            report (submit s (slurp "dev/workers/odd_cycle.lain"))]
        (assert (= (read-at base) (read-at g)))
        (assert (= sizes [2 2 2 2 2 2]))
        (assert (= report '{:status unsatisfiable :answers []}))
        (prn :odd-cycle sizes report))
      (finally (project/close! s)))))

(defn -main [& _]
  (let [control (live) joint (d/experiment true nil live)]
    (assert (= control joint))
    (prn :both control))
  (cycle-check))
