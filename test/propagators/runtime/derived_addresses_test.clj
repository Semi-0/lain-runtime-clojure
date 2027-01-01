(ns propagators.runtime.derived-addresses-test
  (:require [clojure.test :refer [deftest is]]
            [propagators.infra.ids :as ids]
            [propagators.runtime.ids :as runtime]))

(deftest ddb-report-fields-retain-their-addresses
  (let [report (ids/new-node-id)]
    (doseq [slot [:value :answers :premises :tree :conflicts :nogoods]]
      (let [key [:compiler-2-runtime :ddb/field report slot]]
        (is (= (ids/->NodeId (java.util.UUID/nameUUIDFromBytes (.getBytes (pr-str key) "UTF-8")))
               (runtime/stable-node-id :ddb/field report slot)))))))
