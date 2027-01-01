(ns propagators.runtime.inspection.trace.high-level
  "Source-level dataflow over the committed application and definition topology."
  (:require [propagators.compiler.lowering.application :as application]
            [propagators.compiler.lowering.list-interface :as list-interface]
            [propagators.compiler.model.closure-value :as closure]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.graph :as graph]
            [propagators.infra.gur.flat :as gur]
            [propagators.infra.network :as net]
            [propagators.infra.propagator :as prop]
            [propagators.infra.relationship :as relationship]
            [propagators.infra.relationship-observer :as observer]
            [propagators.infra.semantic-trace :as trace]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.inspection.semantic-support :as support]))

(defn- definitions [network roots]
  (let [g (net/net-graph network)]
    (for [[_ id] roots
          :let [entry (net/network-env-lookup network id)
                tag (when (prop/prop? entry) (prop/prop-name entry))]
          :when (and (vector? tag) (= :compiler-2/definition (first tag)))
          input (graph/node-input-ids (get g id))
          output (graph/node-output-ids (get g id))]
      [input output])))

(defn- definition-aliases [bindings links]
  ;; Only an anonymous, uniquely bound expression can assume its binding's
  ;; name. Named aliases and shared producers keep their distinct connections.
  (into {}
        (keep (fn [[source targets]]
                (when (and (not (contains? bindings source)) (= 1 (count targets)))
                  (first targets))))
        (group-by first links)))

(defn- boundary-input? [network {:keys [id result-id]}]
  ;; An effect can expose a writable input as its expression result. Detect
  ;; this from the installed port direction, independently of the library.
  (let [g (net/net-graph network)
        children (relationship/children (net/net-relationship network) [[:outer] id])]
    (some (fn [[_ child]]
            (let [node (get g child)]
              (and (contains? (graph/node-input-ids node) result-id)
                   (contains? (graph/node-output-ids node) (ids/boundary-outbox-id)))))
          children)))

(defn- cell-label [network names id]
  (or (get names id)
      (let [v (net/network-cell-strongest network id)
            declaration (application/callable-declaration v)]
        (cond
          (and (not (value/unusable? v)) (support/simple-cell-value? v))
          (if (symbol? v) (str "'" v) (pr-str v))

          (closure/closure-info? declaration)
          (str "network " (pr-str (closure/closure-inputs declaration)))

          :else "cell"))))

