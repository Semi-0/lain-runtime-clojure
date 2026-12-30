(ns propagators.runtime.inspection.live-trace
  "Read recorded cell evidence and a declared semantic trace from one snapshot."
  (:require [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.named-network :as named]
            [propagators.infra.network :as net]
            [propagators.infra.semantic-trace :as trace]
            [propagators.runtime.inspection.cells :as cells]
            [propagators.runtime.inspection.semantic-graph :as display]))

(defn- shown-value [value]
  (binding [*print-level* 4 *print-length* 12]
    (cond
      (value/contradiction? value) "Contradiction"
      (value/nothing? value) "Pending"
      :else (or (display/display-cell-value value) "Unavailable"))))

(defn- finite-number [value]
  (when (and (number? value) (Double/isFinite (double value)))
    (double value)))

(defn- internal-slot? [key]
  (or (and (vector? key) (= obj/internal-metadata-prefix (first key)))
      (contains? display/internal-slot-namespaces (when (keyword? key) (namespace key)))))

(defn- slot-entries [network value]
  (let [keys (remove internal-slot? (obj/accessor-slot-keys value))]
    (for [key (sort-by pr-str keys)
          :let [parents (filter #(contains? (net/net-env network) %)
                                (obj/accessor-parent-ids value key))
                values (distinct (map #(net/network-cell-strongest network %) (sort-by pr-str parents)))]]
      [key (cond
             (next values) (vec values)
             (seq values) (first values)
             (obj/accessor-source-slot-present? value key) (obj/accessor-source-slot-value value key)
             :else (obj/slot-strongest value key))])))

(declare support)

(defn- value-tree [network root]
  (let [remaining (volatile! 24)]
    (letfn [(visit [value depth ancestors]
              (vswap! remaining dec)
              (if (some #(identical? value %) ancestors)
                {:kind "reference" :text "Recursive reference"}
                (let [events (cond
                               (event/event-projection? value) (seq (event/projection-facts value))
                               (event/event-content? value) (seq (event/active-facts value))
                               (event/event-fact? value) [value])
                      event-value (when (= 1 (count events)) (event/event-value (first events)))
                      [kind entries] (cond
                                       (next events) ["events" (map-indexed vector events)]
                                       (or (obj/accessor-network? value) (named/named-network? value))
                                       ["object" (slot-entries network value)]
                                       (map? value) (when-not (record? value) ["map" (sort-by (comp pr-str key) value)])
                                       (set? value) ["set" (map-indexed vector (sort-by pr-str value))]
                                       (sequential? value) [(if (vector? value) "vector" "list")
                                                            (map-indexed vector value)])]
                  (cond
                    (= 1 (count events))
                    (let [timestamp (event/timestamp (first events))]
                      (vswap! remaining inc)
                      (assoc (visit event-value depth (conj ancestors value))
                             :logical-time (when (integer? timestamp) timestamp)
                             :support (support events)))
                    kind
                    (loop [entries (seq entries) children []]
                      (if (and entries (pos? @remaining) (< depth 5))
                        (let [[key child] (first entries)]
                          (recur (next entries)
                                 (conj children {:key (shown-value key)
                                                 :value (visit child (inc depth) (conj ancestors value))})))
                        {:kind kind :entries children :truncated (boolean entries)}))
                    :else (cond-> {:kind "scalar" :text (shown-value value)}
                      (finite-number value) (assoc :numeric-value (finite-number value)))))))]
      (visit root 0 []))))

(defn binding-id [state label]
  (or (cells/trace-cell-id-for-label state label)
      (throw (ex-info "Live dashboard binding not found" {:label label}))))

(defn- facts [content]
  (cond
    (event/event-content? content) (event/active-facts content)
    (event/event-fact? content) [content]
    :else []))

(defn- support [active]
  (->> active
       (mapcat event/fact-evidence)
       (map (fn [{:keys [source timestamp] :as entry}]
              {:source (str source)
               :timestamp (when (integer? timestamp) timestamp)
               :premises (vec (sort (map str (:clock/premises entry))))}))
       distinct
       (sort-by (juxt :source :timestamp :premises))
       vec))

(defn sample-cell [network cell-id cell-label]
  (let [content (net/network-cell-content network cell-id)
        active (facts content)
        strongest (net/network-cell-strongest network cell-id)
        shown (if (= 1 (count active)) (event/event-value (first active)) strongest)
        timestamps (filter integer? (map event/timestamp active))]
    {:id (pr-str cell-id)
     :label (str cell-label)
     :value (shown-value shown)
     :value-tree (value-tree network shown)
     :numeric-value (finite-number shown)
     :logical-time (when (seq timestamps) (apply max timestamps))
     :support (support active)}))

(defn sample
  "Return the cell's current value/evidence and its named semantic trace.
  STATE is one immutable snapshot of the terminal session."
  [state cell-label trace-label]
  (let [network (:program/net state)
        cell-id (binding-id state cell-label)
        trace-id (binding-id state trace-label)
        trace-content (net/network-cell-content network trace-id)
        graphs (distinct (filter trace/semantic-trace-graph?
                                 (cons (net/network-cell-strongest network trace-id)
                                       (map event/event-value (facts trace-content)))))]
    (when-not (= 1 (count graphs))
      (throw (ex-info "Live dashboard requires a single semantic trace graph"
                      {:label trace-label :graphs (count graphs)})))
    {:cell (sample-cell network cell-id cell-label) :graph (first graphs)}))
