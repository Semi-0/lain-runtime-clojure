(ns workers.generic
  "Builder-free experiment for strict finite applications. No per-question rules."
  (:require [propagators.compiler.compiler.declarations :as decl]
            [propagators.compiler.language.ast :as ast]
            [propagators.compiler.lowering.application :as app]
            [propagators.compiler.model.closure-value :as closure]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.model.env.index :as index]
            [propagators.infra.cells.merge :as cm]
            [propagators.infra.cells.value :as value]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.infra.runner :as runner]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.ddb.relations :as relations]))

(defn check [ok]
  (when-not ok (throw (ex-info "Defer to World search" {::opaque true}))))

;; A key is the complete support of this result, including closure choices.
;; Distinct supports can give the same value. An empty map means impossible.
(defrecord Possible [by-support])
(defrecord Domain [current rejected])
(defrecord Restrict [accept])

(defn compatible? [a b]
  (every? (fn [[k v]] (= v (get b k v))) a))

(def ^:dynamic *pair-budget* 4096)

(defmulti lift (fn [_ x y] [(class x) (class y)]))
(defmethod lift :default [f x y] (f x y))
(defmethod lift [Possible Possible] [f x y]
  (let [a (:by-support x) b (:by-support y)]
    (check (<= (* (count a) (count b)) *pair-budget*))
    (->Possible
     (into {} (for [[s v] a [t w] b :when (compatible? s t)]
                [(merge s t) (lift f v w)])))))

