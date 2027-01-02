(in-ns 'workers.trial)
(require '[clojure.java.shell :as shell]
         '[propagators.infra.datastructures.event :as event])

(defn from-branch [sha file]
  (let [{:keys [exit out]} (shell/sh "git" "show" (str sha ":dev/workers/" file))]
    (assert (zero? exit) (str "Fetch the research commit " sha))
    (str/replace out "(load-lain \"lain:ddb\")" "")))

(defn two-readings [base]
  (let [s (atom base)]
    (doseq [[label src expected]
            [[:initial (from-branch "5ce3595e4f8f32c1e26a34a968f7944cfea17837" "learning.lain") '[[increment twice]]]
             [:change-x "(ttms:send x 1 6)" '[[double twice]]]
             [:change-y "(ttms:send y 1 4)" '[[double plus]]]
             [:restore-x "(ttms:send x 2 4)" '[[increment plus]]]
             [:stale "(ttms:send x 1 6)" '[[increment plus]]]
             [:same "(ttms:send x 3 4)" '[[increment plus]]]
             [:impossible "(ttms:send y 2 12)" []]
             [:restore-y "(ttms:send y 3 6)" '[[increment twice]]]]]
      (compare-case (submit s src) (keyword (str "two-" (name label)))
                    [(if (seq expected) 'completed 'unsatisfiable) expected]))))

(defn generated [base]
  (let [s (atom base)
        propose (fn [k]
                  (when (> k 1) (submit s (str "(ttms:send demand " (dec k) " 1)")))
                  (let [n (:program/net @s)
                        id (env/resolve-binding-id n (:program/env @s) 'factor)
                        factors (event/active-facts (net/network-cell-content n id))
                        x (event/event-value (first factors))]
                    (assert (and (= 1 (count factors)) (= k x)))
                    (submit s (format "(define transform ((hypo-net 'times-%d) [x] (* x %d)))" x x))))]
    (submit s (from-branch "f7c4f733396b312be74cca5d655ca24769bde95f" "propose.lain"))
    (doseq [k (range 1 5)]
      (compare-case (propose k) (keyword (str "gen-" k))
                    (if (= k 4) '[completed [[times-4]]] '[pending []])))
    (compare-case (submit s "(ttms:send target 1 9)") :gen-nine '[completed [[times-3]]])
    (compare-case (submit s "(ttms:send target 2 15)") :gen-fifteen '[pending []])
    (compare-case (submit s "(ddb:close goal)") :gen-close '[unsatisfiable []])
    (compare-case (propose 5) :gen-expand '[completed [[times-5]]])))

(let [s (project/open-project {})]
  (try
    (let [base (submit s (str "(load-lain \"lain:ddb\")\n" orders))]
      (two-readings base)
      (generated base))
    (finally (project/close! s) (shutdown-agents))))
