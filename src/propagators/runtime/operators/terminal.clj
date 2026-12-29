(ns propagators.runtime.operators.terminal
  (:require [propagators.compiler.model.operator-value :as operator]
            [propagators.compiler.operators.block-premise :as premise]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.scope-source :as scope]
            [propagators.infra.gur :as gur]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.runtime.boundary :as boundary]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.terminal-view :as view]))

(defn- payload [network id]
  (scope/unwrap (net/network-cell-strongest network id)))

(defn- outbox [id request]
  (message (ids/boundary-outbox-id)
           (obj/compound-object {(ids/effect-slot-key id) request})))

(defn- named-premises [network options-id]
  (let [list-id (obj/existing-slot-cell-id network :premises options-id)]
    (loop [id list-id, seen #{}, names []]
      (cond
        (nil? id) names
        (contains? seen id) (throw (ex-info "Clock premise list is cyclic" {}))
        (= :compiler-2/list-empty (payload network id)) names
        :else
        (let [head (obj/existing-slot-cell-id network :car id)
              tail (obj/existing-slot-cell-id network :cdr id)]
          (if (and head (keyword? (payload network head)) tail)
            (recur tail (conj seen id) (conj names (payload network head)))
            names))))))

(defn- clock-message [network interval-id options-id target]
  (let [interval (if interval-id (payload network interval-id) 1000)
        options (when options-id (payload network options-id))]
    (when (and (not (value/unusable? interval))
               (or (nil? options-id) (not (value/unusable? options))))
      (when-not (and (integer? interval) (<= 1 interval Long/MAX_VALUE))
        (throw (ex-info "Clock interval must be a positive number of milliseconds" {})))
      (let [label (when options-id (when-let [cell (obj/existing-slot-cell-id network :source options-id)]
                                    (payload network cell)))
            names (if options-id (named-premises network options-id) [])
            id [:terminal/clock target]]
        (when (and options-id label (not (keyword? label)))
          (throw (ex-info "Clock options require a keyword source" {})))
        (outbox id (update (boundary/clock-subscribe-request
                            id target interval (premise/binding-contexts network target))
                           :boundary/payload assoc
                           :label label :premises names))))))

(def clock-operator
  (operator/operator-closure
   {:name 'clock:in
    :static-installer
    (fn [network args target]
      (when-not (<= (count args) 2)
        (throw (ex-info "clock:in takes optional milliseconds and clock options" {})))
      (let [[interval options] args
            out (ids/boundary-outbox-id)
            network (-> network (nb/ensure-cell target) (event/mark-protocol-cell target))
            [id installed] ((prop/construct-propagator
                             (ids/stable-node-id :terminal/clock target)
                             :terminal/clock
                             (fn [_ _ n] (keep identity [(clock-message n interval options target)]))
                             (vec args) [out])
                            network)]
        [installed [id] target]))}))

(defn- chain-effects [context input stages output]
  (loop [source input, todo (seq stages), effects []]
    (if-let [stage (first todo)]
      (let [next-todo (next todo)
            target (if next-todo (ids/stable-node-id :terminal/pipe output (count todo)) output)]
        (recur target next-todo
               (conj effects (gur/declare-cell target)
                     (gur/apply-closure-effect stage [context source] target))))
      effects)))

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
      (let [replacement (payload network (first args))]
        (if (value/unusable? replacement)
          {:messages []}
          {:messages
           [(message out
                     (unary-stage
                      'event:substitute
                      (fn [n input target]
                        (mapv #(transform-event target % (constantly replacement))
                              (facts n input)))))]})))}))

(defn- console-messages [network input target display]
  (let [events (facts network input)
        v (payload network input)
        request (fn [source epoch content]
                  (let [id [:terminal/console target source]]
                    (outbox [id epoch] {:boundary/effect true :boundary/id id
                                       :boundary/port :terminal :boundary/kind :terminal/print
                                       :boundary/payload content :boundary/epoch epoch})))]
    (if (seq events)
      (mapv (fn [fact]
              (let [evidence (event/fact-evidence fact)]
                (request (event/source fact) (event/timestamp fact)
                         {:source (event/source fact)
                          :label (some :clock/label evidence)
                          :premises (vec (distinct (mapcat :clock/premises evidence)))
                          :value (when (event/active? fact) (display (event/event-value fact)))
                          :active? (event/active? fact)})))
            events)
      (when-not (value/unusable? v)
        [(request nil (or (:runtime/commit-tick (net/net-dict-or-empty network)) 0)
                  {:value (display v) :active? true})]))))