(defn narrow [old incoming]
  (let [prior (:current old)]
    (if (nil? prior)
      (do (check (instance? Possible incoming)) (assoc old :current incoming))
      (let [keep? (if (instance? Possible incoming)
                    (fn [s _] (contains? (:by-support incoming) s))
                    (:accept incoming))
            live (into {} (filter (fn [[s x]] (keep? s x))) (:by-support prior))]
        (if (= (count live) (count (:by-support prior))) old
            (->Domain (->Possible live)
                      (into (:rejected old) (remove #(contains? live %))
                            (keys (:by-support prior)))))))))

(defn handlers [run]
  (let [ordinary cm/cell-merge strongest cm/strongest-value]
    (with-redefs [cm/cell-merge (fn [old incoming n]
                                  (if (instance? Domain old) (narrow old incoming)
                                      (ordinary old incoming n)))
                  cm/strongest-value (fn [content n]
                                       (if (instance? Domain content)
                                         (or (:current content) value/nothing)
                                         (strongest content n)))]
      (run))))

;; The reverse direction projects the surviving explanations onto each
;; operand. This works even for non-injective operations such as multiplication.
(defn feedback [out]
  (let [supports (keys (:by-support out))]
    (->Restrict (fn [s _] (some #(compatible? s %) supports)))))

(defn connect [name f a b out]
  [((prop/concrete-primitive-propagator name (partial lift f)) a b out)
   ((prop/concrete-primitive-propagator ::feedback feedback) out a)
   ((prop/concrete-primitive-propagator ::feedback feedback) out b)])

;; The compiler's pure scalar basis. Refuse shadowed operators and arbitrary
;; host extensions. The callable family is an ordinary supported input too.
(def basis {'+ + '- - '* * '< < '<= <= '> > '>= >= '= =})

(defn primitive [n root sym id]
  (check (and (basis sym) id (= id (index/local-binding-id n root sym))))
  (basis sym))

(defn implementation [n root {[_ label id] :args}]
  (let [f (net/network-cell-strongest n id)
        info (app/callable-declaration f)
        params (closure/closure-inputs info)
        expr (decl/closure-semantic-body info)]
    (check (and (= 1 (count params)) (= :apply (ast/type expr))))
    (let [[x k :as args] (ast/args expr)
          sym (ast/name (ast/operator expr))]
      (check (and (= 2 (count args)) (= :symbol (ast/type x))
                  (= (first params) (ast/name x)) (not= sym (first params))
                  (= :literal (ast/type k)) (integer? (ast/value k))))
      (let [op (primitive n root sym (env/resolve-binding-id n (:compiler-2/captured-environment f) sym))]
        [(net/network-cell-strongest n label) #(lift op % (ast/value k))]))))

(defn seed [n id m]
  (let [p (when m (->Possible m))]
    (nb/install-cell n id (->Domain p #{}) (or p value/nothing))))

(defn wire [n frame choices {:keys [calls definitions checks]}]
  (let [root (loop [f frame]
               (if-let [p (:parent-id (index/frame-info n f))] (recur p) f))
        producers (group-by :out (remove #(#{'-> '<->} (:op %)) calls))
        families (group-by (comp first :args) (filter #(= 'hypo-net (:op %)) calls))
        inputs (into {} (map (juxt :target identity)) choices)]
    ;; Follow the compiler's application IDs. No candidate products or
    ;; transition facts are generated here. One wire per reachable call.
    (letfn [(visit [{:keys [nodes] :as g} id path]
              (check (and (< (count path) 32) (not (path id))))
              (let [path (conj path id)
                    {:keys [cell values]} (inputs id)
                    [{:keys [op operator args]} & more] (producers id)]
                (cond
                  (nodes id) g
                  (definitions id)
                  (let [src (definitions id) g (visit g src path)]
                    (assoc-in g [:nodes id] (get-in g [:nodes src])))
                  cell
                  (let [fs (when (families id) (into {} (map #(implementation n root %) (families id))))]
                    (check (or (nil? fs) (every? fs values)))
                    (assoc-in g [:nodes id]
                              {:id cell :seed (into {} (map (fn [v] [{cell v} (if fs (fs v) v)]) values))}))
                  op
                  (let [family (families operator)
                        _ (check (and (not more) (= (if family 1 2) (count args))))
                        f (if family (fn [impl x] (impl x)) (primitive n root op operator))
                        operands (if family [operator (first args)] args)
                        g (reduce #(visit %1 %2 path) g operands)
                        [a b] (mapv #(get-in g [:nodes % :id]) operands)]
                    (-> g (assoc-in [:nodes id] {:id id})
                        (update :installers into (connect op f a b id))))
                  :else
                  (let [x (net/network-cell-strongest n id)]
                    (check (or (integer? x) (boolean? x)))
                    (assoc-in g [:nodes id] {:id id :seed {{} x}})))))]
      (let [{:keys [nodes installers]}
            (reduce #(visit %1 (:left %2) #{}) {:nodes {} :installers []} checks)
            base (reduce (fn [g {id :id m :seed}] (seed g id m))
                         net/empty-net (distinct (vals nodes)))
            observe (fn [{:keys [left expected]}]
                      (check (or (integer? expected) (boolean? expected)))
                      (let [id (:id (nodes left))]
                        ((prop/concrete-primitive-propagator ::requirement
                           (fn [_] (->Restrict (fn [_ v] (= v expected))))) id id)))]
        (reduce (fn [[g tasks] install]
                  (let [[pid next-g] (install g)] [next-g (conj tasks pid)]))
                [base []]
                (concat installers (map observe checks)))))))

(defn settle [n frame choices graph]
  (let [[base tasks] (wire n frame choices graph)
        result (runner/run-network tasks base)]
    (when-let [error (:error result)] (throw error))
    (runner/completed-network result)))

(defn infer [n frame choices graph]
  (when graph
    (try
      (let [g (settle n frame choices graph)
            order (zipmap (map :cell choices) (range))
            rejected (into #{} (mapcat #(:rejected (net/network-cell-content g %)))
                           (concat (map :cell choices) (map :out (:calls graph))))]
        (group-by #(apply max-key order (keys (:literals %)))
                  (for [m rejected :when (seq m)] {:literals m :reason 'unreachable})))
      (catch clojure.lang.ExceptionInfo e
        (when-not (::opaque (ex-data e)) (throw e))))))

(defn describe [_ _ calls definitions _ checks]
  (when (seq checks)
    {:relation {:calls calls :definitions definitions :checks checks}}))

(defn experiment [run]
  (handlers #(with-redefs-fn {#'relations/describe describe #'ddb/upstream infer} run)))
