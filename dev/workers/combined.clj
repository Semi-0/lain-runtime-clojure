(in-ns 'workers.trial)

(defn in-slice? [slice row]
  (and (= (count row) (count (:choices slice)))
       (every? true? (map #(contains? (set (:values %1)) %2) (:choices slice) row))))

(defn relay-result [root q slices run]
  (let [out (if (and (>= (count (:choices q)) 2)
                     (every? #(> (count (:values %)) 1) (take 2 (:choices q))))
              (execute root q :relay run)
              ;; Small domains may have only one axis to partition.
              (let [cells (mapv (fn [_] (ids/new-node-id)) slices)
                    install (fn [[n tasks] [id slice]]
                              (let [step (fn [_ _ _] [(msg/message id (run-question root slice []))])
                                    [pid g] ((prop/construct-propagator ::evaluate step [] [id]) n)]
                                [g (conj tasks pid)]))
                    [g ids] (reduce install [(nb/install-cells cells) []] (map vector cells slices))
                    settled (runner/completed-network (run (set ids) {:tasks ids :network g}))]
                (mapv #(net/network-cell-strongest settled %) cells)))
        reports (mapv :report out)]
    {:rows (mapv #(first (:answers %)) reports)
     :statuses (mapv #(keyword (:status %)) reports)
     :tells (reduce + (map :tells reports))}))

(defn validate [slices expected pending result]
  (assert (= (count slices) (count (:statuses result)) (count (:rows result))))
  (doseq [[slice status row] (map vector slices (:statuses result) (:rows result))]
    (let [matches (set (filter #(in-slice? slice %) expected))
          waiting (or (not (:closed? slice)) (some #(in-slice? slice %) pending))]
      (assert (cond (seq matches) (and (= status :satisfied) (matches row))
                    waiting (and (= status :pending) (nil? row))
                    :else (and (= status :unsatisfiable) (nil? row)))
              [matches status row waiting]))))

(defn measure-question [threads root q slices label expected pending reverse? parallel rounds]
  (let [topology #(vec (app/application-topologies (:program/net root)))
        before (topology)
        modes [:relay :hard :structural :combined]]
    (assert (and (seq before) (nil? (:limit q))))
    (doseq [i (range (inc rounds)) mode (if (= reverse? (odd? i)) modes (reverse modes))]
      (let [start (counters threads)
            out (if (= mode :relay) (relay-result root q slices parallel)
                    (run-paths root q mode parallel slices))
            [cpu alloc wall] (mapv - (counters threads) start)]
        (validate slices expected pending out)
        (assert (= before (topology)))
        (when (and (zero? i) (not= mode :relay))
          (with-redefs [ddb/evaluate (fn [& _] (throw (ex-info "Unexpected solver" {})))]
            (assert (= out (run-paths root q mode serial slices)))))
        (when (pos? i)
          (prn {:case label :mode mode :relation (if (:relation q) 1 0)
                :trial (+ i (if reverse? 100 0)) :tells (:tells out)
                :wall-ns wall :bytes alloc :cpu-ns cpu})
          (flush))))))

(defn combined [threads base [kind _ expected :as fixture] reverse? parallel]
  (let [[root _] (prepare base fixture)
        q (assoc (first (facts/questions root)) :all? false :activation-budget 512)]
    (assert (:closed? q))
    (measure-question threads root q (partitions q) kind expected [] reverse? parallel 4)))

;; A failed option is still legal in another context. Its posterior mean
;; falls below an unseen alternative. Neither score can override a proof.
(let [d (assoc (->Domain :c [1 2 3] (->Context {:a 1} nil) {}) :bayes true)
      add #(cm/cell-merge %1 %2 net/empty-net)
      pick #(-> (cm/strongest-value % net/empty-net) :premise second)
      failed (add d (->Reject 1 {:a 1}))
      changed (add failed (->Context {:a 2} nil))
      blocked (add changed (->Structural {2 [{:a 2}]}))]
  (assert (= 1 (pick d)))
  (assert (= 3 (pick (add d (->Reward 3)))))
  (assert (= 2 (pick (add failed (->Reward 1)))))
  (assert (= 2 (pick changed)))
  (assert (= 3 (pick blocked)))
  (assert (= 1 (pick (add blocked (->Reject 3 {:a 2})))))
  (assert (= failed (add failed (->Reject 1 {:a 1})))))

(if (= "stages" (nth *command-line-args* 2))
  (load-file "dev/workers/stages.clj")
  (main true (= "reverse" (nth *command-line-args* 3)) combined))
