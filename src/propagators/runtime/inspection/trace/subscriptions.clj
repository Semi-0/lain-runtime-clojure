(ns propagators.runtime.inspection.trace.subscriptions
  "External latest-result trace subscriptions."
  (:require [propagators.runtime.inspection.sequence :as sequence-trace]
            [propagators.runtime.boundary.effects :as effects]
            [propagators.runtime.inspection.trace.views :as views]
            [propagators.runtime.session.program :as program]
            [propagators.runtime.session.state :as state]
            [propagators.runtime.inspection.temperature :as temperature]
            [propagators.infra.core :as core]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.message :refer [message]]
            [propagators.infra.semantic-trace :as semantic-trace]))

(def mutate-session! state/mutate-session!)

(defonce worker-executor
  (state/daemon-executor "lain-trace-subscriptions"))

(defn handle-subscription
  [_services state boundary-request]
  (let [{trace-request :request target-id :target-id
         :keys [retained? changes-only?]} (:boundary/payload boundary-request)
        subscription-id (:boundary/id boundary-request)
        previous (get-in state [:trace/subscriptions subscription-id])]
    {:state (if (and changes-only? (= trace-request (:request previous)))
              state
              (assoc-in state [:trace/subscriptions subscription-id]
                        {:id subscription-id
                         :request trace-request
                         :target-id target-id
                         :retained? retained?
                         :changes-only? changes-only?
                         :created-epoch (:boundary/epoch boundary-request)}))}))

(defn runtime-epoch
  [state]
  (max (long (or (:program/epoch state) 0))
       (long (or (:runtime/commit-tick state) 0))))

(defn result-event
  [subscription-id target-id epoch graph]
  (event/active-event target-id subscription-id epoch graph))

(defn result-epoch
  [result]
  (:epoch result))

(defn result-graph
  [result]
  (:graph result))

(defn- stale-result?
  [state subscription-id epoch]
  (let [current (get-in state [:trace/results subscription-id])
        current-epoch (long (or (result-epoch current) Long/MIN_VALUE))]
    (<= (long epoch) current-epoch)))

(defn- unchanged-result?
  [state subscription-id graph]
  (= graph (result-graph (get-in state [:trace/results subscription-id]))))

(defn publish-result-state
  [state {:keys [subscription epoch graph]}]
  (let [subscription-id (:id subscription)]
    (cond
      (not (get-in state [:trace/subscriptions subscription-id]))
      (update state :trace/stale-results (fnil inc 0))

      (stale-result? state subscription-id epoch)
      (update state :trace/stale-results (fnil inc 0))

      (nil? graph)
      (if (= epoch (get-in state [:trace/subscriptions subscription-id :scheduled-epoch]))
        (assoc-in state [:trace/subscriptions subscription-id :pending?] true)
        state)

      (and (:changes-only? subscription) (unchanged-result? state subscription-id graph))
      (assoc-in state [:trace/results subscription-id :epoch] epoch)

      :else
      (let [trace-update (result-event subscription-id
                                       (:target-id subscription)
                                       epoch
                                       graph)
            unchanged? (unchanged-result? state subscription-id graph)
            [tasks n1] (core/eval-cells
                        [(message (:target-id subscription) trace-update)]
                        (:program/net state))
            [state' n2] (temperature/run-tasks state
                                               :propagation/trace-result
                                               tasks
                                               n1)
            n3 (program/settle-application-props n2 [])]
        (-> state'
            (assoc :program/net n3)
            (assoc-in [:trace/results subscription-id]
                      {:subscription-id subscription-id
                       :epoch epoch
                       :graph graph
                       :event trace-update})
            (update :trace/published-results (fnil inc 0))
            (cond-> unchanged?
              (update :trace/unchanged-results (fnil inc 0)))
            effects/perform-boundary-effects)))))

(defn publish-result!
  [session result]
  (mutate-session! session #(publish-result-state % result)))

(defn- subscription-snapshot
  [state subscription]
  (cond-> {:subscription subscription
           :epoch (runtime-epoch state)
           :graph (:graph state)}
    (get-in subscription [:request :modifiers :sequence?]) (assoc :journal @(:sequence/log state))
    (get-in subscription [:request :trace/view]) (assoc :network (:program/net state))))

(defn- needs-refresh?
  [state subscription]
  (let [epoch (runtime-epoch state)
        scheduled (long (or (:scheduled-epoch subscription) Long/MIN_VALUE))]
    (or (:pending? subscription)
        (and (< scheduled epoch)
             (or (get-in subscription [:request :modifiers :sequence?])
                 (not (:retained? subscription))
                 (nil? (:scheduled-epoch subscription)))))))

(defn- mark-scheduled
  [state subscription]
  (update-in state [:trace/subscriptions (:id subscription)]
             #(-> %
                  (assoc :scheduled-epoch (runtime-epoch state))
                  (dissoc :pending?))))

(defn- schedule-snapshots-state
  [state]
  (let [subscriptions (vals (:trace/subscriptions state))
        pending (filter #(needs-refresh? state %) subscriptions)]
    [(reduce mark-scheduled state pending)
     (mapv #(subscription-snapshot state %) pending)]))

(defn- compute-result
  [{:keys [subscription epoch graph network journal]}]
  (let [request (:request subscription)]
    {:subscription subscription
     :epoch epoch
     :graph (if (:trace/view request)
              (cond-> (views/observe network graph request)
                journal (sequence-trace/project journal))
              (semantic-trace/trace-graph graph request))}))

(defn schedule-refreshes!
  [session]
  (let [snapshots (atom [])]
    (mutate-session!
     session
     (fn [state]
       (let [[state' snapshots'] (schedule-snapshots-state state)]
         (reset! snapshots snapshots')
         state')))
    (doseq [snapshot @snapshots]
      (.submit worker-executor
               ^Runnable
                 (fn []
                   (try
                     (publish-result! session (compute-result snapshot))
                     (catch Throwable t
                       (state/record-runtime-error!
                        session
                        {:phase :trace/subscription}
                        t))))))
    (count @snapshots)))

(defn refresh-now!
  [session]
  (let [snapshots (atom [])]
    (mutate-session!
     session
     (fn [state]
       (let [[state' snapshots'] (schedule-snapshots-state state)]
         (reset! snapshots snapshots')
         state')))
    (doseq [snapshot @snapshots]
      (try
        (publish-result! session (compute-result snapshot))
        (catch Throwable t
          (state/record-runtime-error!
           session
           {:phase :trace/subscription}
           t))))
    (count @snapshots)))
