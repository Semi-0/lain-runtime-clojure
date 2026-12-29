(ns propagators.runtime.inspection.operators
  (:require [propagators.compiler.lowering.application :as application]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.operators.call-graph :as calls]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.reducer-cell :as reducer]
            [propagators.infra.datastructures.scope-source :as scope]
            [propagators.infra.network :as net]
            [propagators.infra.runner :as runner]
            [propagators.infra.semantic-trace :as trace]
            [propagators.runtime.session.state :as state]))

(defn call-graph [{:keys [program/net program/env]} name]
  (let [id (env/resolve-binding-id net env (symbol name))]
    (when-not id (throw (ex-info "Unknown closure" {:name name})))
    (let [out (state/stable-node-id :terminal/call-view id)
          [p installed] ((calls/p:call-graph id out) net)]
      (net/network-cell-strongest
       (runner/completed-network (runner/run-network [p] installed)) out))))

(defn trace-frame [{:keys [program/net program/env]} name index]
  (let [id (env/resolve-binding-id net env (symbol name))]
    (when-not id (throw (ex-info "Unknown trace history" {:name name})))
    (let [stored (scope/unwrap (net/network-cell-strongest net id))
          frames (if (reducer/reduced-value? stored) (reducer/reduced-result stored) stored)
          frame (when (and (vector? frames) (nat-int? index)) (get frames index))]
      (when-not (trace/semantic-trace-graph? frame)
        (throw (ex-info "No graph at that trace history index"
                        {:name name :index index :frame-count (if (vector? frames) (count frames) 0)})))
      frame)))

(defn unresolved [{:keys [program/net program/env program/results]}]
  (let [names (env/binding-names net)]
    (into []
          (distinct)
          (for [[location {:keys [compiled]}] results
                app-id (:applications compiled)
                :let [id (:operator-id (application/application-topology net app-id))
                      name (get names id)]
                :when (or (nil? id)
                          (value/unusable? (net/network-cell-strongest net id)))]
            {:location location :application app-id :operator name
             :status (if (and (symbol? name) (nil? (env/resolve-binding-id net env name)))
                       :undefined-operator
                       :waiting-for-operator)}))))
