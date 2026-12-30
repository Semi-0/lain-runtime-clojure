(ns propagators.runtime.inspection.live-view
  "Project a captured trace and sampled cell history for the live dashboard."
  (:require [propagators.compiler.lowering.list-interface :as list-interface]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.gur.flat :as gur]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.visualizer :as visualizer]
            [propagators.runtime.inspection.cells :as cells]))

(def ^:private graph-port (gur/stable-node-id [:live-dashboard :trace]))
(def ^:private node-limit 72)
(def default-layout [["chart" "stream"] ["timeline" "dependency"] ["topology" "tree"] ["value"]])
(def ^:private panel-names (set (mapcat identity default-layout)))

(defn- list-ids [network root limit]
  (loop [id root seen #{} entries []]
    (case (list-interface/list-shape network id)
      :empty entries
      :cons (if (or (seen id) (>= (count entries) limit))
              (throw (ex-info "Dashboard layout list is too long or cyclic" {:limit limit}))
              (recur (obj/existing-slot-cell-id network :cdr id)
                     (conj seen id)
                     (conj entries (obj/existing-slot-cell-id network :car id))))
      (throw (ex-info "Dashboard layout must be a settled Lain list" {})))))

(defn layout
  "Resolve a linked list of rows of panel names from one runtime snapshot."
  [state label]
  (if-let [root (cells/trace-cell-id-for-label state label)]
    (let [network (:program/net state)
          rows (mapv (fn [id]
                       (mapv #(net/network-cell-strongest network %)
                             (list-ids network id 3)))
                     (list-ids network root 6))
          panels (into [] cat rows)]
      (when-not (and (seq rows) (every? seq rows) (every? panel-names panels)
                     (= (count panels) (count (set panels))))
        (throw (ex-info "Use nonempty layout rows with distinct supported panel names"
                        {:supported (sort panel-names)})))
      rows)
    default-layout))

(defn timeline-bindings
  "Use declared cell names, or discover named runtime cells in the trace."
  [state label graph]
  (let [network (:program/net state)]
    (if-let [root (cells/trace-cell-id-for-label state label)]
      (let [names (mapv #(net/network-cell-strongest network %) (list-ids network root 8))]
        (when-not (and (every? string? names) (= (count names) (count (set names))))
          (throw (ex-info "Dashboard timeline requires distinct cell labels" {:binding label})))
        (mapv (fn [name]
                [(or (cells/trace-cell-id-for-label state name)
                     (throw (ex-info "Dashboard timeline cell not found" {:label name}))) name])
              names))
      (let [labels (cells/labels state)]
        (->> (concat (keys (:nodes graph)) (keys (:node-aliases graph)))
             distinct
             (keep (fn [id]
                     (when (contains? (net/net-env network) id)
                       (when-let [name (get labels id)] [id (str name)]))))
             (sort-by (juxt second (comp pr-str first)))
             (take 8)
             vec)))))

(defn- resolve-graph [graph]
  (let [network (nb/install-cell net/empty-net graph-port graph graph)
        declaration (visualizer/graph-declaration graph-port graph-port)]
    (:view/graph (visualizer/resolve-view network declaration))))

(defn- selected-node [ids aliases cell-id]
  (or (some #(when (= cell-id (pr-str %)) %) ids)
      (some (fn [[source targets]]
              (when (= cell-id (pr-str source))
                (let [visible (set ids)
                      candidates (if (or (set? targets) (sequential? targets))
                                   targets
                                   [targets])]
                  (first (sort-by pr-str (filter visible candidates))))))
            aliases)))

(defn- topology [{:keys [nodes edges node-kinds node-aliases]} cell-id]
  (let [ids (sort-by pr-str (into (set (keys nodes)) cat edges))
        selected (selected-node ids node-aliases cell-id)
        visible (vec (take node-limit (if selected (cons selected (remove #{selected} ids)) ids)))
        visible-set (set visible)]
    {:selected (some-> selected pr-str)
     :omitted (- (count ids) (count visible))
     :nodes (mapv (fn [index id]
                    (let [kind (name (get node-kinds id :cell))
                          label (get nodes id)
                          text (if (or (string? label) (symbol? label)
                                       (keyword? label) (number? label))
                                 (str label)
                                 kind)]
                      {:id (pr-str id) :label (subs text 0 (min 96 (count text))) :kind kind
                       :position [(* 170 (mod index 5)) (* 85 (quot index 5))]}))
                  (range)
                  visible)
     :edges (->> edges
                 (filter (fn [[from to]] (and (visible-set from) (visible-set to))))
                 (map (fn [[from to]] [(pr-str from) (pr-str to)]))
                 distinct
                 sort
                 vec)}))

(defn project
  "Resolve topology from the captured tracer graph and preserve the ordered
  cells in history. Timeline support belongs to the samples, not graph edges."
  [{:keys [cell graph]} history]
  {:topology (topology (resolve-graph graph) (:id cell))
   :timeline history})
