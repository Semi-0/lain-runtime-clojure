(ns propagators.runtime.operators.session-control
  "Declare terminal control requests as ordinary Lain effects."
  (:require [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.cells.value :as value]
            [propagators.infra.message :refer [message]]
            [propagators.runtime.boundary :as boundary]
            [propagators.runtime.operators.input :as input]))

(def queued ::queued)

(def ^:private commands
  [[:help #{0} [""]]
   [:quit #{0} [""]]
   [:restart #{0} [""]]
   [:pause #{0} [""]]
   [:resume #{0} [""]]
   [:assert #{1} [" 'premise"]]
   [:retract #{1} [" 'premise"]]
   [:extend #{0} [""]]
   [:status #{0} [""]]
   [:topology #{0 1} ["" " 'label"]]
   [:export-topology #{1} [" \"path.edn\""]]
   [:calls #{1} [" 'name"]]
   [:replay #{2} [" 'name index"]]
   [:undefined #{0} [""]]])

(defn- command-symbol [command]
  (symbol (str "session:" (name command))))

(def command-usage
  (mapcat (fn [[command _ forms]]
            (map #(str "(" (command-symbol command) % ")") forms))
          commands))

(defn- control-operator [name command arities]
  (operator/propagator-operator
   {:name name
    :input-selector (fn [args _ _]
                      (when-not (contains? arities (count args))
                        (throw (ex-info (str name " has the wrong number of arguments")
                                        {:arity (count args) :expected arities})))
                      args)
    :activate (fn [network inputs [out] _]
                (let [args (mapv #(input/payload network %) inputs)
                      id [:session/control out]
                      inspect? (= command :undefined)
                      request {:boundary/effect true
                               :boundary/id id
                               :boundary/port :session
                               :boundary/kind :session/control
                               :boundary/payload (cond-> {:command command :args args}
                                                   inspect? (assoc :reply out))}]
                  (when-not (some value/unusable? args)
                    (cond-> [(boundary/outbox-message id request)]
                      (not inspect?) (conj (message out queued))))))}))

(def bindings
  (mapv (fn [[command arities]]
          (let [name (command-symbol command)]
            [name (control-operator name command arities)]))
        commands))
