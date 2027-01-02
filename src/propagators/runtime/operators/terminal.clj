(ns propagators.runtime.operators.terminal
  (:require [propagators.compiler.model.env :as env]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.datastructures.dependency :as dependency]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.tms.core :as tms]
            [propagators.infra.graph :as graph]
            [propagators.infra.ids :as node]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.runtime.boundary :as boundary]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.operators.input :as input]
            [propagators.runtime.terminal-view :as view]))

(defn- unary-stage [label messages]
  (operator/propagator-operator
   {:name label
    :prepare-network (fn [network {:keys [out-id]}]
                       (event/mark-protocol-cell network out-id))
    :activate (fn [network inputs [target] _]
                (messages network (first inputs) target))}))

(defn- facts [network id]
  (event/latest-facts (net/network-cell-content network id)))

(defn- transform-event [target fact f]
  (message target
           (event/event-fact
            {:input-id target :source (event/source fact)
             :timestamp (event/timestamp fact) :source-state (event/source-state fact)
             :value (when (event/active? fact) (f (event/event-value fact)))
             :supports (event/fact-supports fact)
             :evidence (event/fact-evidence fact)})))

(def substitute
  (operator/operator-closure
   {:name 'event:substitute
    :compiler-activate
    (fn [_ network _ args out]
      (when-not (= 1 (count args))
        (throw (ex-info "event:substitute expects a value" {})))
      (let [replacement (input/payload network (first args))]
        (if (value/unusable? replacement)
          {:messages []}
          {:messages
           [(message out
                     (unary-stage
                      'event:substitute
                      (fn [n input target]
                        (mapv #(transform-event target % (constantly replacement))
                              (facts n input)))))]})))}))

(defn- source-name [n id]
  ;; Keep IDs for routing. Resolve display names from the live declarations.
  (when (node/node-id? id)
    (let [names (env/binding-names n)]
      (or (names id)
          (first
           (sort
            (for [p (nb/neighbor-propagator-ids n id)
                  :let [tag (prop/prop-name (net/network-env-lookup n p))]
                  :when (and (vector? tag) (= :compiler-2/definition (first tag)))
                  out (graph/node-output-ids (get (net/net-graph n) p))
                  :when (names out)]
              (names out))))))))

(defn- premise-name [n premise]
  (if-let [family (and (vector? premise) (= 2 (count premise))
                       (source-name n (first premise)))]
    (symbol (str family "/" (second premise)))
    premise))

(defn- epochs [network view premises]
  (into {} (map (fn [p] [(premise-name network p)
                        (some-> (get-in view [:tms/premises p]) tms/epoch)]))
        premises))

(defn- supported-epochs [network value]
  (let [view (tms/tms-view (tms/distributed-slots value))]
    (epochs network view (mapcat tms/supports
                                 (tms/active-claims-for view tms/distributed-proposition)))))

(defn- origins [network evidence]
  (into #{} (keep (fn [{:keys [source timestamp clock/label]}]
                    (when source
                      [(or label (source-name network source) source) timestamp])))
        evidence))

(defn- inherited-epochs [network supports]
  (into {} (for [{:support/keys [premise epoch]} supports]
             [(premise-name network premise) epoch])))

(defn- print-payload [network value display]
  (let [inner (tms/distributed-base-value value)
        base (event/reading inner)
        sources (dependency/sources base)
        premises (merge (inherited-epochs network (event/supports inner))
                        (when (tms/distributed-value? value) (supported-epochs network value)))]
    (cond-> {:value (display (dependency/unwrap base))}
      (seq sources) (assoc :dependencies sources)
      (event/event-protocol-value? inner)
      (assoc :event-dependencies (origins network (event/combined-evidence [inner])))
      (seq premises) (assoc :premise-epochs premises))))

