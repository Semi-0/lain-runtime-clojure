(ns propagators.runtime.world-language-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [propagators.infra.experimental.visualization.data :as data]
            [propagators.infra.network :as net]
            [propagators.runtime.project :as project])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest executable-world-examples
  (doseq [[file value] [["examples/worlds/branch.lain" [11 8 11 :pending 2]]
                        ["examples/worlds/rewrite.lain" [11 8 10]]]]
    (let [outputs (atom [])
          session (project/open-project {:file file :console-writer #(swap! outputs conj %)})]
      (try
        (is (= [value] (mapv (comp data/payload :value) @outputs)) file)
        (finally (project/close! session))))))

(deftest disposable-trials-and-alternatives
  (let [root (.toFile (Files/createTempDirectory "lain-world-language-"
                                                 (make-array FileAttribute 0)))
        manifest (io/file root "lain.edn")
        entry (io/file root "main.lain")]
    (try
      (spit manifest "{:world true}")
      (spit entry "(let-cell [x]
                    (define squared (* x x))
                    (define w (world:current))
                    (define forks (world:alternatives w (data:vector (tell x 1) (tell x 2))))
                    (data:vector (world:once w (tell x 3) (cell:reference squared))
                      (data:get (world:observe (data:get forks 1) (cell:reference squared)) :value)
                      (data:get (world:inspect w (cell:reference x)) :status)))")
      (let [session (project/open-project {:file entry})]
        (try
          (let [{:keys [program/net compiled]} @session
                result (net/network-cell-strongest net (:cell compiled))]
            (is (= [9 4 :pending] (data/payload result))))
          (finally (project/close! session))))
      (finally
        (doseq [f [entry manifest root]] (.delete f))))))
