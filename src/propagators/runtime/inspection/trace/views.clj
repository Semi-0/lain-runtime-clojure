(ns propagators.runtime.inspection.trace.views
  "Retained graph observations and projections for the split runtime."
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [propagators.compiler.experimental.visualization.observation :as observation]
            [propagators.compiler.lowering.application :as application]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.compiler.relationship-dataflow :as dataflow]
            [propagators.infra.cells.value :as value]
            [propagators.infra.experimental.visualization.data :as data]
            [propagators.infra.graph :as graph]
            [propagators.infra.ids :as ids]
            [propagators.infra.network :as net]
            [propagators.infra.propagator :as prop]
            [propagators.infra.relationship-observer :as observer]
            [propagators.infra.semantic-trace :as trace]
            [propagators.runtime.inspection.semantic-graph :as semantic]
            [propagators.runtime.inspection.trace.high-level :as high-level]))

(defn- reachable [starts neighbors]
  (loop [pending (vec starts) seen #{}]
    (if-let [node (peek pending)]
      (if (seen node)
        (recur (pop pending) seen)
        (recur (into (pop pending) (neighbors node)) (conj seen node)))
      seen)))

(defn- application-name [network app]
  (-> (net/network-cell-strongest network (:operator-id app))
      data/payload application/callable-declaration operator/operator-name))

(defn- observation-label? [label]
  (let [label (str (if (vector? label) (first label) label))]
    (or (#{"observe" "trace" "trace-target" "history" "call-graph" "visualize" "console:out"} label)
        (some #(str/starts-with? label %)
              ["trace:" "tracer:" "modifier:" "[trace:" "[tracer:"]))))

(defn- propagator-name [network id]
  (let [entry (net/network-env-lookup network id)]
    (when (prop/prop? entry) (prop/prop-name entry))))

(defn- wiring-propagator? [name]
  (let [tag (if (vector? name) (first name) name)]
    (and (keyword? tag)
         (or (= "lexical-access" (namespace tag))
             (#{:compiler-2/operator-declaration :compiler-2/closure-declaration}
              tag)))))

(defn- application-index [network]
  (into {}
        (map (fn [app] [(observation/application-propagator app)
                        (application-name network app)]))
        (application/application-topologies network)))

(defn- roots [network root]
  (let [top-level (observer/root-node-keys network)
        apps (application-index network)
        g (net/net-graph network)
        allowed? (fn [id]
                   (and (contains? top-level [[:outer] id])
                        (not (wiring-propagator? (propagator-name network id)))
                        (not (observation-label? (get apps id)))))
        neighbors (fn [id]
                    (let [node (get g id)]
                      (filter allowed? (into (graph/node-input-ids node)
                                             (graph/node-output-ids node)))))]
    (observer/snapshot network (map #(vector [:outer] %)
                                    (reachable (filter allowed? [root]) neighbors)))))

(defn- nearest-call [network root]
  (let [apps (application-index network)
        g (net/net-graph network)]
    (loop [frontier #{root} seen #{}]
      (let [calls (into #{}
                        (filter (fn [id]
                                  (let [name (get apps id)]
                                    (and (contains? apps id)
                                         (not (#{'-> '<->} name))
                                         (not (observation-label? name))))))
                        frontier)]
        (cond
          (= 1 (count calls)) [[:outer] (first calls)]
          (seq calls) (throw (ex-info "Child trace has multiple producing calls" {:calls calls}))
          (empty? frontier) nil
          :else (let [visited (into seen frontier)]
                  (recur (into #{}
                               (comp (remove #(wiring-propagator? (propagator-name network %)))
                                     (mapcat #(graph/node-input-ids (get g %)))
                                     (remove visited))
                               frontier)
                         visited)))))))

(defn- children [network root]
  (let [candidate (data/payload (net/network-cell-strongest network root))
        parent (if (data/reference? candidate)
                 (when (empty? (:source/slots candidate))
                   [(:source/path candidate) (:source/cell candidate)])
                 (nearest-call network root))]
    (cond
      (prop/prop? (observer/node-entry network parent))
      [parent (observer/snapshot network ((observer/child-node-keys parent) network))]

      (value/nothing? candidate) nil

      :else (throw (ex-info "No application produces the selected cell"
                            {:root root :reference (when (data/reference? candidate) candidate)})))))

(defn- visible-graph [graph nodes edges]
  (-> (reduce (fn [result field] (update result field select-keys nodes))
              graph [:nodes :node-kinds :values :node-ui :expansions])
      (update :node-aliases (fn [aliases]
                              (into {} (keep (fn [[id targets]]
                                               (let [kept (set/intersection nodes targets)]
                                                 (when (seq kept) [id kept]))))
                                    aliases)))
      (assoc :edges (vec edges))))

(defn- caller-view [graph seeds]
  (when-not (seq seeds)
    (throw (ex-info "Caller views require a rooted trace" {})))
  (let [survivors (into #{} (remove (fn [id] (observation-label? (get-in graph [:nodes id]))))
                        (keys (:nodes graph)))
        edges (filter (fn [[a b]] (and (survivors a) (survivors b))) (:edges graph))
        caller (visible-graph graph survivors edges)]
    (apply trace/graph-union
           (map #(trace/trace-graph caller (assoc % :direction :both)) seeds))))

(defn- boundary [nodes selector]
  (if (contains? nodes selector)
    selector
    (let [matches (keep (fn [[id label]] (when (= (str selector) (str label)) id)) nodes)]
      (case (count matches)
        1 (first matches)
        0 (throw (ex-info "Trace boundary is absent" {:boundary selector}))
        (throw (ex-info "Trace boundary is ambiguous" {:boundary selector :matches (set matches)}))))))

(defn- boundary-edges [edges boundaries]
  (let [outgoing (group-by first edges)
        targets (fn [node] (map second (get outgoing node)))]
    (for [source (sort-by pr-str boundaries)
          target (sort-by pr-str
                         (set/intersection boundaries
                                           (reachable (targets source)
                                                      #(when-not (boundaries %) (targets %)))))]
      [source target])))

(defn- captured-values [captured]
  (into {}
        (keep (fn [[id v]]
                (let [base (data/payload v)]
                  (when-not (value/unusable? base)
                    [id (if (or (string? base) (number? base) (boolean? base)
                                (keyword? base) (symbol? base))
                          base
                          (semantic/display-cell-value base))]))))
        captured))

(defn- project [graph seeds {:keys [caller? with-values? high-level? selectors]}]
  (let [graph (cond-> graph
                caller? (caller-view seeds)
                (not with-values?) (assoc :values {})
                with-values?
                (-> (assoc :trace/show-values? true)
                    (update :values captured-values)))]
    (if (some? selectors)
      (let [selected (if (seq (:nodes graph))
                       (into #{} (map #(boundary (:nodes graph) %)) selectors)
                       #{})
            edges (if high-level?
                    (boundary-edges (:edges graph) selected)
                    (filter (fn [[a b]] (and (selected a) (selected b))) (:edges graph)))]
        (visible-graph graph selected edges))
      (visible-graph graph (set (keys (:nodes graph))) (:edges graph)))))

(defn- semantic-sample [network graph request]
  (let [root (:source request)
        topology (net/net-graph network)
        definition-inputs (for [producer (graph/node-input-ids (get topology root))
                                :let [name (propagator-name network producer)]
                                :when (and (vector? name) (= :compiler-2/definition (first name)))
                                input (graph/node-input-ids (get topology producer))]
                            input)
        sources (into [root] definition-inputs)
        aliases (into #{} (mapcat #(get-in graph [:node-aliases %])) sources)
        rooted (trace/trace-graph (assoc-in graph [:node-aliases root] aliases) request)
        values (reduce (fn [captured id]
                         (let [v (net/network-cell-strongest network id)
                               label (semantic/display-cell-value v)]
                           (if label
                             (reduce (fn [values node] (assoc values node label))
                                     captured (get-in rooted [:node-aliases id]))
                             captured)))
                       (:values rooted) (keys (:node-aliases rooted)))]
    (assoc rooted :values values)))

(defn- high-level-sample [network source]
  (let [bindings (env/binding-names network)
        calls (for [app (application/application-topologies network)
                    :let [name (application-name network app)
                          label (or (bindings (:operator-id app)) name "call network")]
                    :when (or (#{'history 'console:out} name)
                              (not (observation-label? (or name label))))]
                (assoc app :id (observation/application-propagator app) :label label))]
    (high-level/sample network source bindings calls)))

(defn observe
  "Freeze a graph view from one committed network snapshot."
  [network graph {:keys [trace/view source modifiers] :as request}]
  (when-let [[sample seeds]
             (case view
               :high-level [(high-level-sample network source) [{:node source}]]
               :semantic [(semantic-sample network graph request) [{:node source}]]
               :roots [(roots network source) [{:node [[:outer] source]}]]
               :children (when-let [[parent sampled] (children network source)]
                           [sampled [{:node parent}]]))]
    (assoc (project sample seeds modifiers) :trace/view view :trace/seeds seeds)))

(defn dataflow-view [network graph modifiers]
  (when-not (and (trace/semantic-trace-graph? graph)
                 (every? (fn [id]
                           (and (vector? id) (= 2 (count id)) (vector? (first id))
                                (ids/node-id? (second id))))
                         (keys (:nodes graph))))
    (throw (ex-info "Dataflow expects a path-qualified structural graph" {})))
  (let [operational (cond-> graph
                      (:caller? modifiers) (caller-view (:trace/seeds graph)))
        projected (dataflow/dataflow-graph network operational)]
    (assoc (project projected nil (dissoc modifiers :caller?)) :trace/view :dataflow)))
