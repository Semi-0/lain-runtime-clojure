(ns propagators.runtime.operators.time
  "Declare wall-clock subscriptions from Lain time input operators."
  (:require [propagators.compiler.model.operator-value :as operator]
            [propagators.compiler.operators.block-premise :as premise]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.runtime.boundary :as boundary]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.operators.input :as input]))

(defn- named-premises [network options-id]
  (let [list-id (obj/existing-slot-cell-id network 'premises options-id)]
    (loop [id list-id, seen #{}, names []]
      (cond
        (nil? id) names
        (contains? seen id) (throw (ex-info "Clock premise list is cyclic" {}))
        (= :compiler-2/list-empty (input/payload network id)) names
        :else
        (let [head (obj/existing-slot-cell-id network :car id)
              tail (obj/existing-slot-cell-id network :cdr id)]
          (if (and head (symbol? (input/payload network head)) tail)
            (recur tail (conj seen id) (conj names (keyword (input/payload network head))))
            names))))))

(defn- clock-message [network interval-id options-id target]
  (let [interval (if interval-id (input/payload network interval-id) 1000)
        options (when options-id (input/payload network options-id))]
    (when (and (not (value/unusable? interval))
               (or (nil? options-id) (not (value/unusable? options))))
      (when-not (and (integer? interval) (<= 1 interval Long/MAX_VALUE))
        (throw (ex-info "Clock interval must be a positive number of milliseconds" {})))
      (let [label (when options-id (when-let [cell (obj/existing-slot-cell-id network 'source options-id)]
                                    (input/payload network cell)))
            names (if options-id (named-premises network options-id) [])
            id [:terminal/clock target]]
        (when (and options-id label (not (symbol? label)))
          (throw (ex-info "Clock options require a quoted symbol source" {})))
        (boundary/outbox-message id (update (boundary/clock-subscribe-request
                            id target interval (premise/binding-contexts network target))
                           :boundary/payload assoc
                           :label (some-> label keyword) :premises names))))))

(def clock-operator
  (operator/operator-closure
   {:name 'time:in
    :static-installer
    (fn [network args target]
      (when-not (<= (count args) 2)
        (throw (ex-info "time:in takes optional milliseconds and clock options" {})))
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

(def bindings
  [['time:in clock-operator] ['time:forever clock-operator]])
