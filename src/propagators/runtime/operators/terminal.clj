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

(defn- print-payload [network value display]
  (let [base (tms/distributed-base-value value)
        sources (dependency/sources base)]
    (cond-> {:value (display (dependency/unwrap base))}
      (seq sources) (assoc :dependencies sources)
      (tms/distributed-value? value)
      (assoc :premise-epochs
             (let [states (:tms/premises (tms/tms-view (tms/distributed-slots value)))]
               (into {} (map (fn [support]
                               (let [premise (tms/support-premise support)]
                                 [(premise-name network premise) (some-> (get states premise) tms/epoch)])))
                     (tms/distributed-supports value)))))))

(defn- console-messages [network input target display]
  (let [events (facts network input)
        v (input/payload network input)
        request (fn [source epoch content]
                  (let [id [:terminal/console target source]]
                    (boundary/outbox-message [id epoch] {:boundary/effect true :boundary/id id
                                       :boundary/port :terminal :boundary/kind :terminal/print
                                       :boundary/payload content :boundary/epoch epoch})))]
    (if (seq events)
      (mapv (fn [fact]
              (let [source (event/source fact)
                    timestamp (event/timestamp fact)
                    evidence (event/fact-evidence fact)
                    upstream (into #{}
                                   (keep (fn [{origin :source tick :timestamp :keys [clock/label]}]
                                           (when (and (some? origin)
                                                      (not= [origin tick] [source timestamp]))
                                             [(or label (source-name network origin) origin) tick])))
                                   evidence)]
                (request (event/source fact) (event/timestamp fact)
                         (cond-> {:source source
                                  :label (or (some #(when (= source (:source %)) (:clock/label %)) evidence)
                                             (source-name network source))
                                  :premises (vec (distinct (mapcat :clock/premises evidence)))
                                  :active? (event/active? fact)}
                           (seq upstream) (assoc :event-dependencies upstream)
                           (event/active? fact) (merge (print-payload network (event/event-value fact) display))))))
            events)
      (when-not (value/unusable? v)
        [(request nil (or (:runtime/commit-tick (net/net-dict-or-empty network)) 0)
                  (assoc (print-payload network v display) :active? true))]))))

(def console
  (unary-stage 'console:out
               (fn [network input target]
                 (console-messages network input target identity))))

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
                    (console-messages current input input (constantly text)))))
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

(def bindings
  [['event:substitute substitute] ['console:out console]
   ['console:echo echo] ['visualize visualize]])
