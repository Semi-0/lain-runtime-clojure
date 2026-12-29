(ns propagators.runtime.clock-test
  "Runtime clock event and premise contracts."
  (:require [clojure.test :refer [deftest is]]
            [propagators.runtime.session.clock :as clock]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.tms.distributed :as tms]
            [propagators.infra.ids :as ids]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]))

(deftest clock-update-is-a-source-aware-event
  (let [subscription {:clock/id :clock-a :clock/target-id :out}
        update (clock/clock-update subscription 7 123456)]
    (is (event/event-fact? update))
    (is (= :out (event/input-id update)))
    (is (= :clock-a (event/source update)))
    (is (= 7 (event/timestamp update)))
    (is (= 123456 (event/event-value update)))))

(deftest retracted-premise-disables-clock-subscription
  (let [state-id (ids/new-node-id)
        premise-id :clock-test/premise
        context {:premise/id premise-id
                 :premise/state-cell state-id}
        subscription {:clock/id :clock-test/subscription
                      :clock/target-id (ids/new-node-id)
                      :clock/contexts [context]}
        active-net
        (-> net/empty-net
            (nb/install-cell state-id)
            (nb/seed-cell
             state-id
             (tms/distributed-premise-update premise-id 0 true)))
        retracted-net
        (nb/seed-cell
         active-net state-id
         (tms/distributed-premise-update premise-id 1 false))]
    (is (true? (clock/subscription-active?
                {:program/net active-net} subscription)))
    (is (false? (clock/subscription-active?
                 {:program/net retracted-net} subscription)))))
