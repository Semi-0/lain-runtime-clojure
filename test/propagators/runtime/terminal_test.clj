(ns propagators.runtime.terminal-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [propagators.infra.datastructures.event :as event]
            [propagators.runtime :as runtime]
            [propagators.runtime.api :as api]
            [propagators.runtime.project :as project]
            [propagators.runtime.operators.terminal :as output]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.runtime.session.clock :as clock]
            [propagators.runtime.terminal-view :as terminal])
  (:import [java.nio.file FileAlreadyExistsException Files]
           [java.nio.file.attribute FileAttribute]))

(deftest exported-topology-uses-standalone-renderer-data
  (let [dir (Files/createTempDirectory "lain-topology" (make-array FileAttribute 0))
        path (.resolve dir "topology.edn")
        file (.toFile path)
        graph {:nodes {:a "input" :b "output"}
               :edges [[:a :b]]
               :values {:b 42}
               :trace/show-values? true}
        expected {:nodes [{:id "n0" :label "input"} {:id "n1" :label "output = 42"}]
                  :edges [["n0" "n1"]] :options {}}]
    (try
      (terminal/export-topology! file graph)
      (is (= expected (edn/read-string (slurp file))))
      (is (thrown? FileAlreadyExistsException (terminal/export-topology! file {})))
      (is (= expected (edn/read-string (slurp file))))
      (finally
        (Files/deleteIfExists path)
        (Files/delete dir)))))

