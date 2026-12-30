(ns propagators.runtime.operators.input
  "Read settled cells used by terminal libraries."
  (:require [propagators.infra.datastructures.reducer-cell :as reducer]
            [propagators.infra.datastructures.scope-source :as scope]
            [propagators.infra.network :as net]))

(defn payload [network id]
  (let [v (scope/unwrap (net/network-cell-strongest network id))]
    (if (reducer/reduced-value? v) (reducer/reduced-result v) v)))
