(ns propagators.runtime.cli
  (:require [clojure.string :as str]
            [propagators.infra.cells.value :as value]
            [propagators.runtime.api :as api]
            [propagators.runtime :as runtime]
            [propagators.runtime.inspection.semantic-graph :as semantic]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.program :as program]
            [propagators.runtime.session.program.source :as source]
            [propagators.runtime.terminal-view :as view]))

(defn- write-output! [^java.io.Writer out text]
  (locking out
    (.write out ^String text)
    (.flush out)))

(defn- writer [out]
  (fn [{:keys [value source premises]}]
    (let [display (if-let [graph (and (map? value) (:terminal/graph value))]
                    (str/trim-newline (view/format-graph graph (:terminal/options value)))
                    (str value))
          record (str display "\n [source: " (if (keyword? source) (name source) (or source "-"))
                      ", premises: " (if (seq premises) (str/join ", " (sort (map name premises))) "-")
                      "]\n")]
      (write-output! out record))))

(def ^:private terminal-commands
  [":help" ":quit" ":restart" ":pause" ":resume" ":assert" ":retract" ":extend"
   ":status" ":topology" ":export-topology" ":calls" ":replay" ":undefined"])

(defn- command-line? [line]
  (let [command (first (str/split (str/trim line) #"\s+" 2))]
    (some #{command} terminal-commands)))

(defn- command [session emit line]
  (let [[op arg] (str/split (str/trim line) #"\s+" 2)]
    (case op
      "" nil
      ":help" (write-output! *out* (str (str/join " " terminal-commands) "\n"))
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

(defn- submit-input! [session input]
  (try
    (runtime/extend-source! session {:source input :client-id "repl"})
    (catch RuntimeException error
      (let [message (or (ex-message error) "")]
        (cond
          (str/starts-with? message "EOF while reading") :incomplete
          (= "empty compiler-2 source" message) nil
          :else (throw error))))))

(defn- result-text [result]
  (cond
    (value/nothing? result) "<pending>"
    (keyword? result) (pr-str result)
    :else (binding [*print-length* 12 *print-level* 4]
            (semantic/display-cell-value result))))

(defn- evaluate! [session input]
  (let [submitted (submit-input! session input)]
    (if (= :incomplete submitted)
      :incomplete
      (let [{:keys [blocks error]} submitted]
        (when (seq blocks)
          (runtime/refresh-trace-subscriptions! session)
          (runtime/schedule-clock-subscriptions! session)
          (let [state @session]
            (doseq [{:keys [client-id index source]} blocks
                    :when (not (source/top-level-declaration? source))]
              (let [compiled (get-in state [:program/results [client-id index] :compiled])
                    result (program/compiled-result-value compiled (:program/net state))]
                (write-output! *out* (str (result-text result) "\n"))))))
        (when error {:error (:message error)})))))

(defn- run-project [file repl?]
  (let [emit (writer *out*)
        session (project/open-project {:file file :console-writer emit})
        prompt? (and repl? (System/console))]
    (try
      (runtime/schedule-clock-subscriptions! session)
      (loop [pending nil]
        (when prompt?
          (write-output! *out* (if pending "...> " "lain> ")))
        (if-let [line (read-line)]
          (let [input (if pending (str pending "\n" line) line)
                result (try
                         (if (or (not repl?) (and (nil? pending) (command-line? line)))
                           (command session emit line)
                           (evaluate! session input))
                         (catch Exception e {:error (ex-message e)}))]
            (cond
              (#{:restart :quit} result) result
              (= :incomplete result) (recur input)
              :else (do (when result (binding [*out* *err*] (prn result))) (recur nil))))
          (when pending (binding [*out* *err*] (prn {:error "Incomplete Lain form"})))))
      (finally (runtime/stop-clocks! session)))))

(def ^:private usage "lain | lain repl [FILE] | lain run FILE | lain --version | lain update VERSION")

(defn -main [& [op path :as args]]
  (try
    (cond
      (= args ["--version"]) (println (or (System/getProperty "lain.version") "dev"))
      (or (empty? args) (and (= op "repl") (<= (count args) 2)))
      (when (= :restart (run-project path true)) (System/exit 75))
      (and (= op "run") path (= (count args) 2))
      (when (= :restart (run-project path false)) (System/exit 75))
      (= args ["--help"]) (println usage)
      :else (throw (ex-info (str "Usage: " usage) {})))
    (catch Exception e
      (binding [*out* *err*] (println (ex-message e)))
      (System/exit 1))))
