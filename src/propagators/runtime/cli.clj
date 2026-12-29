(ns propagators.runtime.cli
  (:require [clojure.string :as str]
            [propagators.runtime.api :as api]
            [propagators.runtime :as runtime]
            [propagators.runtime.project :as project]
            [propagators.runtime.terminal-view :as view]))

(defn- writer [out]
  (fn [{:keys [value source premises]}]
    (let [display (if-let [graph (and (map? value) (:terminal/graph value))]
                    (str/trim-newline (view/format-graph graph (:terminal/options value)))
                    (str value))
          record (str display "\n [source: " (if (keyword? source) (name source) (or source "-"))
                      ", premises: " (if (seq premises) (str/join ", " (sort (map name premises))) "-")
                      "]\n")]
      (locking out
        (.write ^java.io.Writer out record)
        (.flush ^java.io.Writer out)))))

(defn- command [session emit line]
  (let [[op arg] (str/split (str/trim line) #"\s+" 2)]
    (case op
      "" nil
      ":quit" :quit
      ":restart" :restart
      (":pause" ":resume" ":assert" ":retract" ":extend" ":status")
      (project/control! session {:op (keyword (subs op 1)) :premise (keyword arg)})
      ":topology" (do (emit {:value {:terminal/graph (if arg
                                                      (runtime/semantic-trace @session {:label arg :direction :both})
                                                      (:graph @session))}}) nil)
      ":export-topology" (do
                           (when (str/blank? arg)
                             (throw (ex-info "Usage: :export-topology FILE" {})))
                           (view/export-topology! arg (:graph @session)))
      ":calls" (do (emit {:value {:terminal/graph (api/inspect session {:kind :call-graph :name arg})}}) nil)
      ":replay" (let [[name index & extra] (str/split (or arg "") #"\s+")
                      index (when index (parse-long index))]
                  (when (or (str/blank? name) (not (nat-int? index)) (seq extra))
                    (throw (ex-info "Usage: :replay NAME INDEX" {})))
                  (emit {:value {:terminal/graph (api/inspect session {:kind :trace-frame
                                                                      :name name :index index})}})
                  nil)
      ":undefined" (api/inspect session {:kind :unresolved-operators})
      (throw (ex-info "Unknown terminal command" {:command op})))))

(defn- run-project [file]
  (let [emit (writer *out*)
        session (project/open-project {:file file :console-writer emit})]
    (try
      (runtime/schedule-clock-subscriptions! session)
      (loop []
        (when-let [line (read-line)]
          (let [result (try (command session emit line)
                            (catch Exception e {:error (ex-message e)}))]
            (if (#{:restart :quit} result)
              result
              (do (when result (binding [*out* *err*] (prn result))) (recur))))))
      (finally (runtime/stop-clocks! session)))))

(defn -main [& [op path :as args]]
  (try
    (cond
      (= args ["--version"]) (println (or (System/getProperty "lain.version") "dev"))
      (and (= op "run") path (= (count args) 2))
      (when (= :restart (run-project path)) (System/exit 75))
      (= args ["--help"]) (println "lain run FILE | lain --version | lain update VERSION")
      :else (throw (ex-info "Usage: lain run FILE" {})))
    (catch Exception e
      (binding [*out* *err*] (println (ex-message e)))
      (System/exit 1))))