(defn- list-entries [network start]
  ;; The compiler can lower a list straight to linked slots without an
  ;; application. Read the slot IDs so clocks need not have fired yet.
  (loop [id start, seen #{}, entries []]
    (when-not (seen id)
      (case (list-interface/list-shape network id)
        :cons (recur (obj/existing-slot-cell-id network :cdr id)
                     (conj seen id)
                     (conj entries (obj/existing-slot-cell-id network :car id)))
        :empty entries
        nil))))

(defn- list-operations [network inputs]
  (for [id inputs
        :let [members (list-entries network id)]
        :when (seq members)]
    {:id [:list id] :label 'list :argument-ids members :result-id id}))

(defn- active-guards [network roots]
  ;; A committed 'when' binds the condition cell and owns its installed
  ;; branch. Only lift the immediate source calls in that branch.
  (let [declared (get (net/network-dict-entry network gur/name-bindings-key) gur/when-scope)
        relationships (net/net-relationship network)
        children #(relationship/children relationships %)]
    (into {}
          (for [[key condition] declared
                :when (and (vector? key) (= :compiler-2/conditional (first key))
                           (= :body (nth key 3 nil)))
                :let [guard (gur/stable-node-id [:when key :prop])]
                :when (contains? roots [[:outer] guard])
                branch (children [[:outer] guard])
                [_ child] (children branch)]
            [child {:id guard :condition condition}]))))

(defn- configure-stage [names factories stage]
  (let [operator (:operator-id stage)
        factory (factories operator)]
    (cond
      (and factory (names operator))
      (-> stage
          (assoc :label (str "call " (names operator)))
          (update :argument-ids conj operator))

      factory
      (-> stage
          (assoc :label (:label factory))
          (update :argument-ids into (:argument-ids factory)))

      :else stage)))

(defn- operations [roots guards names aliases apps]
  ;; A pipe installs applications in its own invocation context. Retain the
  ;; actual stage identities and ports, excluding calls inside stage bodies.
  (let [calls (for [{:keys [id] :as app} apps
                    :when (or (contains? roots [[:outer] id]) (guards id))]
                (assoc app :guard (guards id)))
        pipes (filter #(= '|> (:label %)) calls)
        by-context (into {} (map (juxt :context-id identity)) pipes)
        stage-calls (for [app apps
                          :let [pipe (by-context (:context-id app))]
                          :when (and pipe (some #{(:operator-id app)} (rest (:argument-ids pipe))))]
                      (assoc app :guard (:guard pipe)))
        stage-ids (set (map :operator-id stage-calls))
        canonical #(get aliases % %)
        factories (into {} (map (juxt #(canonical (:result-id %)) identity)) calls)
        factory? #(and (stage-ids (:result-id %)) (not (names (:result-id %))))
        regular (remove #(or (and (= '|> (:label %)) (next (:argument-ids %)))
                             (factory? %))
                        calls)]
    (concat regular (map #(configure-stage names factories %) stage-calls))))

(defn- wiring [{:keys [label argument-ids result-id]}]
  (let [[a b] argument-ids]
    (case label
      |> [[a result-id]]
      -> [[a b]]
      <-> [[a b] [b a]]
      nil)))

(defn- operation-edges [network {:keys [id argument-ids result-id guard] :as op}]
  (or (wiring op)
      (let [inputs (remove #{result-id} argument-ids)
            port (if (boundary-input? network op) [result-id id] [id result-id])]
        (cond-> (conj (mapv #(vector % id) inputs) port)
          guard (conj [(:condition guard) (:id guard)] [(:id guard) id])))))

(defn- contract [edges aliases]
  (let [canonical #(get aliases % %)]
    (into []
          (comp (map (fn [[from to]] [(canonical from) (canonical to)]))
                (remove (fn [[a b]] (= a b)))
                (distinct))
          edges)))

(defn- hide-intermediates [edges names operators source]
  (let [in (group-by second edges)
        out (group-by first edges)
        private? #(not (or (names %) (operators %) (= % source)))
        shortcuts (into {}
                        (for [[cell [[_ target] :as outgoing]] out
                              :when (and (private? cell) (operators target)
                                         (= 1 (count outgoing)) (= 1 (count (in cell))))]
                          [cell target]))]
    (contract (remove (fn [[from to]]
                        (and (operators from) (private? to) (empty? (out to))))
                      edges)
              shortcuts)))

(defn sample
  "Retain the connected, projected source graph at one actual runtime cell."
  [network source bindings apps]
  (let [roots (observer/root-node-keys network)
        links (definitions network roots)
        aliases (definition-aliases bindings links)
        canonical #(get aliases % %)
        guards (active-guards network roots)
        calls (operations roots guards bindings aliases apps)
        outputs (set (map (comp canonical :result-id) calls))
        inputs (into #{source} (mapcat :argument-ids) calls)
        lists (list-operations network (remove outputs (set (map canonical inputs))))
        calls (concat calls lists)
        guard-labels (into {} (map (fn [{:keys [id]}] [id "when ready"])) (vals guards))
        operators (into guard-labels (map (juxt :id :label)) (remove wiring calls))
        edges (contract (concat links (mapcat #(operation-edges network %) calls)) aliases)
        source (canonical source)
        edges (hide-intermediates edges bindings operators source)
        selected (into #{source} cat edges)
        label #(or (operators %) (cell-label network bindings %))
        kind #(if (operators %) :propagator :cell)]
    (trace/trace-graph {:nodes (into {} (map (juxt identity label)) selected)
                        :node-kinds (into {} (map (juxt identity kind)) selected)
                        :edges edges}
                       {:direction :both :node source})))
