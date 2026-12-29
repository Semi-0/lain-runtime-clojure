(ns propagators.runtime.boundary.terminal
  "Terminal handlers for requests declared by the program network."
  (:require [propagators.infra.datastructures.tms.distributed :as tms]
            [propagators.infra.network-builder :as nb]
            [propagators.runtime.session.state :as state]))

(defn set-clock-premise [state name active?]
  (let [cell (state/stable-node-id :terminal/premise name)
        epoch (inc (get-in state [:terminal/premises name :epoch] -1))]
    (-> state
        (update :program/net #(-> % (nb/ensure-cell cell)
                                 (nb/seed-cell cell (tms/distributed-premise-update name epoch active?))))
        (assoc-in [:terminal/premises name] {:epoch epoch :active? active?}))))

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

(defn- record-clock-subscription
  [state request]
  (let [subscription-id (:boundary/id request)
        target-id (get-in request [:boundary/target :cell-id])
        {:keys [interval-ms contexts label premises]} (:boundary/payload request)
        subscriptions (:clock/subscriptions state)
        existing (get subscriptions subscription-id)
        used (set (map :clock/label (vals (dissoc subscriptions subscription-id))))
        label (or label (:clock/label existing)
                  (first (remove used (map #(keyword (str "clock-" %)) (iterate inc 1)))))
        _ (when (contains? used label)
            (throw (ex-info "Clock labels must be distinct" {:label label})))
        default-premise (keyword (namespace label) (str (name label) "-enabled"))
        premises (vec (distinct (cons default-premise premises)))
        state (reduce (fn [s name]
                        (if (contains? (:terminal/premises s) name) s
                            (set-clock-premise s name true))) state premises)
        contexts (into (vec contexts)
                       (map (fn [name] {:premise/id name
                                        :premise/state-cell (state/stable-node-id :terminal/premise name)}))
                       premises)]
    (assoc-in state [:clock/subscriptions subscription-id]
              {:clock/id subscription-id
               :clock/source-id subscription-id
               :clock/target-id target-id
               :clock/interval-ms interval-ms
               :clock/contexts (vec contexts)
               :clock/request request
               :clock/label label :clock/premises premises})))

(defn handle-print [_services state request]
  {:state (record-terminal-output state request)})

(defn handle-clock-subscription [_services state request]
  {:state (record-clock-subscription state request)})

(def handlers
  [{:boundary/port :terminal
    :boundary/kind :terminal/print
    :effect/handler-symbol 'propagators.runtime.boundary.terminal/handle-print}
   {:boundary/port :clock
    :boundary/kind :clock/subscribe
    :effect/handler-symbol 'propagators.runtime.boundary.terminal/handle-clock-subscription}])
