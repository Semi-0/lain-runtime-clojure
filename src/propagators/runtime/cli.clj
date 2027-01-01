(ns propagators.runtime.cli
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [propagators.infra.cells.value :as value]
            [propagators.runtime.api :as api]
            [propagators.runtime :as runtime]
            [propagators.runtime.boundary.session-control :as control-effects]
            [propagators.runtime.operators.session-control :as session-control]
            [propagators.runtime.operators.terminal :as terminal]
            [propagators.runtime.inspection.semantic-graph :as semantic]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.program :as program]
            [propagators.runtime.session.program.source :as source]
            [propagators.runtime.terminal-view :as view]))

(defn- write-output! [^java.io.Writer out text]
  (locking out
    (.write out ^String text)
    (.flush out)))

(defn- provenance-label [value]
  (cond
    (keyword? value) (subs (str value) 1)
    (or (string? value) (symbol? value)) (str value)
    :else (pr-str value)))

(defn- versioned-label [value version]
  (str (provenance-label value) (when (some? version) (str "@" version))))

(defn- result-text [result]
  (cond
    (value/nothing? result) "<pending>"
    (value/contradiction? result) "<contradiction>"
    (keyword? result) (pr-str result)
    :else (binding [*print-length* 12 *print-level* 4]
            (semantic/display-cell-value result))))

(defn- metadata-text [{:keys [source timestamp premises premise-epochs event-dependencies dependencies]}]
  (let [premise-names (into (set premises) (keys premise-epochs))
        derived? (and (seq event-dependencies)
                      (vector? source)
                      (= :event/derived (first source)))
        dependencies (concat (map provenance-label dependencies)
                             (map (fn [[source timestamp]] (versioned-label source timestamp))
                                  event-dependencies))
        fields (cond-> []
                 (and (some? source) (not derived?)) (conj (str "source: " (provenance-label source)))
                 (and (some? timestamp) (not derived?)) (conj (str "timestamp: " timestamp))
                 (seq premise-names)
                 (conj (str "premises: " (str/join ", " (sort (map #(versioned-label % (get premise-epochs %))
                                                                   premise-names)))))
                 (seq dependencies) (conj (str "dependencies: " (str/join ", " (sort (distinct dependencies))))))]
    (when (seq fields) (str " [" (str/join ", " fields) "]"))))

(defn- conflict-text [{:keys [cell claims]}]
  (let [line (fn [{:keys [value] :as claim}]
               (str "  " (if (string? value) (pr-str value) (result-text value))
                    (metadata-text claim)))]
    (str/join "\n" (cons (str "Contradiction" (when cell (str " in " cell)))
                         (into (sorted-set) (map line) claims)))))

(defn- writer [out]
  (fn [{:keys [value conflict] :as payload}]
    (let [graph (and (map? value) (:terminal/graph value))
          display (cond
                    conflict (conflict-text conflict)
                    graph (str/trim-newline (view/format-graph graph (:terminal/options value)))
                    :else (str value))
          details (metadata-text payload)]
      (write-output! out (str display "\n" (when details (str details "\n")))))))

(defn- label [arg]
  (if (or (symbol? arg) (and (string? arg) (not (str/blank? arg))))
    (str arg)
    (throw (ex-info "Expected a quoted name or a nonempty string" {:value arg}))))

