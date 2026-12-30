(ns propagators.runtime.inspection.live-trace
  "Read recorded cell evidence and a declared semantic trace from one snapshot."
  (:require [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.network :as net]
            [propagators.infra.semantic-trace :as trace]
            [propagators.runtime.inspection.cells :as cells]
            [propagators.runtime.inspection.semantic-graph :as display]))

(defn- binding-id [state label]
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

(defn sample
  "Return the cell's current value/evidence and its named semantic trace.
  STATE is one immutable snapshot of the terminal session."
  [state cell-label trace-label]
  (let [network (:program/net state)
        cell-id (binding-id state cell-label)
        content (net/network-cell-content network cell-id)
        active (facts content)
        strongest (net/network-cell-strongest network cell-id)
        shown (if (= 1 (count active)) (event/event-value (first active)) strongest)
        timestamps (filter integer? (map event/timestamp active))
        trace-id (binding-id state trace-label)
        trace-content (net/network-cell-content network trace-id)
        graphs (distinct (filter trace/semantic-trace-graph?
                                 (cons (net/network-cell-strongest network trace-id)
                                       (map event/event-value (facts trace-content)))))]
    (when-not (= 1 (count graphs))
      (throw (ex-info "Live dashboard requires a single semantic trace graph"
                      {:label trace-label :graphs (count graphs)})))
    {:cell {:id (pr-str cell-id)
            :label (str cell-label)
            :value (cond
                     (value/contradiction? shown) "Contradiction"
                     (value/nothing? shown) "Pending"
                     :else (or (display/display-cell-value shown) "Unavailable"))
            :numeric-value (when (and (number? shown) (Double/isFinite (double shown)))
                             (double shown))
            :logical-time (when (seq timestamps) (apply max timestamps))
            :support (support active)}
     :graph (first graphs)}))
