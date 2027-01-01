(ns propagators.runtime.world.language
  "Settle an opt-in Lain world program before publishing its root snapshot."
  (:require [clojure.java.io :as io]
            [propagators.compiler.compiler.basis :as basis]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.cells.value :as value]
            [propagators.infra.experimental.visualization.data :as data]
            [propagators.infra.ids :as ids]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.runtime :as runtime]
            [propagators.runtime.ids :as runtime-ids]
            [propagators.runtime.session.extension :as extension]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.runtime.session.input :as input]
            [propagators.runtime.session.state :as state]
            [propagators.runtime.situation :as situation]
            [propagators.runtime.world :as world]))

(def ^:private root-id (runtime-ids/stable-node-id :world :root))

(defn- strongest [network id]
  (data/payload (net/network-cell-strongest network id)))

(defn- node-operator [name arity f]
  (operator/propagator-operator
   {:name name
    :input-selector (fn [args _ _]
                      (when-not (= arity (count args))
                        (throw (ex-info "Wrong number of world API arguments"
                                        {:operator name :expected arity :actual (count args)})))
                      args)
    :activate (fn [network inputs [out] _]
                (let [result (f network inputs)]
                  (when-not (value/nothing? result)
                    [(message out result)])))}))

(defn- snapshot-operator [name f]
  (let [activate (operator/operator-activate (basis/primitive-operator f))]
    (operator/propagator-operator
     {:name name
      :activate (fn [network inputs [out] context]
                  ;; A settled call owns its snapshot handle. Repeated activation
                  ;; during settlement must not merge fresh branch identities.
                  (when (value/nothing? (strongest network out))
                    (activate network context inputs out)))})))

(defn- tell-port [network [id input]]
  (let [v (strongest network input)]
    (if (value/unusable? v) value/nothing (world/tell id v))))

(defn- target-operator [name arity f]
  (node-operator name arity
                 (fn [network inputs]
                   (let [args (mapv #(strongest network %) (pop (vec inputs)))
                         id (last inputs)
                         target (strongest network id)]
                     (if (some value/unusable? args)
                       value/nothing
                       (apply f (conj args (if (or (ids/node-id? target)
                                                  (symbol? target) (string? target))
                                            target id))))))))

(defn- historical-action [action]
  (if (= {:op :initial} action) :initial action))

(defn- lineage [w]
  (let [lineage (if (world/world? w) (world/lineage w) w)]
    (-> lineage
        (update :action historical-action)
        (update :parent #(or % 'none)))))

(defn- host-action [action]
  (if (and (map? action) (symbol? (:op action)))
    (update action :op keyword)
    action))

(defn- record-value [& fields]
  (when (odd? (count fields))
    (throw (ex-info "data:record expects field/value pairs" {})))
  (into {} (map (fn [[key value]] [(keyword key) value])) (partition 2 fields)))

(defn- bindings []
  (into [['world:root (env/cell-binding root-id)]
         ['observe (env/cell-binding (runtime-ids/stable-node-id :world :observe))]
         ['tell (node-operator 'tell 2 tell-port)]
         ['cell:reference (node-operator 'cell:reference 1 (fn [_ [id]] id))]
         ['world:observe (target-operator 'world:observe 2 world/observe)]
         ['world:inspect (target-operator 'world:inspect 2 world/inspect)]
         ['world:once (target-operator 'world:once 3 #(world/once-content %1 (host-action %2) %3))]
         ['world:extend (snapshot-operator 'world:extend #(world/extend %1 (host-action %2)))]
         ['world:join (snapshot-operator 'world:join situation/join-worlds)]
         ['situation:initial (snapshot-operator 'situation:initial situation/initial)]
         ['situation:child (snapshot-operator 'situation:child #(situation/extend %1 (host-action %2)))]
         ['situation:replay (snapshot-operator 'situation:replay #(situation/replay %1 (mapv host-action %2)))]
         ['situation:join (snapshot-operator 'situation:join situation/join)]]
        (map (fn [[sym f]] [sym (basis/primitive-operator f)]))
        [['world:lineage lineage]
         ['world:action? #(world/valid-action? %1 (host-action %2))]
         ['world:evaluate world/evaluate]
         ['world:diff world/diff]
         ['world:source world/sources]
         ['world:bindings #(mapv str (world/bindings %))]
         ['define-action #(world/definition-action :define %1 %2)]
         ['rewrite-action #(world/definition-action :rewrite %1 %2)]
         ['situation:world situation/world-of]
         ['situation:parent #(or (situation/parent %) 'none)]
         ['situation:action #(historical-action (situation/action %))]
         ['situation:actions situation/actions]
         ['situation:possible? #(situation/possible? %1 (host-action %2))]
         ['situation:root-id situation/root-id]
         ['situation:failure? situation/failure?]
         ['data:get #(get %1 (if (symbol? %2) (keyword %2) %2) 'none)]
         ['data:record record-value]
         ['data:vector vector]
         ['data:add conj]
         ['data:count count]
         ['data:equal? =]
         ['data:empty? empty?]
         ['data:first first]
         ['data:rest #(vec (rest %))]
         ['data:reverse #(vec (reverse %))]]))

(defn prepare!
  "Install the opt-in world library before loading its consumers."
  [session]
  (when-not (get-in @session [:session/extensions :lain/world])
    (runtime/install-session-extension!
     session (extension/extension-bundle {:id :lain/world :bindings (bindings) :effects []})
     {:outbox-id (runtime-ids/boundary-outbox-id)})
    (doseq [resource ["world.lain" "situation.lain"]]
      (loader/load-source! session (slurp (io/resource (str "propagators/runtime/world/" resource))))))
  session)

(defn publish!
  "Sample after declarations settle and keep the root fixed for this session."
  [session]
  (state/mutate-session!
   session
   (fn [state]
     (when-not (value/nothing? (strongest (:program/net state) root-id))
       (throw (ex-info "A world session already has a root snapshot" {})))
     (-> state
         (input/apply-program-updates [{:cell-id root-id :update (world/capture session)}])
         input/runtime-cycle-for-input))))

(defn publish-when-requested! [session]
  (let [n (:program/net @session)]
    (when (and (seq (:outputs (get (net/net-graph n) root-id)))
               (value/nothing? (strongest n root-id)))
      (publish! session))))
