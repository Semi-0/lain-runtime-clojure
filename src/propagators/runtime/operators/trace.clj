(ns propagators.runtime.operators.trace
  "Trace compiler-2 runtime operators."
  (:require [propagators.runtime.boundary :as boundary]
            [propagators.runtime.inspection.trace.views :as views]
            [propagators.runtime.ids :as runtime-ids]
            [propagators.compiler.compiler.basis :as basis]
            [propagators.infra.cells.value :as value]
            [propagators.compiler.model.operator-value :as operator-value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.experimental.visualization.data :as data]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.infra.network-patch :as patch]
            [propagators.infra.semantic-trace :as semantic-trace]))

(defn- effect-slot-key [effect-id]
  (runtime-ids/effect-slot-key effect-id))

(defn- program-epoch
  [network]
  (or (:program/epoch (net/net-dict-or-empty network))
      0))

(defn- observe-message [network outbox-id request out retained?]
  (let [id [:trace/observe out]
        epoch (max (program-epoch network)
                   (or (:runtime/commit-tick (net/net-dict-or-empty network)) 0))]
    (message outbox-id
             (obj/compound-object
              {(effect-slot-key [id epoch])
               (update (boundary/trace-subscribe-request id request out epoch)
                       :boundary/payload assoc
                       :retained? retained? :changes-only? true)}))))

(defn- explicit-request-source?
  [source-value]
  (or (symbol? source-value)
      (string? source-value)
      (seq? source-value)
      (and (map? source-value)
           (not (net/network? source-value))
           (not (event/event-projection? source-value))
           (not (semantic-trace/semantic-trace-graph? source-value)))))

(defn- trace-request-source
  [source-id source-value direction]
  (if (explicit-request-source? source-value)
    (semantic-trace/trace-request source-value direction)
    {:node source-id :direction direction}))

(defn- trace-messages
  [network graph-id outbox-id source-id direction-id target-id]
  (let [direction (if direction-id
                    (let [name (data/payload (net/network-cell-strongest network direction-id))]
                      (when (symbol? name) (keyword name)))
                    :upstream)
        graph (net/network-cell-strongest network graph-id)
        source-value (net/network-cell-strongest network source-id)
        request (trace-request-source source-id source-value direction)]
    (if (or (value/unusable? graph)
            (value/unusable? direction)
            (not (keyword? direction)))
      []
      (let [effect-id [:trace/subscribe target-id]]
        [(message outbox-id
                  (obj/compound-object
                   {(effect-slot-key effect-id)
                    (boundary/trace-subscribe-request effect-id
                                                      request
                                                      target-id
                                                      (program-epoch network))}))]))))