(def console
  (unary-stage 'console:out
               (fn [network input target]
                 (console-messages network input target identity))))

(def toggle
  (operator/operator-closure
   {:name 'console:toggle
    :static-installer
    (fn [network [message-id :as args] input]
      (when-not (= 1 (count args))
        (throw (ex-info "console:toggle expects a message" {})))
      (let [out (ids/boundary-outbox-id)
            prepared (-> network (nb/ensure-cell input) (nb/ensure-cell out)
                         (event/mark-protocol-cell input))
            [id installed]
            ((prop/construct-propagator
              (ids/stable-node-id :terminal/toggle input)
              :terminal/toggle
              (fn [_ _ current]
                (let [text (payload current message-id)]
                  (when-not (value/unusable? text)
                    (console-messages current input input (constantly text)))))
              [input message-id] [out])
             prepared)]
        [installed [id] input]))}))

(def pipe
  (operator/operator-closure
   {:name '|>
    :compiler-activate
    (fn [_ _ context [input & stages] output]
      (when-not (and input (seq stages))
        (throw (ex-info "|> expects input and at least one stage" {})))
      {:effects (chain-effects context input stages output)})}))

(def visualize
  (operator/operator-closure
   {:name 'visualize
    :compiler-activate
    (fn [_ network _ args out]
      (when-not (<= (count args) 1)
        (throw (ex-info "visualize takes optional layout options" {})))
      (let [arg (first args)
            config (when arg (payload network arg))]
        (if (and arg (value/unusable? config))
          {:messages []}
          (let [opts (into {}
                           (keep (fn [key]
                                   (when-let [id (and arg (obj/existing-slot-cell-id network key arg))]
                                     (let [v (payload network id)]
                                       (when-not (value/unusable? v) [key v])))))
                           (conj (vec (keys view/defaults)) :layout))]
            {:messages [(message out
                                 (unary-stage
                                  'visualize
                                  (fn [n input target]
                                    (let [events (facts n input)
                                          drawing (fn [graph] {:terminal/graph graph
                                                               :terminal/options opts})]
                                      (if (seq events)
                                        (mapv #(transform-event target % drawing) events)
                                        (let [graph (payload n input)]
                                          (when (and (map? graph) (contains? graph :nodes))
                                            [(message target (drawing graph))])))))))]}))))}))

(def struct-operator
  (operator/operator-closure
   {:name 'struct
    :static-installer
    (fn [network args output]
      (when (odd? (count args))
        (throw (ex-info "struct expects key/value pairs" {})))
      (let [slots (mapv (fn [[key endpoint]] [(payload network key) endpoint])
                        (partition 2 args))]
        (when-not (and (every? (comp keyword? first) slots)
                       (= (count slots) (count (set (map first slots)))))
          (throw (ex-info "struct requires distinct keyword keys" {})))
        (let [[network props]
              (reduce (fn [[current props] [key endpoint]]
                        (let [[id next] ((obj/p:slot key endpoint output) current)]
                          [next (conj props id)]))
                      [(nb/seed-cell network output (obj/empty-accessor-network)) []]
                      slots)]
          [network props output])))}))

(def compose-operator
  (operator/operator-closure
   {:name 'compose
    :compiler-activate
    (fn [_ _ _ args out]
      (when-not (seq args)
        (throw (ex-info "compose expects at least one stage" {})))
      {:messages
       [(message out
                 (operator/operator-closure
                  {:name 'compose
                   :compiler-activate
                   (fn [_ _ context [input :as inputs] target]
                     (when-not (= 1 (count inputs))
                       (throw (ex-info "A composed stage expects one input" {})))
                     {:effects (chain-effects context input (reverse args) target)})}))]})}))

(def slot-operator
  (operator/operator-closure
   {:name 'slot
    :compiler-activate
    (fn [_ network _ [key-id :as args] output]
      (when-not (= 1 (count args))
        (throw (ex-info "slot expects a key" {})))
      (let [key (payload network key-id)]
        (if (value/unusable? key)
          {:messages []}
          {:messages [(message output
                               (operator/operator-closure
                                {:name 'slot
                                 :static-installer
                                 (fn [n [source] target]
                                   (let [[id props installed] (obj/install-slot-access n key source target)]
                                     [installed props id]))}))]})))}))

(def bindings
  [['clock:in clock-operator] ['event:substitute substitute]
   ['console:out console] ['console:toggle toggle] ['|> pipe] ['visualize visualize] ['struct struct-operator] ['compose compose-operator] ['slot slot-operator]])
