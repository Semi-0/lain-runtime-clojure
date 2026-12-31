(ns propagators.runtime.session.continuation
  "Run Lain continuations from immutable, empty application frames."
  (:require [propagators.compiler.lowering.application :as app]
            [propagators.infra.core :as core]
            [propagators.infra.ids :as ids]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]))

(defn- application [network callable arity]
  (when-not (app/compiler-callable? callable)
    (throw (ex-info "Expected a Lain continuation" {:step callable})))
  (let [[ctx f out] (repeatedly 3 ids/new-node-id)
        inputs (vec (repeatedly arity ids/new-node-id))
        prepared (-> (reduce nb/ensure-cell network inputs) (nb/install-cell ctx :iterate :iterate)
                     (nb/install-cell f callable callable)
                     (nb/ensure-cell out))
        [applied _] (app/install-application
                     {:net prepared :props [] :context-id ctx :application/app-id out}
                     f inputs out)]
    {:network (nb/run-propagators (:net applied) (:props applied))
     :inputs inputs :out out}))

(defn- invoke [{:keys [network inputs out]} args]
  (let [[tasks updated] (core/eval-cells (mapv message inputs args) network)
        completed (nb/run-propagators updated tasks)]
    (net/network-cell-strongest completed out)))

(defn call [network callable & args]
  (invoke (application network callable (count args)) args))

(defn run
  "The Lain program selects every next step, including the terminal 'done.
  No invocation writes to the original graph or a sibling's input cells."
  [network initial]
  (loop [state initial plans {}]
    (let [f (:next state)]
      (if (= 'done f)
        state
        (let [plan (or (get plans f) (application network f 1))
              result (invoke plan [state])]
          (when-not (and (map? result) (contains? result :next))
            (throw (ex-info "A Lain continuation must return its next step"
                            {:step (:gur.flat/name f) :type (type result)})))
          (recur result (assoc plans f plan)))))))
