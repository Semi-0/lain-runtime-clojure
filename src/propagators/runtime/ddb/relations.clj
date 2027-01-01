(ns propagators.runtime.ddb.relations
  "Bounded transition facts for strict, pure applications. A fact is an
  overestimate of reachable outputs, never a successful solver answer."
  (:require [propagators.compiler.compiler.declarations :as declarations]
            [propagators.compiler.language.ast :as ast]
            [propagators.compiler.lowering.application :as app]
            [propagators.compiler.model.closure-value :as closure]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.model.env.index :as index]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.cells.value :as value]
            [propagators.infra.ids :as ids]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]))

(defn- check [ok]
  (when-not ok (throw (ex-info "Use ordinary world propagation" {::opaque true}))))

(defn- scalar? [v]
  (or (boolean? v) (and (integer? v) (<= -1000000 v 1000000))))

(defn- root-frame [network frame]
  (if-let [parent (:parent-id (index/frame-info network frame))]
    (recur network parent)
    frame))

(defn- primitive? [n root op id]
  (and id (#{'+ '- '* '< '<= '> '>= '=} op)
       (= id (index/local-binding-id n root op))))

(defn- binary-relation [n root op id]
  (check (primitive? n root op id))
  ;; Sample the very same primitive activation the compiler installed. Never
  ;; substitute a host expression for the operator or call an extension.
  (let [activate (operator/operator-activate (net/network-cell-strongest n id))
        [a b out] (repeatedly 3 ids/new-node-id)
        base (nb/install-cells [a b out])]
    (fn [x y]
      (check (and (scalar? x) (scalar? y)
                  (or (= '= op) (and (integer? x) (integer? y)))))
      (let [g (-> base (nb/seed-cell a x) (nb/seed-cell b y))
            result (:value (first (activate g nil [a b] out)))]
        (check (scalar? result))
        result))))

(defn- transition [n root {[_ label implementation] :args}]
  (let [callable (net/network-cell-strongest n implementation)
        info (app/callable-declaration callable)
        inputs (closure/closure-inputs info)
        expr (declarations/closure-semantic-body info)]
    (check (and (= 1 (count inputs)) (= :apply (ast/type expr))))
    (let [[x k :as args] (ast/args expr)
          op (ast/name (ast/operator expr))]
      (check (and (= 2 (count args)) (= :symbol (ast/type x))
                  (= (first inputs) (ast/name x)) (not= op (first inputs))
                  (= :literal (ast/type k)) (integer? (ast/value k))))
      (let [id (env/resolve-binding-id n (:compiler-2/captured-environment callable) op)
            f (binary-relation n root op id)]
        [(net/network-cell-strongest n label) #(f % (ast/value k))]))))

(defn- layer [id rows previous]
  (let [rows (vec rows)]
    {:id id :outputs (vec (distinct (map (juxt (comp second :to) :keep) rows)))
     :layers (conj previous (mapv #(dissoc % :keep) rows))}))

(defn- compatible? [u v]
  (every? (fn [[key x]] (or (not (contains? v key)) (= x (v key)))) u))

(defn- finite-relation
  "Describe one acyclic finite question. Keep at most a pair of decisions
  per row. Dropping correlations can leave extra work for World search."
  [n frame calls definitions choices checks]
  (try
    (let [[{:keys [left expected]}] checks
          root (root-frame n frame)
          domains (into {} (map (juxt :target identity)) choices)
          hypotheses (group-by (comp first :args) (filter #(= 'hypo-net (:op %)) calls))
          producers (group-by :out (remove #(#{'-> '<->} (:op %)) calls))
          budget (volatile! 4096)
          reserve! #(check (not (neg? (vswap! budget - %))))]
      (check (and (= 1 (count checks)) (scalar? expected)))
      (letfn [(visit [id path]
                (check (and (< (count path) 16) (not (path id))))
                (let [path (conj path id)
                      {:keys [cell values]} (domains id)
                      [{:keys [op operator args]} & more] (producers id)]
                  (cond
                    (definitions id) (visit (definitions id) path)
                    cell
                    (do (check (and (not (hypotheses id)) (every? scalar? values)))
                        (reserve! (count values))
                        (layer id (for [x values]
                                    {:to [id x] :inputs [] :decision {cell x} :keep {cell x}}) []))
                    op
                    (let [[l r] args]
                      (check (and (not more) (seq args)))
                      (let [a (visit l path)
                            l (:id a)]
                        (if-let [family (hypotheses operator)]
                          (let [key (:cell (domains operator))
                                ts (mapv #(transition n root %) family)]
                            (check (and key (= 1 (count args))))
                            (reserve! (* (count ts) (count (:outputs a))))
                            (layer id (for [[x u] (:outputs a) [label f] ts
                                            :let [decision {key label}]
                                            :when (compatible? u decision)]
                                        {:to [id (f x)] :inputs [[l x]]
                                         :decision (merge u decision) :keep decision})
                                   (:layers a)))
                          (let [f (binary-relation n root op operator)
                                _ (check (= 2 (count args)))
                                b (if (= (first args) r) a (visit r path))
                                r (:id b)
                                same? (= l r)]
                            (reserve! (* (count (:outputs a)) (count (:outputs b))))
                            (layer id (for [[x u] (:outputs a) [y v] (:outputs b)
                                            :when (and (or (not same?) (= x y)) (compatible? u v))
                                            :let [d (merge u v)]]
                                        {:to [id (f x y)] :inputs [[l x] [r y]]
                                         :decision d :keep (if (< 1 (count d)) {} d)})
                                   (if same? (:layers a) (into (:layers a) (:layers b))))))))
                    :else
                    (let [v (net/network-cell-strongest n id)]
                      (check (scalar? v))
                      {:id id :outputs [[v {}]] :layers []}))))]
        (let [projection (visit left #{})]
          (when (seq (:layers projection))
            {:wanted [[(:id projection) expected]]
             :layers (vec (rseq (:layers projection)))}))))
    (catch clojure.lang.ExceptionInfo e
      (when-not (::opaque (ex-data e)) (throw e)))))

(defn- closed-body? [n allowed? {[_ _ id] :args}]
  (let [f (net/network-cell-strongest n id)
        scope (app/captured-environment-key f)
        info (app/callable-declaration f)
        parameters (set (closure/closure-inputs info))]
    (letfn [(pure? [expr]
              (case (ast/type expr)
                :symbol (parameters (ast/name expr))
                :literal (scalar? (ast/value expr))
                :apply (let [op (ast/name (ast/operator expr))]
                         (and op (not (parameters op))
                              (allowed? op (index/lexical-binding-id n op scope))
                              (every? pure? (ast/args expr))))
                false))]
      (and scope (app/declaration-id-key f)
           (pure? (declarations/closure-semantic-body info))))))

(defn- closed-calls
  "Certify stable inputs for a closed composition of value operations.
  Follow compiled producers once. Never evaluate a hypothesis here."
  [n frame calls definitions choices checks]
  (let [root (root-frame n frame)
        families (into {} (map (juxt :name :target)) choices)
        hypotheses (filter #(= 'hypo-net (:op %)) calls)
        content #(net/network-cell-content n %)
        allowed? (fn [op id] (and id (or (= id (families op)) (primitive? n root op id))))]
    (when (and (seq hypotheses) (= 1 (count checks)) (not (:right (first checks)))
               (= (count families) (count choices))
               (= (set (vals families)) (set (map (comp first :args) hypotheses)))
               (every? #(value/nothing? (content %)) (vals families))
               (every? #(closed-body? n allowed? %) hypotheses))
      (let [producers (group-by :out calls)]
        (loop [todo [(:left (first checks))] seen #{} inputs {}]
          (if-let [id (peek todo)]
            (let [todo (pop todo)
                  v (content id)
                  [{:keys [op operator args]} & more] (producers id)]
              (cond
                (seen id) (recur todo seen inputs)
                (definitions id) (when (value/nothing? v)
                                   (recur (conj todo (definitions id)) (conj seen id) inputs))
                op (when (and (not more) (allowed? op operator) (value/nothing? v))
                     (recur (into todo args) (conj seen id) inputs))
                (scalar? v) (recur todo (conj seen id) (assoc inputs id v))))
            inputs))))))

(defn describe [n frame calls definitions choices checks]
  (if-let [relation (finite-relation n frame calls definitions choices checks)]
    {:relation relation}
    (when-let [stable (closed-calls n frame calls definitions choices checks)]
      {:stable stable})))