(defn directional-observer [operator-name graph-id outbox-id direction retained?]
  (operator-value/propagator-operator
   {:name operator-name
    :input-selector (fn [args _ _]
                      (when-not (= (if direction 1 2) (count args))
                        (throw (ex-info "A trace expects a root and a direction when unconfigured"
                                        {:operator operator-name})))
                      (conj (vec args) graph-id))
    :activate (fn [network inputs [out] _]
                (let [source-id (first inputs)
                      graph (net/network-cell-strongest network (peek inputs))
                      source (net/network-cell-strongest network source-id)
                      direction (or direction
                                    (let [name (data/payload (net/network-cell-strongest network (second inputs)))]
                                      (if (symbol? name) (keyword name) name)))]
                  (when (and (not (value/unusable? graph))
                             (not (value/unusable? direction)))
                    (when-not (#{:upstream :downstream :both} direction)
                      (throw (ex-info "Unknown trace direction" {:direction direction})))
                    [(observe-message network outbox-id
                                      (trace-request-source source-id source direction)
                                      out retained?)])))}))

(defn directional-bindings [graph-id outbox-id]
  (mapv (fn [[sym direction retained?]]
          [sym (directional-observer sym graph-id outbox-id direction retained?)])
        [['trace:upstream :upstream true]
         ['trace:downstream :downstream true]
         ['trace:downstream-retained :downstream true]
         ['trace:downstream-live :downstream false]
         ['trace:observe-live nil false]
         ['trace:observe-retained nil true]]))

(defn trace-operator [graph-id outbox-id]
  (operator-value/operator-closure
   {:name 'trace
    :output-selector (fn [arg-ids fallback-id]
                       (or (last (vec arg-ids)) fallback-id))
    :activate (fn [network _context-id arg-ids out-id]
                (let [[source-id direction-or-out maybe-out] (vec arg-ids)
                      target-id (or maybe-out direction-or-out out-id)
                      direction-id (when maybe-out direction-or-out)]
                  (when-not (#{2 3} (count arg-ids))
                    (throw (ex-info "trace expects source, optional direction, and output"
                                    {:arg-ids arg-ids})))
                  (trace-messages network
                                  graph-id
                                  outbox-id
                                  source-id
                                  direction-id
                                  target-id)))}))

(defn- selection [network source]
  (loop [item (data/payload (net/network-cell-strongest network source))
         seen #{}
         selectors #{}
         watches #{source}]
    (cond
      (value/unusable? item) {:result item :watches watches}
      (= basis/list-empty-marker item) {:result {::selectors selectors} :watches watches}
      (contains? seen item) (throw (ex-info "Cyclic trace selector list" {}))
      (not (obj/accessor-network? item))
      (throw (ex-info "modifier:select expects a built-in Lain list" {}))
      :else
      (let [head (data/payload (data/slot-value network item :car))
            tail (data/payload (data/slot-value network item :cdr))
            watches (into watches (filter #(contains? (net/net-env network) %))
                          (concat (obj/accessor-parent-ids item :car)
                                  (obj/accessor-parent-ids item :cdr)))]
        (if (value/unusable? head)
          {:result head :watches watches}
          (recur tail (conj seen item) (conj selectors head) watches))))))

(defn- selection-activation [source out scheduled]
  (fn [_ _ network]
    (let [{:keys [result watches]} (selection network source)]
      (cond
        (not (value/nothing? result)) [(message out result)]
        (not= scheduled watches)
        (let [inputs (vec (sort-by pr-str watches))]
          [(patch/declare-propagator
            (runtime-ids/stable-node-id :trace/selection out inputs)
            :trace/selection inputs [out]
            (selection-activation source out watches))])
        :else []))))

(def ^:private select-operator
  (operator-value/propagator-operator
   {:name 'modifier:select
    :input-selector (fn [args _ _]
                      (when-not (= 1 (count args))
                        (throw (ex-info "modifier:select expects one list" {})))
                      args)
    :activate (fn [network [source] [out] _]
                ((selection-activation source out #{source}) nil nil network))}))

(defn- modifiers [declarations]
  (reduce (fn [view declaration]
            (case declaration
              ::with-values (assoc view :with-values? true)
              ::high-level (assoc view :high-level? true)
              ::caller (assoc view :caller? true)
              (if (and (map? declaration) (set? (::selectors declaration)))
                (update view :selectors (fnil into #{}) (::selectors declaration))
                (throw (ex-info "Unknown tracer modifier" {:modifier declaration})))))
          {} declarations))

(defn- single-input [name args]
  (when-not (= 1 (count args))
    (throw (ex-info "A configured tracer expects one input" {:operator name})))
  args)

(defn- configured-observer [name view options graph-id outbox-id]
  (operator-value/propagator-operator
   {:name [name options]
    :input-selector (fn [args _ _] (conj (vec (single-input name args)) graph-id))
    :activate (fn [network [source graph] [out] _]
                (when-not (value/unusable? (net/network-cell-strongest network graph))
                  [(observe-message network outbox-id
                                    {:trace/view view :source source :node source
                                     :direction :both :modifiers options}
                                    out true)]))}))

(defn- dataflow-messages [network source out options]
  (let [project #(views/dataflow-view network % options)
        facts (event/latest-facts (net/network-cell-content network source))]
    (if (seq facts)
      (mapv (fn [fact]
              (message out
                       (event/event-fact
                        {:input-id out :source (event/source fact)
                         :timestamp (event/timestamp fact) :source-state (event/source-state fact)
                         :supports (event/fact-supports fact)
                         :evidence (event/fact-evidence fact)
                         :value (when (event/active? fact)
                                  (project (event/event-value fact)))})))
            facts)
      (let [graph (data/payload (net/network-cell-strongest network source))]
        (when-not (value/unusable? graph)
          [(message out (project graph))])))))

(defn- configured-dataflow [name options]
  (operator-value/propagator-operator
   {:name [name options]
    :input-selector (fn [args _ _] (single-input name args))
    :prepare-network (fn [network {:keys [out-id]}]
                       (event/mark-protocol-cell network out-id))
    :activate (fn [network [source] [out] _]
                (dataflow-messages network source out options))}))

(defn- tracer-factory [name make-tracer]
  (operator-value/propagator-operator
   {:name name
    :activate (fn [network inputs [out] _]
                (let [declarations (mapv #(data/payload (net/network-cell-strongest network %))
                                         inputs)]
                  (cond
                    (some value/contradiction? declarations) [(message out value/contradiction)]
                    (some value/nothing? declarations) []
                    :else [(message out (make-tracer (modifiers declarations)))])))}))

(defn composable-bindings [graph-id outbox-id]
  (into [['modifier:with-values ::with-values]
         ['modifier:high-level ::high-level]
         ['modifier:caller ::caller]
         ['modifier:select select-operator]
         ['tracer:high-level (configured-observer 'tracer:high-level :high-level {}
                                                  graph-id outbox-id)]
         ['tracer:network (configured-observer 'tracer:network :roots {:caller? true}
                                               graph-id outbox-id)]
         ['tracer:dataflow (tracer-factory 'tracer:dataflow #(configured-dataflow 'tracer:dataflow %))]]
        (map (fn [[name view]]
               [name (tracer-factory name #(configured-observer name view % graph-id outbox-id))]))
        [['tracer:roots :roots] ['tracer:semantic :semantic] ['tracer:children :children]]))
