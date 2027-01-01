(ns propagators.runtime.boundary.session-control
  "Answer inspection requests after propagation and queue terminal commands."
  (:require [propagators.runtime.inspection.operators :as operators]
            [propagators.runtime.session.input :as input]))

(defn handle-control [_services state request]
  (let [id (:boundary/id request)
        payload (:boundary/payload request)]
    {:state
     (if (contains? (:terminal/seen-controls state) id)
       state
       (let [seen (update state :terminal/seen-controls (fnil conj #{}) id)]
         (if (= :undefined (:command payload))
           ;; Deliver a single settled snapshot through the application's output.
           (-> seen
               (input/apply-program-updates [{:cell-id (:reply payload)
                                              :update (operators/unresolved state)}])
               input/perform-boundary-effects)
           (update seen :terminal/pending-controls (fnil conj []) payload))))}))

(def handlers
  [{:boundary/port :session
    :boundary/kind :session/control
    :effect/handler-symbol 'propagators.runtime.boundary.session-control/handle-control}])

(defn take-requests! [session]
  (locking session
    (when-let [pending (:terminal/pending-controls @session)]
      (swap! session dissoc :terminal/pending-controls)
      pending)))
