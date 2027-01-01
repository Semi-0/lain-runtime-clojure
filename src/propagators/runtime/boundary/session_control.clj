(ns propagators.runtime.boundary.session-control
  "Queue program control requests for the terminal after propagation.")

(defn handle-control [_services state request]
  (let [id (:boundary/id request)]
    {:state (if (contains? (:terminal/seen-controls state) id)
              state
              (-> state
                  (update :terminal/seen-controls (fnil conj #{}) id)
                  (update :terminal/pending-controls (fnil conj []) (:boundary/payload request))))}))

(def handlers
  [{:boundary/port :session
    :boundary/kind :session/control
    :effect/handler-symbol 'propagators.runtime.boundary.session-control/handle-control}])

(defn take-requests! [session]
  (locking session
    (when-let [pending (:terminal/pending-controls @session)]
      (swap! session dissoc :terminal/pending-controls)
      pending)))
