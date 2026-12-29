(ns propagators.runtime.cli
  (:require [clojure.string :as str]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.operators.call-graph :as calls]
            [propagators.infra.network :as net]
            [propagators.infra.runner :as runner]
            [propagators.runtime :as runtime]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.program :as program]
            [propagators.runtime.session.state :as state]
            [propagators.runtime.terminal-view :as view]))

(defn- writer [out]
  (fn [{:keys [value source premises]}]
    (let [display (if-let [graph (and (map? value) (:terminal/graph value))]
                    (str/trim-newline (view/draw graph (:terminal/options value)))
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
      ":pause" (do (state/mutate-session! session #(assoc % :terminal/paused? true)) {:paused true})
      ":resume" (do (state/mutate-session! session #(assoc % :terminal/paused? false)) {:paused false})
      ":assert" (project/set-premise! session (keyword arg) true)
      ":retract" (project/set-premise! session (keyword arg) false)
      ":extend" (project/extend! session)
      ":status" (select-keys @session [:terminal/paused? :terminal/premises])
      ":topology" (do (emit {:value {:terminal/graph (if arg
                                                      (runtime/semantic-trace @session {:label arg :direction :both})
                                                      (:graph @session))}}) nil)
      ":calls" (let [{:keys [program/net program/env]} @session
                     id (env/resolve-binding-id net env (symbol arg))]
                 (when-not id (throw (ex-info "Unknown closure" {:name arg})))
                 (let [out (state/stable-node-id :terminal/call-view id)
                       [p n1] ((calls/p:call-graph id out) net)
                       n2 (runner/completed-network (runner/run-network [p] n1))]
                   (emit {:value {:terminal/graph (net/network-cell-strongest n2 out)}})
                   nil))
      ":undefined" (vec (for [[location {:keys [compiled]}] (:program/results @session)
                              :when (and compiled (program/compiled-has-unresolved-application?
                                                   compiled (:program/net @session)))]
                          {:location location :status :unresolved-operator}))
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
