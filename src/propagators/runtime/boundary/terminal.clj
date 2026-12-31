(ns propagators.runtime.boundary.terminal
  "Deliver console output requested by a terminal network.")

(defn- record-terminal-output [state request]
  (let [id (:boundary/id request)
        {:keys [source value active? premises label] :as payload} (:boundary/payload request)
        provenance (select-keys payload [:premise-epochs :event-dependencies :dependencies :conflict])
        timestamp (when source (:boundary/epoch request))
        cursor [timestamp value active? premises provenance]]
    (if-let [write-line (get-in state [:runtime/options :console-writer])]
      (if (= cursor (get-in state [:terminal/printed id]))
        state
        (do
          (when active?
            (write-line (cond-> (assoc provenance :value value :source (or label source)
                                                 :premises premises)
                          (some? timestamp) (assoc :timestamp timestamp))))
          (assoc-in state [:terminal/printed id] cursor)))
      state)))

(defn handle-print [_services state request]
  {:state (record-terminal-output state request)})

(def handlers
  [{:boundary/port :terminal
    :boundary/kind :terminal/print
    :effect/handler-symbol 'propagators.runtime.boundary.terminal/handle-print}])
