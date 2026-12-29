(ns propagators.runtime.terminal-view
  (:require [propagators.tui.graph.vijual :as vijual]))

(def defaults
  {:stress-node-spacing 1.7 :stress-iterations 200 :stress-refine-iterations 200
   :routing :shortest-path :arrow-position :end})

(defn draw [graph opts]
  (let [nodes (:nodes graph)
        values (when (:trace/show-values? graph) (:values graph))
        edges (:edges graph)
        ids (sort-by pr-str (into (set (keys nodes)) cat edges))
        index (zipmap ids (map #(keyword (str "n" %)) (range)))
        labels (into {} (map (fn [id]
                              (let [label (str (get nodes id id))]
                                [(index id)
                                 (if (contains? values id)
                                   (str label " = " (get values id))
                                   label)]))) ids)
        links (mapv (fn [[a b]] [(index a) (index b)]) edges)
        render (case (:layout opts)
                 :force vijual/draw-force-directed-graph
                 :sugiyama vijual/draw-sugiyama-graph
                 (:stress nil) vijual/draw-stress-directed-graph
                 (throw (ex-info "Unknown graph layout" opts)))]
    (if (seq ids)
      (with-out-str (render links labels (merge defaults opts)))
      "(empty graph)")))