(defn- direct-claims [n id]
  ;; A plain merge keeps only the contradiction. Its incoming definition
  ;; and wire cells still contain the values. Never run their producers again.
  (for [p (nb/neighbor-propagator-ids n id)
        :let [tag (prop/prop-name (net/network-env-lookup n p))
              node (get (net/net-graph n) p)]
        :when (and (contains? (graph/node-output-ids node) id)
                   (or (and (vector? tag) (= :compiler-2/definition (first tag)))
                       (#{'-> '<->} tag)))
        from (graph/node-input-ids node)
        :let [v (input/payload n from)]
        :when (not (value/unusable? v))]
    (print-payload n v identity)))

(defn- event-payload [n fact display]
  (let [source (event/source fact)
        timestamp (event/timestamp fact)
        evidence (event/fact-evidence fact)
        label (or (some #(when (= source (:source %)) (:clock/label %)) evidence)
                  (source-name n source))
        upstream (origins n (remove #(and (= source (:source %))
                                          (= timestamp (:timestamp %))) evidence))]
    (cond-> {:source (or label source) :timestamp timestamp
             :premises (vec (distinct (mapcat :clock/premises evidence)))
             :active? (event/active? fact)}
      (seq upstream) (assoc :event-dependencies upstream)
      (event/active? fact) (merge (print-payload n (event/event-value fact) display))
      (seq (event/fact-supports fact))
      (update :premise-epochs merge (inherited-epochs n (event/fact-supports fact))))))

(defn- conflict-payload [n id v]
  (let [content (net/network-cell-content n id)
        view (tms/tms-view (tms/distributed-slots content))
        active (tms/active-claims-for view tms/distributed-proposition)
        events (event/active-facts content)
        claims (cond
                 (seq active)
                 (for [c active
                       :let [v (tms/claim-value c)]
                       item (if (event/event-content? v)
                              (map #(event-payload n % identity) (event/active-facts v))
                              [(print-payload n v identity)])]
                   (update item :premise-epochs merge (epochs n view (tms/supports c))))
                 (seq events) (map #(event-payload n % identity) events)
                 :else (direct-claims n id))]
    {:value value/contradiction
     :conflict {:cell (source-name n id) :claims (vec (distinct claims))}
     :premises (when-not (seq active)
                 (for [p (value/contradiction-provenance v)
                       :when (and (vector? p) (= :tms/premise (first p)))]
                   (premise-name n (second p))))}))

(defn supported-result
  "Use the same conflict explanation and premise labels for a live query."
  [network cell]
  (let [v (input/payload network cell)
        current (event/current (tms/distributed-base-value v))]
    (cond
      (value/contradiction? current) (conflict-payload network cell current)
      (and (not (value/nothing? current))
           (or (tms/distributed-value? v) (seq (event/supports current))))
      (print-payload network v identity))))

(defn printed? [before after cell]
  ;; A console sink has no return value. A listener can also print the
  ;; result of a wire. Echo neither twice, but allow a later query.
  (let [old (:terminal/printed before)
        new (:terminal/printed after)]
    (and (not (identical? old new))
         (some (fn [[[kind target input :as id] {:keys [cursor]}]]
                 (and (#{:terminal/console :terminal/port} kind) (or (= cell target) (= cell input))
                      (not= cursor (get-in old [id :cursor]))))
               new))))

(defn- console-messages [network input target display kind]
  (let [v (input/payload network input)
        base (tms/distributed-base-value v)
        current (event/current base)
        nested? (event/event-content? base)
        events (if nested? (event/latest-facts base) (facts network input))
        request (fn [source epoch content]
                  (let [id [kind target input source]]
                    (boundary/outbox-message [id epoch] {:boundary/effect true :boundary/id id
                                       :boundary/port :terminal :boundary/kind :terminal/print
                                       :boundary/payload content :boundary/epoch epoch})))]
    (if (and (seq events) (not (value/contradiction? current)))
      (mapv #(request (event/source %) (event/timestamp %)
                      (cond-> (event-payload network % display)
                        nested? (update :premise-epochs merge (supported-epochs network v))))
            events)
      (when-not (value/nothing? v)
        [(request nil (or (:runtime/commit-tick (net/net-dict-or-empty network)) 0)
                  (assoc (if (value/contradiction? current)
                           (conflict-payload network input current)
                           (print-payload network v display))
                         :active? true))]))))

(defn- output-stage [name kind]
  (unary-stage name
               (fn [network input target]
                 (console-messages network input target identity kind))))

(def console (output-stage 'console:out :terminal/console))
(def port (output-stage 'port:out :terminal/port))

(def echo
  (operator/operator-closure
   {:name 'console:echo
    :static-installer
    (fn [network [message-id :as args] input]
      (when-not (= 1 (count args))
        (throw (ex-info "console:echo expects a message" {})))
      (let [out (ids/boundary-outbox-id)
            prepared (-> network (nb/ensure-cell input) (nb/ensure-cell out)
                         (event/mark-protocol-cell input))
            [id installed]
            ((prop/construct-propagator
              (ids/stable-node-id :terminal/echo input)
              :terminal/echo
              (fn [_ _ current]
                (let [text (input/payload current message-id)]
                  (when-not (value/unusable? text)
                    (console-messages current input input (constantly text) :terminal/console))))
              [input message-id] [out])
             prepared)]
        [installed [id] input]))}))

(def visualize
  (operator/operator-closure
   {:name 'visualize
    :compiler-activate
    (fn [_ network _ args out]
      (when-not (<= (count args) 1)
        (throw (ex-info "visualize takes optional layout options" {})))
      (let [arg (first args)
            config (when arg (input/payload network arg))]
        (if (and arg (value/unusable? config))
          {:messages []}
          (let [opts (into {}
                           (keep (fn [key]
                                   (when-let [id (and arg (obj/existing-slot-cell-id network (symbol key) arg))]
                                     (let [v (input/payload network id)]
                                       (when-not (value/unusable? v)
                                         [key (if (and (symbol? v)
                                                       (#{:layout :routing :arrow-position} key))
                                                (keyword v)
                                                v)])))))
                           view/layout-option-keys)]
            {:messages [(message out
                                 (unary-stage
                                  'visualize
                                  (fn [n input target]
                                    (let [events (facts n input)
                                          drawing (fn [graph] {:terminal/graph graph
                                                               :terminal/options opts})]
                                      (if (seq events)
                                        (mapv #(transform-event target % drawing) events)
                                        (let [graph (input/payload n input)]
                                          (when (and (map? graph) (contains? graph :nodes))
                                            [(message target (drawing graph))])))))))]}))))}))

(defn- input-stage [name]
  (operator/operator-closure
   {:name name
    :static-installer
    (fn [n args out]
      (when (seq args)
        (throw (ex-info (str name " expects no arguments") {})))
      [(event/mark-protocol-cell (nb/ensure-cell n out) out) [] out])}))

(def bindings
  [['event:substitute substitute] ['console:in (input-stage 'console:in)] ['console:out console]
   ['port:in (input-stage 'port:in)] ['port:out port]
   ['console:echo echo] ['visualize visualize]])
