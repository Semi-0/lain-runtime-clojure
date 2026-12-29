(ns propagators.runtime.terminal-test
  (:require [clojure.test :refer [deftest is]]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.clock :as clock]))

(deftest clock-pipe-preserves-events
  (let [output (atom [])
        session (project/open-project {:file "examples/hello.lain"
                                       :console-writer #(swap! output conj %)})
        source (first (keys (:clock/subscriptions @session)))]
    (is (some? source))
    (clock/tick-clock! session source (constantly 1000))
    (clock/tick-clock! session source (constantly 2000))
    (is (= ["let's all love lain" "let's all love lain"] (mapv :value @output)))))