(deftest clock-pipe-preserves-events
  (let [output (atom [])
        session (project/open-project {:file "examples/hello.lain"
                                       :console-writer #(swap! output conj %)})
        source (first (keys (:clock/subscriptions @session)))]
    (is (some? source))
    (clock/tick-clock! session source (constantly 1000))
    (clock/tick-clock! session source (constantly 2000))
    (is (= ["let's all love lain" "let's all love lain"] (mapv :value @output)))
    (is (= [[:clock-1-enabled] [:clock-1-enabled]] (mapv :premises @output)))
    (is (= [1 2] (mapv :timestamp @output)))))

(deftest project-source-starts-effects-through-the-session-extension
  (let [tick (promise)
        session (project/open-project
                 {:console-writer #(when (= :starter (:source %)) (deliver tick %))})]
    (try
      (let [submitted (project/submit-source!
                       session
                       {:source "(define starter (time:in 100 (struct 'source 'starter)))
                                 (define frames (trace:downstream-retained starter))
                                 (|> starter (event:substitute 7) console:out)"})]
        (is (nil? (:error submitted)))
        (is (= {:source :starter :timestamp 1 :value 7 :premises [:starter-enabled]}
               (deref tick 5000 nil)))
        (is (seq (:trace/results @session)))
        (is (empty? (get-in @session [:xr :effects]))))
      (finally (project/close! session)))))

(deftest clock-premises-are-independent
  (let [output (atom [])
        session (project/open-project {:file "examples/clocks.lain"
                                       :console-writer #(swap! output conj %)})
        ids (into {} (map (fn [[id clock]] [(:clock/label clock) id]))
                  (:clock/subscriptions @session))]
    (is (= #{:fast :slow} (set (keys ids))))
    (with-redefs [propagators.runtime/schedule-clock-subscriptions! (constantly nil)]
      (clock/tick-clock! session (:fast ids))
      (project/set-premise! session :fast-enabled false)
      (clock/tick-clock! session (:fast ids))
      (clock/tick-clock! session (:slow ids))
      (project/set-premise! session :fast-enabled true)
      (clock/tick-clock! session (:fast ids)))
    (is (= [[:fast [:fast-enabled]] [:slow [:slow-enabled]] [:fast [:fast-enabled]]]
           (mapv (juxt :source :premises) @output)))))

(deftest traces-flow-through-the-configurable-visualizer
  (let [output (atom [])
        session (project/open-project {:file "examples/clocks.lain"
                                       :console-writer #(swap! output conj %)})]
    (loader/load-source!
     session "(let-cell [g]
                (trace fast 'both g)
                (|> g (visualize (struct 'layout 'stress 'stress-node-spacing 2.2))
                    console:out))")
    (is (some #(= 2.2 (get-in % [:value :terminal/options :stress-node-spacing]))
              @output))))

(deftest bounded-history-keeps-distinct-repeated-ticks
  (let [output (atom [])
        session (project/open-project {:file "examples/hello.lain"
                                       :console-writer #(swap! output conj %)})
        source (first (keys (:clock/subscriptions @session)))]
    (loader/load-source! session "(|> (time:in) (event:substitute 7) (history 2) console:out)")
    (let [history-source (first (remove #{source} (keys (:clock/subscriptions @session))))]
      (dotimes [_ 3] (clock/tick-clock! session history-source (constantly 1000)))
      (is (= [[7] [7 7]] (mapv :value @output))))))

(deftest retained-and-live-traces-use-native-subscriptions
  (let [session (project/open-project {:file "examples/clocks.lain"})]
    (loader/load-source! session "(define retained (trace:downstream-retained fast))
                                  (define live (trace:observe-live slow 'downstream))")
    (let [traces (filter (comp :changes-only? val) (:trace/subscriptions @session))]
      (is (= #{true false} (set (map (comp :retained? val) traces))))
      (is (every? #(= :downstream (get-in (val %) [:request :direction])) traces)))))

(deftest replay-reads-a-retained-trace-frame
  (let [session (project/open-project {:file "examples/clocks.lain"})]
    (loader/load-source! session "(define frames (|> (trace:downstream-retained fast) (history 3)))")
    (runtime/refresh-trace-subscriptions! session)
    (let [request {:kind :trace-frame :name "frames" :index 0}
          frame (api/inspect session request)
          source (first (keys (:clock/subscriptions @session)))]
      (is (seq (:nodes frame)))
      (clock/tick-clock! session source)
      (is (= frame (api/inspect session request)))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"No graph"
                            (api/inspect session (assoc request :index 1)))))))

(deftest native-combinators-connect-and-filter
  (let [output (atom [])
        session (project/open-project {:file "examples/hello.lain"
                                       :console-writer #(swap! output conj %)})]
    (loader/load-source! session "(|> (|> 7) (compose) (switch (network [x] true)) console:out)
                                  (|> 8 (switch (network [x] false)) console:out)")
    (is (= [7] (mapv :value @output)))))

(deftest quoted-keys-connect-live-struct-fields
  (let [output (atom [])
        session (project/open-project {:console-writer #(swap! output conj %)})
        loaded (loader/load-source!
                session
                "(let-cell [value]
                   (define reading (struct (quote unit) 'celsius))
                   (p:slot 'temperature value reading)
                   (-> 42 value)
                   (|> reading (slot 'temperature) console:out))")]
    (is (nil? (get-in loaded [:load-result :error])))
    (is (= [42] (mapv :value @output)))))

(deftest imports-use-the-entry-directory-in-files-and-in-the-live-session
  (let [dir (Files/createTempDirectory "lain-import" (make-array FileAttribute 0))
        file #(.toFile (.resolve dir ^String %))
        out (atom [])]
    (try
      (spit (file "math.lain") "(define triple (network [x] (* 3 x)))")
      (spit (file "input.lain") "(define sample (ttms:init 3 1))")
      (spit (file "main.lain")
            "(load-lain \"lain:ttms\")
             (load-lain \"math.lain\")
             (console:out (triple 14))")
      (let [s (project/open-project {:file (file "main.lain") :console-writer #(swap! out conj (:value %))})
            submit #(project/submit-source! s {:source % :client-id "repl"})]
        (try
          (is (= [42] @out))
          (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Failed to import absent.lain"
                                (submit "(load-lain \"absent.lain\")")))
          (submit "(load-lain \"lain:ttms\") (load-lain \"input.lain\")
                   (console:out (triple sample))")
          (is (= [42 9] @out))
          (finally (project/close! s))))
      (spit (file "main.lain") "(load-lain \"lain:typo\")")
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Failed to import lain:typo"
                            (project/open-project {:file (file "main.lain")})))
      (finally
        (doseq [f (.listFiles (.toFile dir))] (Files/delete (.toPath f)))
        (Files/delete dir)))))

(deftest reflection-can-be-imported-as-a-source-library
  (let [s (project/open-project {})]
    (try
      (project/submit-source! s {:source "(load-lain \"lain:reflection\")
                                           (load-lain \"lain:reflection\")"})
      (is (contains? (:session/extensions @s) :lain/reflection))
      (finally (project/close! s)))))

(deftest undefined-scans-installed-lexical-calls-and-pipe-stages
  (let [s (project/open-project {})
        submit #(project/submit-source! s {:source % :client-id "live"})
        missing #(set (map :operator (api/inspect s {:kind :unresolved-operators})))]
    (try
      (submit "(define outer (network [x] (nested x)))")
      (is (empty? (missing)))
      (submit "(define value (outer 4)) (|> 3 stage)")
      (is (= '#{nested stage} (missing)))
      (submit "(define nested (network [x] (+ x 1)))")
      (is (= '#{stage} (missing)))
      (submit "(define stage (network [x] (+ x 2)))")
      (is (empty? (missing)))
      (finally (project/close! s)))))

(deftest supported-readings-match-the-world-observation-and-terminal-output
  (let [output (atom [])
        s (project/open-project {:console-writer #(swap! output conj %)})
        source "(load-lain \"lain:ttms\")
                (define lag (ttms:init 2 1))
                (define sense (network [x] (+ x 5)))
                (define selected (premise-closure sense 'meter 1))
                (define reading (selected lag))
                (define next-value (+ reading 1))
                (console:out next-value)"
        submit! (fn [text]
                  (let [result (project/submit-source! s {:source text :client-id "test"})]
                    (is (nil? (:error result)) (:error result))
                    (is (empty? (:runtime/errors @s)))
                    (api/capture-world s)))]
    (try
      (let [w1 (submit! source)
            w2 (submit! "(ttms:send lag 2 3)")
            w3 (submit! "(ttms:send lag 3 2)")]
        (is (= [8 9 8] (mapv :value @output)))
        (is (= (repeat 3 {:meter 1}) (map :premise-epochs @output)))
        (doseq [[w tick expected] [[w1 1 8] [w2 2 9] [w3 3 8]]]
          (let [{:keys [status value evidence]} (api/observe-world w 'next-value)]
            (is (= :ready status))
            (is (event/event-projection? value))
            (is (= expected (event/reading value)))
            (is (= #{tick} (set (map :timestamp (event/evidence value)))))
            (is (= #{:meter} (set (map :support/premise evidence))))
            (is (= #{['lag tick]} (:event-dependencies (nth @output (dec tick))))))))
      (finally (project/close! s)))))

(deftest conditional-changes-remove-the-prior-branch-from-console-evidence
  (let [output (atom [])
        s (project/open-project {:console-writer #(swap! output conj %)})]
    (try
      (doseq [text ["(load-lain \"lain:ttms\")
                     (define g (ttms:init true 1))
                     (define x (ttms:init 2 1))
                     (define reading (if g (+ x 5) 42))
                     (console:out (+ reading 1))"
                    "(ttms:send g 2 false)"
                    "(ttms:send x 2 10)"
                    "(ttms:send g 3 true)"]]
        (let [result (project/submit-source! s {:source text :client-id "test"})]
          (is (nil? (:error result)) (:error result))))
      (is (= [8 43 16] (mapv :value @output)))
      (is (= [#{['g 1] ['x 1]} #{['g 2]} #{['g 3] ['x 2]}]
             (mapv :event-dependencies @output)))
      (finally (project/close! s)))))

(deftest temporal-guard-and-arm-agree-between-live-query-world-and-console
  (doseq [[body inactive]
          [["(define y (read (if h (sense lag) 42)))" {:read 1}]
           ["(define y (if (sense h) (read lag) 42))" {:sensor 1}]]]
    (let [emitted (atom [])
          s (project/open-project {:console-writer #(swap! emitted conj %)})
          source (str "(load-lain \"lain:ttms\")
                       (define lag (ttms:init 2 1))
                       (define h (ttms:init true 10))
                       (define sense (premise-closure (network [x] x) 'sensor 1))
                       (define read (premise-closure (network [x] (+ x 0)) 'read 1)) "
                      body " (console:out y)")
          both {:read 1 :sensor 1}]
      (try
        (doseq [[expr expected premises] [[source 2 both]
                                          ["(ttms:send h 11 false)" 42 inactive]
                                          ["(ttms:send lag 2 3)" 42 inactive]
                                          ["(ttms:send h 12 true)" 3 both]]]
          (let [result (project/submit-source! s {:source expr :client-id "test"})
                {:keys [cell status evidence]} (api/observe-world (api/capture-world s) 'y)
                live (output/supported-result (:program/net @s) cell)]
            (is (nil? (:error result)) (:error result))
            (is (= :ready status))
            (is (= (set (keys premises)) (set (map :support/premise evidence))))
            (is (= [expected premises] ((juxt :value :premise-epochs) live)))
            (is (= [expected premises] ((juxt :value :premise-epochs) (last @emitted))))))
        (is (= [2 42 3] (mapv :value @emitted)))
        (finally (project/close! s))))))