(defn- command [session emit {:keys [command args]}]
  (let [[arg index] args]
    (case command
      :help (write-output! *out* (str (str/join "\n" session-control/command-usage) "\n"))
      :quit :quit
      :restart :restart
      (:pause :resume :extend :status)
      (project/control! session {:op command})
      (:assert :retract)
      (project/control! session {:op command :premise (keyword (label arg))})
      :topology (emit {:value {:terminal/graph (if (seq args)
                                                 (runtime/semantic-trace @session {:label (label arg) :direction :both})
                                                 (:graph @session))}})
      :export-topology (do
                         (when-not (and (string? arg) (not (str/blank? arg)))
                           (throw (ex-info "Expected a nonempty output path string" {:value arg})))
                         (view/export-topology! arg (:graph @session)))
      :calls (emit {:value {:terminal/graph (api/inspect session {:kind :call-graph :name (label arg)})}})
      :replay (do
                (when-not (nat-int? index)
                  (throw (ex-info "Expected a nonnegative frame index" {:index index})))
                (emit {:value {:terminal/graph (api/inspect session {:kind :trace-frame
                                                                  :name (label arg)
                                                                  :index index})}}))
      :undefined (api/inspect session {:kind :unresolved-operators}))))

(defn- report! [result]
  (when result (binding [*out* *err*] (prn result))))

(defn- drain-controls! [session emit]
  (loop [requests (seq (control-effects/take-requests! session))]
    (when-let [request (first requests)]
      (let [result (try
                     (command session emit request)
                     (catch Exception e {:error (ex-message e)}))]
        (if (#{:restart :quit} result)
          result
          (do
            (report! result)
            (recur (or (next requests)
                       (seq (control-effects/take-requests! session))))))))))

(defn- submit-input! [session input]
  (try
    (project/submit-source! session {:source input :client-id "repl"})
    (catch RuntimeException error
      (let [message (or (ex-message error) "")]
        (cond
          (str/starts-with? message "EOF while reading") :incomplete
          (= "empty compiler-2 source" message) nil
          :else (throw error))))))

(defn- evaluate! [session input emit]
  (let [before @session
        submitted (submit-input! session input)]
    (if (= :incomplete submitted)
      :incomplete
      (let [{:keys [blocks error]} submitted]
        (when emit
          (let [state @session]
            (doseq [{:keys [client-id index source]} blocks
                    :when (not (source/top-level-declaration? source))]
              (let [compiled (get-in state [:program/results [client-id index] :compiled])
                    cell (:cell compiled)
                    result (program/compiled-result-value compiled (:program/net state))]
                (when-not (or (= session-control/queued result) (terminal/printed? before state cell))
                  (if-let [payload (terminal/supported-result (:program/net state) cell)]
                    (emit payload)
                    (write-output! *out* (str (result-text result) "\n"))))))))
        (when error {:error (:message error)})))))

(defn- run-project [file repl?]
  (let [emit (writer *out*)
        session (project/open-project {:file file :console-writer emit})
        prompt? (and repl? (System/console))]
    (try
      (project/start! session)
      (loop [pending nil]
        (if-let [exit (drain-controls! session emit)]
          exit
          (do
            (when prompt?
              (write-output! *out* (if pending "...> " "lain> ")))
            (if-let [line (read-line)]
              (let [input (if pending (str pending "\n" line) line)
                    result (try
                             (evaluate! session input (when repl? emit))
                             (catch Exception e {:error (ex-message e)}))]
                (if (= :incomplete result)
                  (recur input)
                  (do (report! result) (recur nil))))
              (when pending (report! {:error "Incomplete Lain form"}))))))
      (finally (project/close! session)))))

(defn -main [& [op path :as args]]
  (try
    (cond
      (and (= 1 (count args)) (#{"version" "--version"} op)) (println (or (System/getProperty "lain.version") "dev"))
      (or (empty? args) (and (= op "repl") (<= (count args) 2)))
      (when (= :restart (run-project path true)) (System/exit 75))
      (and (= op "run") path (= (count args) 2))
      (when (= :restart (run-project path false)) (System/exit 75))
      (and (= 1 (count args)) (#{"help" "-h" "--help"} op))
      (print (slurp (io/resource "propagators/runtime/cli-help.txt") :encoding "UTF-8"))
      :else (throw (ex-info "Usage: lain [COMMAND [ARGUMENT]]\nRun 'lain help' for commands and options." {})))
    (catch Exception e
      (binding [*out* *err*] (println (ex-message e)))
      (System/exit 1))))
