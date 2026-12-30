(ns propagators.runtime.composable-trace-test
  (:require [clojure.test :refer [deftest is testing]]
            [propagators.compiler.model.env :as env]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.network :as net]
            [propagators.infra.relationship :as relationship]
            [propagators.infra.semantic-trace :as trace]
            [propagators.runtime.api :as api]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.runtime.terminal-view :as terminal]))

(defn- graph-at [state name]
  (let [network (:program/net state)
        id (env/resolve-binding-id network (:program/env state) name)]
    (some-> (net/network-cell-content network id)
            event/latest-facts first event/event-value)))

(defn- node-for [graph label]
  (some (fn [[id value]] (when (= label value) id)) (:nodes graph)))

(deftest retained-topology-stages-use-the-normal-graph-and-replay-protocol
  (let [output (atom [])
        session (project/open-project {:file "examples/hello.lain"
                                       :console-writer #(swap! output conj %)})]
    (loader/load-source!
     session "(define a 2) (define b 3) (define total (+ a b))
              (define roots ((tracer:roots modifier:with-values) total))
              (define kids ((tracer:children) total))
              (define semantic ((tracer:semantic modifier:caller modifier:with-values) total))
              (define flow ((tracer:dataflow modifier:caller modifier:with-values) roots))
              (define ordinary (trace:upstream total))
              (define frames (|> roots (history 3)))
              (|> roots (visualize) console:out)")
    (let [state @session
          roots (graph-at state 'roots)
          kids (graph-at state 'kids)
          semantic (graph-at state 'semantic)
          flow (graph-at state 'flow)
          ordinary (graph-at state 'ordinary)
          rendered (some #(get-in % [:value :terminal/graph]) @output)
          frame (api/inspect session {:kind :trace-frame :name "frames" :index 0})
          producer (node-for kids '+)]
      (is (every? trace/semantic-trace-graph? [roots kids semantic flow ordinary]))
      (is (= 5 (get-in roots [:values (node-for roots 'total)])))
      (is (contains? (:nodes roots) (node-for roots 'a)))
      (is (not-any? #(re-find #"^tracer:" (str %)) (vals (:nodes roots))))
      (is (= (conj (relationship/children (net/net-relationship (:program/net state)) producer)
                   producer)
             (set (keys (:nodes kids)))))
      (is (empty? (:values kids)))
      (is (some #{"+"} (vals (:nodes semantic))))
      (is (not-any? #(re-find #"^\[?tracer:" %) (vals (:nodes semantic))))
      (is (= #{2 3 5} (set (vals (:values flow)))))
      (is (= 3 (count (:edges flow))))
      (is (= roots rendered frame))
      (is (some #(= "total = 5" (:label %)) (:nodes (terminal/graph-data rendered {}))))
      (is (every? (set (keys (:nodes semantic))) (mapcat identity (vals (:node-aliases semantic)))))
      (loader/load-source! session "(define later (+ total 1))")
      (is (= roots (graph-at @session 'roots)
             (api/inspect session {:kind :trace-frame :name "frames" :index 0})))
      (is (empty? (:runtime/errors @session))))))

(deftest selectors-wait-for-a-complete-list-and-union-boundaries
  (let [session (project/open-project {:file "examples/hello.lain"})]
    (loader/load-source!
     session "(define a 2) (define b 3) (define total (+ a b))
              (define tail (let-cell [port] port))
              (define selected (modifier:select (cons \"a\" tail)))
              (define focused ((tracer:roots modifier:high-level modifier:with-values selected) total))")
    (is (nil? (graph-at @session 'focused)))
    (loader/load-source!
     session "(-> (list \"total\") tail)
              (define joined ((tracer:roots (modifier:select (list \"total\"))
                                            modifier:with-values
                                            (modifier:select (list \"a\" \"a\"))
                                            modifier:high-level)
                              total))
              (define hidden ((tracer:roots (modifier:select (list))) total))")
    (let [focused (graph-at @session 'focused)
          joined (graph-at @session 'joined)
          hidden (graph-at @session 'hidden)]
      (is (= focused joined))
      (is (= #{'a 'total} (set (vals (:nodes focused)))))
      (is (contains? (set (:edges focused)) [(node-for focused 'a) (node-for focused 'total)]))
      (is (= #{2 5} (set (vals (:values focused)))))
      (is (trace/semantic-trace-graph? hidden))
      (is (empty? (:nodes hidden))))
    (testing "a selector must identify exactly one visible node"
      (loader/load-source!
       session "(define missing ((tracer:roots (modifier:select (list \"unknown\"))) total))
                (define ambiguous ((tracer:roots (modifier:select (list \"+\"))) total))")
      (is (nil? (graph-at @session 'missing)))
      (is (nil? (graph-at @session 'ambiguous)))
      (let [messages (map :message (:runtime/errors @session))]
        (is (some #{"Trace boundary is absent"} messages))
        (is (some #{"Trace boundary is ambiguous"} messages))))))

(deftest child-observation-waits-for-a-producer-and-rejects-ambiguous-ownership
  (let [session (project/open-project {:file "examples/hello.lain"})]
    (loader/load-source!
     session "(define delayed (let-cell [port] port))
              (define pending ((tracer:children) delayed))")
    (is (nil? (graph-at @session 'pending)))
    (is (empty? (:runtime/errors @session)))
    (loader/load-source! session "(-> (+ 2 3) delayed)")
    (let [captured (graph-at @session 'pending)]
      (is (node-for captured '+))
      (loader/load-source!
       session "(define both (let-cell [port] (-> (+ 1 1) port) (-> (* 1 2) port) port))
                (define ambiguous ((tracer:children) both))")
      (is (= captured (graph-at @session 'pending)))
      (is (nil? (graph-at @session 'ambiguous)))
      (let [problem (some #(when (= "Child trace has multiple producing calls" (:message %)) %)
                          (:runtime/errors @session))]
        (is (= 2 (count (get-in problem [:data :calls]))))))))

(defn- labeled-edges [{:keys [nodes edges]}]
  (set (map (fn [[a b]] [(nodes a) (nodes b)]) edges)))

(deftest high-level-trace-joins-definition-ports-and-routes-into-effect-inputs
  (let [output (atom [])
        session (project/open-project {:console-writer #(swap! output conj %)})]
    (try
      (loader/load-source! session "(define beat (time:forever))")
      (loader/load-source! session "(-> beat (console:echo \"hello\"))")
      (loader/load-source! session "(define diagram (tracer:high-level beat))
                                    (|> diagram (visualize) console:out)")
      (let [graph (graph-at @session 'diagram)]
        (is (trace/semantic-trace-graph? graph))
        (is (= {:cell 2 :propagator 2} (frequencies (vals (:node-kinds graph)))))
        (is (= #{['time:forever 'beat] ['beat 'console:echo] ["\"hello\"" 'console:echo]}
               (labeled-edges graph)))
        (is (= graph (some #(get-in % [:value :terminal/graph]) @output)))
        (is (empty? (:runtime/errors @session))))
      (finally (project/close! session)))))

(deftest high-level-trace-retains-real-consumers-and-isolates-the-observer
  (let [session (project/open-project {:console-writer (fn [_])})]
    (try
      (loader/load-source!
       session "(define increment (network [x] (+ x 1)))
                (define double (network [x] (* 2 x)))
                (define step (compose double increment))
                (|> 20 step console:out)
                (|> 99 console:out)
                (define diagram (tracer:high-level step))
                (define frames (|> diagram (history 3)))
                (|> diagram (visualize) console:out)")
      (let [graph (graph-at @session 'diagram)]
        (is (= #{['double 'compose] ['increment 'compose] ['compose 'step]
                 ['step "call step"] ["20" "call step"] ["call step" 'console:out]}
               (labeled-edges graph)))
        (is (= graph (api/inspect session {:kind :trace-frame :name "frames" :index 0})))
        (is (empty? (:runtime/errors @session))))
      (finally (project/close! session)))))

(deftest high-level-trace-preserves-direction-list-members-and-guard-activation
  (let [session (project/open-project {:console-writer (fn [_])})]
    (try
      (loader/load-source!
       session "(define a 2)
                (define b 2)
                (<-> a b)
                (define pair (list a b))
                (when (= a 2) (|> \"active\" console:out))
                (define diagram (tracer:high-level pair))")
      (let [graph (graph-at @session 'diagram)
            edges (labeled-edges graph)]
        (is (every? edges [['a 'b] ['b 'a] ['a 'list] ['b 'list] ['list 'pair]
                           ['a '=] ['= "when ready"] ["when ready" 'console:out]
                           ["\"active\"" 'console:out]]))
        (is (empty? (:runtime/errors @session))))
      (finally (project/close! session)))))
