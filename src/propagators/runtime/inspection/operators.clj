(ns propagators.runtime.inspection.operators
  (:require [propagators.compiler.lowering.application :as application]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.model.env.index :as index]
            [propagators.compiler.operators.call-graph :as calls]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.reducer-cell :as reducer]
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
    (let [stored (net/network-cell-strongest net id)
          frames (if (reducer/reduced-value? stored) (reducer/reduced-result stored) stored)
          frame (when (and (vector? frames) (nat-int? index)) (get frames index))]
      (when-not (trace/semantic-trace-graph? frame)
        (throw (ex-info "No graph at that trace history index"
                        {:name name :index index :frame-count (if (vector? frames) (count frames) 0)})))
      frame)))

(defn unresolved
  "Inspect realized calls, including a delayed operator in a closure or pipeline.
  A body that has never been installed has no application to inspect."
  [{:keys [program/net program/env program/results]}]
  (let [names (into (env/binding-names net)
                    (for [[[kind _ label] id] (index/runtime-topology net)
                          :when (= kind :binding)]
                      [id label]))
        locations (into {} (for [[location {:keys [compiled]}] results
                                 id (:applications compiled)]
                             [id location]))]
    (into []
          (distinct)
          (for [{:keys [application-id operator-id argument-ids]} (application/application-topologies net)
                id (if (= '|> (names operator-id))
                     (cons operator-id (rest argument-ids)) [operator-id])
                :when (or (nil? id) (value/unusable? (net/network-cell-strongest net id)))
                :let [location (locations application-id)
                      name (or (names id) (when id (env/reference-name net id)))]
                :when (or name (and location (= id operator-id)))]
            {:location location :application application-id :operator name
             :status (if (and (symbol? name) (nil? (env/resolve-binding-id net env name)))
                       :undefined-operator
                       :waiting-for-operator)}))))
