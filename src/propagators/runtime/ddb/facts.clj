(ns propagators.runtime.ddb.facts
  "Read declared alternatives and fixed observations from the compiled network.
  Source text is never evaluated by a second compiler."
  (:require [propagators.compiler.compiler.basis :as basis]
            [propagators.compiler.lowering.application :as app]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.operators.tms :as tms]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.tms.core :as support]
            [propagators.infra.network :as net]
            [propagators.runtime.ddb.relations :as relations]
            [propagators.runtime.situation :as situation]
            [propagators.runtime.session.continuation :as continuation]))

(defn base [network cell]
  (support/distributed-base-value (net/network-cell-strongest network cell)))

(defn- domain-values [n source]
  (loop [id source values [] seen #{}]
    (let [v (base n id)]
      (cond
        (= v basis/list-empty-marker) values
        (vector? v) v
        (value/nothing? v) nil
        (seen id) (throw (ex-info "A finite domain cannot be cyclic" {}))
        :else
        (let [head (obj/existing-slot-cell-id n :car id)
              tail (obj/existing-slot-cell-id n :cdr id)]
          (when-not (and head tail)
            (throw (ex-info "A domain needs a Lain list, a vector or an inclusive range" {})))
          (let [x (base n head)]
            (when-not (value/unusable? x)
              (recur tail (conj values x) (conj seen id)))))))))

(defn- applications [n results]
  (let [by-id (into {} (map (juxt :application-id identity)) (app/application-topologies n))
        names (env/binding-names n)]
    (into []
          (comp (mapcat #(get-in % [:compiled :applications]))
                (keep by-id)
                (map (fn [{:keys [operator-id argument-ids result-id]}]
                       {:op (names operator-id) :operator operator-id :args argument-ids :out result-id})))
          results)))

(defn- choices [n names calls order]
  (let [domains (filter #(#{'domain 'hypo-net} (:op %)) calls)
        groups (group-by (comp first :args) domains)
        strategies (into {} (for [{:keys [op args]} calls :when (= 'choose op)]
                              [(first args) (second args)]))
        targets (distinct (concat order (map (comp first :args) domains) (keys strategies)))]
    (mapv
     (fn [target]
       (let [declarations (groups target)
             signatures (set (for [{:keys [op args]} declarations]
                               (if (= op 'domain) :scalar
                                   (count (:compiler-2/input-description (base n (last args)))))))
             values (into [] (mapcat (fn [{:keys [op args]}]
                                       (if (= op 'domain)
                                         (domain-values n (second args))
                                         [(base n (second args))]))) declarations)
             ordered (if-let [strategy (strategies target)]
                       (continuation/call n (base n strategy) values)
                       values)]
         (when (< 1 (count signatures))
           (throw (ex-info "Alternatives need the same arity" {:family (names target)})))
         (when-not (= (count values) (count (distinct values)))
           (throw (ex-info "Duplicate choice in a family" {:family (names target)})))
         (when-not (and (vector? ordered) (= (frequencies values) (frequencies ordered)))
           (throw (ex-info "A choice strategy must reorder the full domain" {:family (names target)})))
         {:target target :name (names target) :cell (tms/choice-id target)
          :values ordered}))
     targets)))

(defn- temporal? [v]
  (and (net/network? v) (event/event-protocol-value? v)))

(defn- reading [v]
  ;; A premise can carry the event history instead of its projection. The
  ;; event merge checks agreement, absence and conflict before we read it.
  (if (temporal? v)
    (let [p (if (event/event-projection? v) v (event/strongest-value v))]
      (if (value/unusable? p) p (event/event-value (first (event/projection-facts p)))))
    v))

(defn- wire [n definitions [left right]]
  ;; A supported value can supersede an unsupported literal during merge.
  ;; The initial observation is part of the question and must remain fixed.
  (let [a (reading (base n left)) b (reading (base n right))]
    {:left (get definitions left left) :right (get definitions right right)
     :expected (cond (not (value/unusable? a)) a (not (value/unusable? b)) b)}))

(defn questions [{:keys [program/net program/env program/results external-sources]}]
  (let [ordered (mapv #(get results [(:client-id %) (:index %)]) external-sources)
        names (env/binding-names net)
        definitions (into {} (keep (fn [{:keys [result]}]
                                     (when (= :binding (:declaration/kind result))
                                       [(:binding/target result) (:binding/source result)])))
                          ordered)
        calls (applications net ordered)
        by-op (group-by :op calls)
        order (mapcat :args (by-op 'ddb:open))
        hypotheses (by-op 'hypo-net)
        alternatives (set (map :out hypotheses))
        context (into [] (keep-indexed (fn [i entry]
                                         (when-not (alternatives (get-in entry [:compiled :cell]))
                                           (nth external-sources i)))) ordered)
        ;; IDs are positional. Recompiling a different body at the same
        ;; address must not inherit the previous implementation's proofs.
        bindings (mapv (fn [{[target label id] :args}]
                         [target (base net label) (net/network-cell-strongest net id)])
                       hypotheses)
        choices (choices net names calls order)
        wires (mapv :args (by-op '<->))
        checks (into (mapv #(wire net definitions %) wires)
                     (map (fn [{[cell] :args}] {:left cell :expected true}))
                     (by-op 'require))
        closed (set (mapcat :args (by-op 'ddb:close)))
        queries (filter #(#{'ddb:solve 'ddb:solve-all} (:op %)) calls)
        local (or (first (by-op 'choose)) (first (by-op 'require)))]
    (when (every? (comp seq :values) choices)
      (for [{:keys [op args out]} (if (seq queries) queries (when (and local (seq checks)) [local]))
            :let [[goal limit] (when (#{'ddb:solve 'ddb:solve-all} op) args)
                  observed? (some #(some #{goal} %) wires)
                  budget (when limit (base net limit))
                  predicates (cond-> checks
                               (and goal (not observed?))
                               (conj {:left goal :expected true}))]]
        (do
          (when (and limit (not (and (integer? budget) (pos? budget))))
            (throw (ex-info "A branch limit must be a positive integer" {})))
          (merge {:out out :goal goal :choices choices :limit budget :context context
                  :bindings bindings
                  :all? (or (some? budget) (= op 'ddb:solve-all))
                  :closed? (boolean (closed goal)) :checks predicates}
                 (when-not limit
                   (relations/describe net env calls definitions choices predicates))))))))

(defn- observation [s {:keys [left right expected]}]
  (let [cells (cond-> [left] right (conj right))
        rows (mapv #(situation/observe s %) cells)
        readings (mapv (comp reading :value) rows)
        seen (filterv (complement value/unusable?) readings)
        conflict? (some value/contradiction? readings)]
    (cond-> {:pending? (some value/nothing? readings)
             :failed? (or conflict?
                          (< 1 (count (distinct (cond-> seen (some? expected) (conj expected))))))
             :expected expected :observed seen :rows rows}
      conflict? (assoc :reason 'contradiction))))

(defn- temporal-evidence [{v :value}]
  (cond
    (value/contradiction? v) (filter :timestamp (value/contradiction-provenance v))
    (temporal? v) (event/combined-evidence [v])))

(defn inspect
  "Project a failed observation onto its supporting decisions. An opaque
  contradiction keeps the complete prefix, never an invented explanation."
  [s checks choices assignment]
  (let [rows (mapv #(observation s %) checks)
        failed (first (filter :failed? rows))
        evidence (mapcat :evidence (:rows failed))
        sources (into #{} (map :support/source) evidence)
        premises (into #{} (map :support/premise) evidence)
        support (filter (fn [{:keys [target cell]}]
                          (or (sources cell) (premises [target (assignment cell)])))
                        choices)
        literals (if (seq support) (select-keys assignment (map :cell support)) assignment)
        origins (into #{} (mapcat temporal-evidence) (:rows failed))]
    {:failed? (some? failed)
     :pending? (boolean (some :pending? rows))
     :proof (cond-> (assoc (select-keys failed [:expected :observed :reason]) :literals literals)
              (seq origins) (assoc :evidence origins))}))

(defn match [proofs ports ref assignment]
  (or (some #(when (every? (fn [[k v]] (= v (get assignment k))) (:literals %)) %) (concat proofs (ports ref)))
      'none))
