(ns propagators.runtime.operators.ttms
  "Versioned inputs and triggered reductions in the ordinary event network."
  (:require [clojure.java.io :as io]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.ids :as ids]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.runtime :as runtime]
            [propagators.runtime.session.continuation :as continuation]
            [propagators.runtime.session.extension :as extension]
            [propagators.runtime.session.file-loader :as loader]))

(defn- sample [n id]
  (let [facts (event/active-facts (net/network-cell-content n id))]
    (when (= 1 (count facts)) (first facts))))

(defn- input-id [n id]
  (if-let [fact (sample n id)]
    (let [source (event/source fact)]
      (when-not (and (ids/node-id? source)
                     (some #(#{'ttms:init 'ttms:send} (prop/prop-name (net/network-env-lookup n %)))
                           (nb/neighbor-propagator-ids n source)))
        (throw (ex-info "Expected a TTMS source, not a derived value" {})))
      source)
    id))

(defn- publish [n target revision-id value-id]
  (let [v (net/network-cell-strongest n value-id)
        revision (net/network-cell-strongest n revision-id)]
    (when-not (or (value/unusable? v) (value/unusable? revision))
      (when-not (nat-int? revision)
        (throw (ex-info "A TTMS revision must be a nonnegative integer" {})))
      [(message target (event/active-event target target revision v))])))

(def init
  (operator/propagator-operator
   {:name 'ttms:init
    :prepare-network (fn [n {:keys [out-id]}] (event/mark-protocol-cell n out-id))
    :activate (fn [n [v revision :as inputs] [out] _]
                (when-not (= 2 (count inputs))
                  (throw (ex-info "ttms:init expects a value and a revision" {})))
                (when (value/nothing? (net/network-cell-content n out))
                  (publish n out revision v)))}))

(def send-event
  (operator/operator-closure
   {:name 'ttms:send
    :static-installer
    (fn [n [binding revision v :as args] _]
      (when-not (= 3 (count args))
        (throw (ex-info "ttms:send expects an input, a revision and a value" {})))
      (let [target (input-id n binding)
            [id installed] ((prop/construct-propagator
                             'ttms:send (fn [_ _ g] (publish g target revision v))
                             [revision v] [target])
                            (event/mark-protocol-cell n target))]
        [installed [id] target]))}))

(defn- reduce-event [n incoming step state receipt]
  (let [fact (sample n incoming)
        previous (sample n state)
        reducer (net/network-cell-strongest n step)
        last-receipt (sample n receipt)]
    (when (and fact previous (not (value/unusable? reducer)))
      (let [stamp (event/fact-evidence fact)]
        (when-not (and last-receipt (= stamp (event/event-value last-receipt)))
          (let [result (continuation/call n reducer (event/event-value previous) (event/event-value fact))
                revision (inc (event/timestamp previous))]
            (when (value/unusable? result)
              (throw (ex-info "The TTMS step did not produce a value" {})))
            [(message receipt (event/active-event receipt receipt revision stamp))
             (message state (event/active-event state state revision result))]))))))

(def scan
  (operator/operator-closure
   {:name 'ttms:scan
    :static-installer
    (fn [n [incoming step binding :as args] receipt]
      (when-not (= 3 (count args))
        (throw (ex-info "ttms:scan expects an event, a step network and a state input" {})))
      (when-not (sample n binding)
        (throw (ex-info "Initialize state with ttms:init before attaching a scan" {})))
      (let [state (input-id n binding)
            [id installed] ((prop/construct-propagator
                             'ttms:scan (fn [_ _ g] (reduce-event g incoming step state receipt))
                             [incoming step state receipt] [state receipt])
                            (nb/ensure-cell n receipt))]
        [installed [id] receipt]))}))

(defn prepare! [session]
  (when-not (get-in @session [:session/extensions :lain/ttms])
    (runtime/install-session-extension!
     session (extension/extension-bundle
              {:id :lain/ttms
               :bindings [['ttms:init init] ['ttms:send send-event] ['ttms:scan scan]]
               :effects []})
     {})
    (loader/load-source! session (slurp (io/resource "propagators/runtime/ttms.lain"))))
  session)
