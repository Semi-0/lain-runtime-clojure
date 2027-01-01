(ns propagators.runtime.inspection.sequence
  "Session-local observation of committed output cells. Never replay activation."
  (:require [propagators.infra.network :as net]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.message :refer [message]]
            [propagators.infra.experimental.visualization.data :as data]
            [propagators.infra.cells.cell :as cell]
            [propagators.infra.graph :as graph]
            [propagators.infra.helpers.task-queue :as tq]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.runner :as runner]
            [propagators.runtime.operators.terminal :as terminal]))

(defn journal [] (atom {:tick 0 :rows clojure.lang.PersistentQueue/EMPTY}))

(defn- record! [log row]
  (swap! log (fn [{:keys [tick rows]}]
               {:tick (inc tick)
                :rows (conj (if (>= (count rows) 4096) (pop rows) rows)
                            (assoc row :tick (inc tick)))})))

(defn- changed! [log before after p]
  (let [tag (:name (get (net/net-env before) p))
        op (if (vector? tag) (first tag) tag)]
    (when-not (= op :compound-object/network-slot)
      (doseq [id (graph/node-output-ids (get (net/net-graph before) p))
              :let [old (get (net/net-env before) id)
                    entry (get (net/net-env after) id)]
              :when (and (cell/cell? entry) (not (identical? old entry))
                         (not= (:strongest old) (:strongest entry)))]
        (record! log {:emitter p :target id :operation op :value (:strongest entry)})))))

(defn observe [holder advance]
  (fn [{:keys [network tasks] :as state} k]
    (if-let [log (and (not (tq/queue-empty? tasks)) @holder)]
      (let [p (first (tq/pop-task tasks))]
        (advance state (update k :continue
                        (fn [resume]
                          (fn [next-state]
                            (changed! log network (:network next-state) p)
                            (resume next-state))))))
      (advance state k))))

(defn observing [holder f]
  (binding [runner/*advance-transform*
            (runner/compose-advance-transforms (partial observe holder)
                                               runner/*advance-transform*)]
    (f)))

(defn- inspect-value [network x depth]
  (let [child #(inspect-value network % (inc depth))]
    (cond
      (or (nil? x) (boolean? x) (string? x)) x
      (number? x) (if (or (ratio? x) (not (Double/isFinite (double x)))) (str x) x)
      (or (symbol? x) (keyword? x)) (str x)
      (:gur.flat/recursive-closure? x) "network"
      (>= depth 6) "… depth limit"
      (obj/accessor-network? x)
      (let [ks (sort-by str (obj/accessor-slot-keys x))]
        (cond-> (into {} (for [k (take 16 ks)]
                           [(str k) (try (child (data/slot-value network x k))
                                        (catch Exception _ "unresolved"))]))
          (> (count ks) 16) (assoc "…" "field limit")))
      (net/net? x) "network"
      (map? x) (into {} (for [[k v] (take 16 x)] [(str k) (child v)]))
      (coll? x) (mapv child (take 16 x))
      :else (.getSimpleName (class x)))))

(defn project [graph journal]
  (let [{:keys [nodes edges node-kinds]} graph
        parents (group-by second edges)
        visible (filter #(= :cell (node-kinds (:target %))) (:rows journal))]
    {:sequence/events
     (mapv (fn [{:keys [tick emitter target operation value]}]
             (let [incoming (parents target)
                   via (when (and (= operation :compiler-2/definition) (= 1 (count incoming)))
                         (ffirst incoming))]
               {:tick tick :projected (boolean via) :source (str (or (nodes emitter) (nodes via) (if (= operation :compiler-2/definition) "define" operation)))
                :destination (str (nodes target)) :operation (str operation)
                :emitter (str (:uuid emitter)) :target (str (:uuid target))
                :value value}))
           (take-last 200 visible))}))

(defn render [network {:keys [sequence/events]}]
  (mapv (fn [{:keys [value] :as e}]
          (let [details (#'terminal/print-payload network value identity)]
            (merge (dissoc e :value) (update-vals details #(inspect-value network % 0)))))
        events))

(def visualizer
  (operator/operator-closure
   {:name 'visualize:sequence
    :compiler-activate
    (fn [_ _ _ args out]
      (when (seq args) (throw (ex-info "visualize:sequence expects no options" {})))
      {:messages
       [(message out
         (#'terminal/unary-stage 'visualize:sequence
          (fn [n input target]
            (mapv (fn [fact]
                    (#'terminal/transform-event target fact
                     (fn [sample]
                       (str "@sequence " (pr-str (render n sample))))))
                  (#'terminal/facts n input)))))]})}))
