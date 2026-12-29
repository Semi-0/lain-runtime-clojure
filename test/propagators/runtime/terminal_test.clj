(ns propagators.runtime.terminal-test
  (:require [clojure.test :refer [deftest is]]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.runtime.session.clock :as clock]))

(deftest clock-pipe-preserves-events
  (let [output (atom [])
        session (project/open-project {:file "examples/hello.lain"
                                       :console-writer #(swap! output conj %)})
        source (first (keys (:clock/subscriptions @session)))]
    (is (some? source))
    (clock/tick-clock! session source (constantly 1000))
    (clock/tick-clock! session source (constantly 2000))
    (is (= ["let's all love lain" "let's all love lain"] (mapv :value @output)))
    (is (= [[:clock-1-enabled] [:clock-1-enabled]] (mapv :premises @output)))))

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
                (trace fast :both g)
                (|> g (visualize (struct :layout :stress :stress-node-spacing 2.2))
                    console:out))")
    (is (some #(= 2.2 (get-in % [:value :terminal/options :stress-node-spacing]))
              @output))))
