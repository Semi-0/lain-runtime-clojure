(ns propagators.runtime.terminal-view
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io File IOException]
           [java.lang ProcessBuilder$Redirect]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files OpenOption StandardOpenOption]
           [java.util.regex Pattern]))

(def layout-option-keys
  [:layout :stress-node-spacing :stress-iterations :stress-refine-iterations
   :routing :arrow-position])

(defn graph-data
  "Convert a trace graph to the standalone renderer's plain EDN format."
  [graph opts]
  (let [nodes (:nodes graph)
        values (when (:trace/show-values? graph) (:values graph))
        edges (:edges graph)
        ids (sort-by pr-str (into (set (keys nodes)) cat edges))
        index (zipmap ids (map #(str "n" %) (range)))]
    {:nodes (mapv (fn [id]
                    (let [label (str (get nodes id id))
                          kind (get-in graph [:node-kinds id])]
                      (cond-> {:id (index id)
                               :label (if (contains? values id)
                                        (str label " = " (get values id))
                                        label)}
                        kind (assoc :kind kind))))
                  ids)
     :edges (mapv (fn [[a b]] [(index a) (index b)]) edges)
     :options (or opts {})}))

(defn export-topology! [file graph]
  (let [data (str (pr-str (graph-data graph {})) "\n")]
    (Files/write (.toPath (io/file file))
                 (.getBytes data StandardCharsets/UTF_8)
                 (into-array OpenOption [StandardOpenOption/CREATE_NEW
                                         StandardOpenOption/WRITE])))
  nil)

(defn- renderer-program []
  (when-let [path (System/getenv "PATH")]
    (some (fn [directory]
            (let [candidate (io/file directory "lain-renderer")]
              (when (and (.isFile candidate) (.canExecute candidate))
                (.getAbsolutePath candidate))))
          (remove str/blank? (str/split path (re-pattern (Pattern/quote File/pathSeparator)))))))

(defn- render [program data]
  (try
    (let [process (-> (ProcessBuilder. ^java.util.List [program])
                      (.redirectError ProcessBuilder$Redirect/INHERIT)
                      (.start))]
      (try
        (with-open [request (io/writer (.getOutputStream process) :encoding "UTF-8")]
          (binding [*out* request] (prn data)))
        (let [drawing (with-open [response (io/reader (.getInputStream process) :encoding "UTF-8")]
                        (slurp response))
              status (.waitFor process)]
          (if (zero? status)
            drawing
            (binding [*out* *err*]
              (println "lain-renderer exited with status" status))))
        (finally
          (when (.isAlive process) (.destroyForcibly process)))))
    (catch IOException error
      (binding [*out* *err*]
        (println "lain-renderer:" (ex-message error))))))

(defn format-graph [graph opts]
  (let [data (graph-data graph opts)]
    (or (when-let [program (renderer-program)]
          (render program data))
        (pr-str data))))
