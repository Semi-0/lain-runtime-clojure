(ns workers.domains
  "Research only. Replace the backward pass, leaving World verification intact."
  (:require [clojure.set :as sets]
            [propagators.infra.cells.cell :as cell]
            [propagators.infra.cells.merge :as cm]
            [propagators.infra.ids :as ids]
            [propagators.infra.message :as msg]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.infra.runner :as runner]
            [propagators.runtime.ddb.language :as ddb]))

;; Each projection is a necessary condition in this immutable question.
;; Keep the contributions inspectable, including conflicting empty domains.
(defrecord Possibilities [supports])
(defrecord Projection [source values])

(defn with-domains [f]
  (let [ordinary cm/cell-merge strongest cm/strongest-value]
    (with-redefs [cm/cell-merge
                  (fn [old incoming n]
                    (if (instance? Possibilities old)
                      (update-in old [:supports (:source incoming)]
                                 #(if % (sets/intersection % (:values incoming))
                                      (:values incoming)))
                      (ordinary old incoming n)))
                  cm/strongest-value
                  (fn [content n]
                    (if (instance? Possibilities content)
                      (reduce sets/intersection (vals (:supports content)))
                      (strongest content n)))]
      (f))))

(defn project [source rows]
  (fn [inputs _ n]
    (let [domains (mapv #(net/network-cell-strongest n %) inputs)
          live (filterv #(every? true? (map contains? domains %)) rows)]
      (keep-indexed
       (fn [i id]
         (let [values (into #{} (map #(nth % i)) live)]
           (when (not= values (domains i))
             (msg/message id (->Projection source values)))))
       inputs))))

(defn table [joint? layer]
  (let [rows (mapv (fn [{:keys [to inputs decision]}]
                     (into (assoc decision (first to) (second to)) inputs)) layer)
        ;; Never treat a missing decision as an excluded alternative.
        columns (vec (reduce sets/intersection (map (comp set keys) rows)))
        values (mapv #(mapv % columns) rows)]
    ;; Keep a joint support as one more column. Projecting each decision
    ;; independently loses pairs such as (3,4) and (4,3) for a sum of 7.
    (if (and joint? (every? #(< 1 (count (:decision %))) layer))
      (let [id (ids/new-node-id)]
        [(conj columns id) (mapv conj values (map :decision layer)) id])
      [columns values])))

(defn install [joint? layers]
  (let [tables (mapv (partial table joint?) layers)
        universes (reduce (fn [m [cols rows]]
                            (reduce-kv (fn [m i id]
                                         (update m id (fnil into #{}) (map #(nth % i) rows)))
                                       m cols)) {} tables)
        base (reduce-kv #(nb/install-cell %1 %2 (->Possibilities {:initial %3}) %3)
                        net/empty-net universes)]
    (let [[g tasks]
          (reduce-kv (fn [[n tasks] i [cols rows]]
                 (let [[pid g] ((prop/construct-propagator ::relation (project i rows) cols cols) n)]
                   [g (conj tasks pid)]))
               [base []] tables)]
      [g tasks (into [] (keep #(nth % 2 nil)) tables)])))

(defn settle [[base tasks] [id expected]]
  ;; Start from the unconditioned immutable graph for each TTMS revision.
  (let [observed (cm/cell-merge (net/network-cell-content base id)
                                (->Projection :target #{expected}) base)
        g (net/assoc-net-cell base id
            (cell/cell observed (cm/strongest-value observed base)))
        result (runner/run-network tasks g)]
    (assert (empty? (:failures result)))
    (runner/completed-network result)))

(defn ports [joint? plan choices {:keys [layers wanted]}]
  (when (and (seq layers) (every? seq layers) (= 1 (count wanted)))
    (let [[base _ joint :as graph] (or plan (install joint? layers))
          g (settle graph (first wanted))
          order (zipmap (map :cell choices) (range))
          unary (for [{:keys [cell values]} choices
                      :let [allowed (net/network-cell-strongest g cell)]
                      :when (set? allowed)
                      v values :when (not (contains? allowed v))]
                  {cell v})
          pairs (mapcat #(sets/difference (net/network-cell-strongest base %)
                                          (net/network-cell-strongest g %)) joint)]
      (group-by #(apply max-key order (keys (:literals %)))
                (for [d (distinct (concat unary pairs))]
                  {:literals d :reason 'unreachable})))))

(defn experiment [joint? plan f]
  ;; Isolated single-threaded harness. No changes to the runtime or kernel.
  (with-domains
    #(with-redefs-fn {#'ddb/upstream (fn [_ _ choices relation]
                                      (ports joint? plan choices relation))}
       f)))
