(ns propagators.runtime.boundary.terminal
  "Deliver console output requested by a terminal network."
  (:require [propagators.infra.datastructures.event :as event]))

(defn- record-terminal-output [state request]
  (let [id (:boundary/id request)
        prior (get-in state [:terminal/printed id])
        epoch (:boundary/epoch request)
        {:keys [source value active? premises] :as payload} (:boundary/payload request)
        provenance (select-keys payload [:premise-epochs :event-dependencies :dependencies :conflict])
        timestamp (when source epoch)
        cursor [timestamp value active? premises provenance]
        options (:runtime/options state)
        write-line (or (when (= :terminal/port (get id 0)) (:port-writer options))
                       (:console-writer options))]
    ;; An effect can settle another network and drain a newer request before
    ;; the outer drain resumes. Compare revisions only within this output port.
    (if (or (nil? write-line) (and prior (not (event/later? epoch (:epoch prior)))))
      state
      (do
        (when (and active? (not= cursor (:cursor prior)))
          (write-line (cond-> (assoc provenance :value value :source source :premises premises)
                        (some? timestamp) (assoc :timestamp timestamp))))
        (assoc-in state [:terminal/printed id] {:epoch epoch :cursor cursor})))))

(defn handle-print [_services state request]
  {:state (record-terminal-output state request)})

(def handlers
  [{:boundary/port :terminal
    :boundary/kind :terminal/print
    :effect/handler-symbol 'propagators.runtime.boundary.terminal/handle-print}])
