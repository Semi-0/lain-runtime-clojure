(ns propagators.runtime.boundary.terminal
  "Deliver console output requested by a terminal network.")

(defn- record-terminal-output [state request]
  (let [id (:boundary/id request)
        {:keys [source value active? premises label]} (:boundary/payload request)
        cursor [(when source (:boundary/epoch request)) value active? premises]]
    (if-let [write-line (get-in state [:runtime/options :console-writer])]
      (if (= cursor (get-in state [:terminal/printed id]))
        state
        (do
          (when active?
            (write-line {:value value :source (or label source)
                         :premises premises}))
          (assoc-in state [:terminal/printed id] cursor)))
      state)))

(defn handle-print [_services state request]
  {:state (record-terminal-output state request)})

(def handlers
  [{:boundary/port :terminal
    :boundary/kind :terminal/print
    :effect/handler-symbol 'propagators.runtime.boundary.terminal/handle-print}])
