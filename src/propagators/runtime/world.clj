(ns propagators.runtime.world
  "Pure branches of a settled runtime program."
  (:refer-clojure :exclude [extend])
  (:require [propagators.compiler.model.env :as env]
            [propagators.infra.cells.cell :as cell]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.tms.core :as tms]
            [propagators.infra.graph :as graph]
            [propagators.infra.ids :as ids]
            [propagators.infra.network :as net]
            [propagators.runtime.boundary.effects :as boundary]
            [propagators.runtime.session.input :as input]
            [propagators.runtime.world.source :as source]))

(deftype World [network environment lineage staged?])

(defn world? [x] (instance? World x))

(defn- checked-world [world]
  (when-not (world? world)
    (throw (ex-info "Expected a world snapshot" {})))
  world)

(defn- snapshot [{:keys [program/net program/env]} staged?]
  (when-not (and (net/network? net) (ids/node-id? env))
    (throw (ex-info "Load a program before capturing a world" {})))
  (World. net env {:id (random-uuid) :action {:op :initial} :parent nil} staged?))

(defn capture
  "Capture the current settled program without retaining the live session."
  [session]
  (snapshot @session false))

(defn speculative
  "Private branch of a settled state. Requests stay in its immutable outbox.
  Only replaying accepted inputs on the live network can deliver effects."
  [state]
  (snapshot state true))

(defn lineage
  "Read branch IDs and actions without retaining any network snapshots."
  [world]
  (.-lineage ^World (checked-world world)))

(defn- cell-id [^World world target]
  (let [network (.-network world)
        id (cond
             (ids/node-id? target) target
             (symbol? target) (env/resolve-binding-id network (.-environment world) target)
             (and (string? target) (seq target))
             (env/resolve-binding-id network (.-environment world) (symbol target)))]
    (when (cell/cell? (get (net/net-env network) id))
      id)))

(defn- resolve-cell [world target]
  (or (cell-id (checked-world world) target)
      (throw (ex-info "Unknown world cell" {:target target}))))

(defn- open-cell? [network id]
  (value/nothing? (net/network-cell-content network id)))

