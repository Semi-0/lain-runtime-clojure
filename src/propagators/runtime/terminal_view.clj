(ns propagators.runtime.terminal-view
  (:require [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.cells.value :as value]
            [propagators.tui.graph.vijual :as vijual]))

(def defaults
  {:stress-node-spacing 1.7 :stress-iterations 200 :stress-refine-iterations 200
   :routing :shortest-path :arrow-position :end})

(defn options [input]
  (into {} (keep (fn [key]
                   (let [v (obj/slot-value input key)]
                     (when-not (value/unusable? v) [key v]))))
        (conj (vec (keys defaults)) :layout)))

(defn draw [graph opts]
  (let [nodes (:nodes graph)
        edges (:edges graph)
        ids (sort-by pr-str (into (set (keys nodes)) cat edges))
        index (zipmap ids (map #(keyword (str "n" %)) (range)))
        labels (into {} (map (fn [id] [(index id) (str (get nodes id id))])) ids)
        links (mapv (fn [[a b]] [(index a) (index b)]) edges)
        render (case (:layout opts)
                 :force vijual/draw-force-directed-graph
                 :sugiyama vijual/draw-sugiyama-graph
                 (:stress nil) vijual/draw-stress-directed-graph
                 (throw (ex-info "Unknown graph layout" opts)))]
    (if (seq ids)
      (with-out-str (render links labels (merge defaults opts)))
      "(empty graph)")))
