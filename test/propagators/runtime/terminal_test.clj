(ns propagators.runtime.terminal-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [propagators.runtime :as runtime]
            [propagators.runtime.api :as api]
            [propagators.runtime.project :as project]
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