(defn observe
  "Read a cell by name or node ID with its active support and premise states."
  [^World world target]
  (let [id (resolve-cell world target)
        network (.-network world)
        content (net/network-cell-content network id)
        projection (net/network-cell-strongest network id)
        base (event/current (tms/distributed-base-value projection))
        inherited (event/supports base)
        view (tms/tms-view (tms/distributed-slots content))]
    {:cell id
     :value base
     :status (cond
               (value/contradiction? base) :contradiction
               (not (value/nothing? base)) :ready
               (seq (:tms/inactive-claims view)) :stale
               :else :pending)
     :open? (open-cell? network id)
     :evidence (into (set (map #(dissoc % :support/epoch) inherited))
                     (map tms/support-data) (tms/distributed-supports content))
     :versions (into (set (for [{:support/keys [premise epoch]} inherited :when (some? epoch)]
                            {:tms/premise premise :tms/epoch epoch :tms/active? true}))
                     (map tms/premise-state-data) (vals (:tms/premises view)))}))

(defn inspect
  "Read a world cell and its neighboring propagator IDs."
  [^World world target]
  (let [{:keys [cell] :as observation} (observe world target)
        node (get (net/net-graph (.-network world)) cell)]
    (assoc observation
           :node/inputs (or (graph/node-input-ids node) #{})
           :node/outputs (or (graph/node-output-ids node) #{}))))

(defn tell
  "Construct a scalar input action for a named cell or node ID."
  [target value]
  {:op :tell :cell target :value value})

(defn- scalar? [v]
  (and (or (number? v) (string? v) (boolean? v) (keyword? v) (symbol? v))
       (not (value/unusable? v))))

(defn- normalized-action [world {:keys [op cell value] :as action}]
  (case op
    :spawn (when (= {:op :spawn} action) action)
    :tell (when (and (= action (tell cell value)) (scalar? value))
            (when-let [id (cell-id world cell)]
              (tell id value)))
    nil))

(defn- action-plan [world action]
  (if-let [action (normalized-action world action)]
    {:action action}
    (source/action-data #(cell-id world %) action)))

(defn- checked-plan [world action]
  (try
    (action-plan (checked-world world) action)
    (catch IllegalArgumentException _ nil)
    (catch clojure.lang.ExceptionInfo _ nil)))

(defn valid-action?
  "Check the action vocabulary and the availability of its target."
  [world action]
  (some? (checked-plan world action)))

(defn possible?
  "Check the action and its input preconditions without propagating it."
  [world action]
  (let [^World world (checked-world world)]
    (boolean
     (when-let [{:keys [op cell]} (:action (checked-plan world action))]
       (or (not= op :tell) (open-cell? (.-network world) cell))))))

(defn- outbox-content [network]
  (when (contains? (net/net-env network) (boundary/boundary-outbox-id))
    (net/network-cell-content network (boundary/boundary-outbox-id))))

(defn- reject-boundary-requests [network settled]
  (when-not (= (outbox-content network) (outbox-content settled))
    (let [prior (set (boundary/outbox-effects network))
          requests (remove prior (boundary/outbox-effects settled))]
      (throw (ex-info "A world action cannot send runtime boundary requests"
                      {:requests (mapv :boundary/kind requests)}))))
  settled)

(defn tell-update [{:keys [cell value]}]
  {:cell-id cell :update (tms/distributed-input-update
                          [::claim cell] value [::input cell] 1 cell)})

(defn- tell-network [^World world step]
  (let [network (.-network world)
        settled (:program/net
                 (input/apply-program-updates {:program/net network
                                               :program/env (.-environment world)}
                                              [(tell-update step)]))]
    (if (.-staged? world) settled (reject-boundary-requests network settled))))

(defn- install-source [^World world plan]
  (let [network (.-network world)
        installed (source/install network (.-environment world) plan #(cell-id world %))]
    (reject-boundary-requests network (:network installed))
    installed))

(defn extend
  "Settle an action in a child world."
  [world action]
  (let [^World world (checked-world world)
        plan (action-plan world action)
        {:keys [op cell value] :as step} (:action plan)
        network (.-network world)
        environment (.-environment world)]
    (when-not step
      (throw (ex-info "Invalid world action" {:op (:op action)})))
    (when (and (= op :tell) (not (open-cell? network cell)))
      (throw (ex-info "A world tell requires an open cell" {:cell cell})))
    (let [{:keys [network environment]}
          (case op
            :tell {:network (tell-network world step) :environment environment}
            :spawn {:network network :environment environment}
            (install-source world plan))]
      (World. network environment
              {:id (random-uuid) :action step :parent (.-lineage world)} (.-staged? world)))))

(defn spawn [world]
  (extend world {:op :spawn}))

(defn definition-action [op name expression]
  (source/definition op name expression))

(defn diff
  "Return the actions from an ancestor to a descendant."
  [ancestor descendant]
  (let [id (:id (lineage ancestor))]
    (loop [tip (lineage descendant)
           path ()]
      (cond
        (nil? tip) (throw (ex-info "Unrelated worlds" {}))
        (= id (:id tip)) (vec path)
        :else (recur (:parent tip) (conj path (:action tip)))))))

(defn sources [world]
  (->> (iterate :parent (lineage world))
       (take-while some?)
       (keep #(get-in % [:action :source]))
       reverse
       vec))

(defn bindings [world]
  (vec (distinct (mapcat #(source/definition-names (source/forms %)) (sources world)))))

(defn ^:no-doc action-bindings [action]
  (when-let [source (:source action)]
    (source/definition-names (source/forms source))))

(defn evaluate
  "Evaluate source in a disposable lexical frame and project a scalar."
  [world text]
  (let [forms (source/forms text)
        {:keys [network cell]}
        (install-source (checked-world world) {:action {:op :evaluate :source text}
                                               :forms forms :names (source/definition-names forms)})
        result (-> (net/network-cell-strongest network cell) tms/distributed-base-value)]
    (when-not (scalar? result)
      (throw (ex-info "Expected a settled scalar world projection" {})))
    result))

(defn once-content
  "Return a disposable tell's native supported scalar for propagation."
  [world action target]
  (when-not (= :tell (:op action))
    (throw (ex-info "Disposable worlds take a tell action" {})))
  (let [^World branch (extend world action)
        id (resolve-cell branch target)
        result (net/network-cell-strongest (.-network branch) id)]
    (when-not (scalar? (tms/distributed-base-value result))
      (throw (ex-info "Expected a settled scalar world projection" {})))
    (or (tms/distributed-forward-update result) result)))

(defn ^:no-doc new-conflict? [^World before ^World after]
  (let [before (.-network before)
        after (.-network after)
        original-cells (net/net-env before)]
    (boolean
     (some (fn [[id entry]]
             (when (and (cell/cell? entry)
                        (not (identical? (get original-cells id) entry)))
               (let [v #(-> %
                            (net/network-cell-strongest id)
                            tms/distributed-base-value)]
                 (and (value/contradiction? (v after))
                      (or (not (contains? original-cells id))
                          (not (value/contradiction? (v before))))))))
           (net/net-env after)))))
