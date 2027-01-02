(in-ns 'workers.trial)
(require '[propagators.infra.cells.merge :as cm]
         '[propagators.infra.cells.cell :as cell]
         '[propagators.runtime.situation :as sit]
         '[propagators.runtime.world :as world])

;; Each update describes one candidate only. No path, clause or assignment.
(defrecord Vote [id option win? weight])
(defrecord Candidates [source options seen counts])
(defrecord Reading [status row])
(defrecord Meter [attempts latest])

(defn add-vote [bank {:keys [id option win? weight]}]
  (if (or ((:seen bank) id) (not (contains? (:counts bank) option)))
    bank
    (-> bank (update :seen conj id)
        (update-in [:counts option (if win? 0 1)] + weight))))

(defn select-value [{:keys [source options counts]}]
  (let [score (fn [x] (let [[w l] (counts x)] (/ (inc w) (+ 2 w l))))
        v (reduce #(if (> (score %2) (score %1)) %2 %1) options)]
    {:premise [source v] :value v}))

(defn bank [source options]
  (->Candidates source options #{} (zipmap options (repeat [0 0]))))

(defn cell-handlers [f]
  (let [ordinary cm/cell-merge strongest cm/strongest-value]
    (with-redefs [cm/cell-merge
                  (fn [old incoming n]
                    (cond
                      (and (instance? Candidates old) (instance? Vote incoming))
                      (add-vote old incoming)
                      (and (instance? Meter old) (instance? Reading incoming))
                      (->Meter (inc (:attempts old)) incoming)
                      :else (ordinary old incoming n)))
                  cm/strongest-value
                  (fn [content n]
                    (if (instance? Candidates content)
                      (select-value content)
                      (strongest content n)))]
      (f))))

(defn observer [origin checks choices peers]
  (fn [inputs [meter & local] n]
    (let [selected (mapv #(net/network-cell-strongest n %) inputs)
          row (mapv :value selected)
          assignment (into {} (map :premise selected))
          s (reduce (fn [s [ref x]] (sit/extend s (world/tell ref x)))
                    origin (map :premise selected))
          {:keys [pending? failed? proof]} (facts/inspect s checks choices assignment)
          status (cond failed? :conflict pending? :pending :else :satisfied)
          causes (if failed? (:literals proof) assignment)
          report (msg/message meter (->Reading status row))]
      (if (= status :pending)
        [report]
        (into [report]
              (mapcat (fn [dest peer {:keys [cell]}]
                        (when (contains? causes cell)
                          (let [vote (->Vote (ids/new-node-id) (causes cell)
                                             (not failed?) (if failed? (/ 1 (count causes)) 1))]
                            (cond-> [(msg/message dest vote)]
                              peer (conj (msg/message peer vote)))))) local peers choices))))))

(defn autonomous [root q mode seed run]
  (let [origin (sit/initial (world/speculative root))
        groups (vec (repeatedly 4 #(vec (repeatedly 3 ids/new-node-id))))
        meters (vec (repeatedly 4 ids/new-node-id))
        slices (mapv #(-> q (half-domain 0 (quot % 2)) (half-domain 1 (mod % 2))) (range 4))
        init (fn [n i]
               (reduce (fn [n [axis id {:keys [cell values]}]]
                         (let [options (if (= mode :ties)
                                         (let [rng (java.util.Random. (+ seed (* 17 i) (* 97 axis)))]
                                           (mapv second (sort-by first (mapv #(vector (.nextDouble rng) %) values))))
                                         values)
                               content (bank cell options)]
                           (nb/install-cell n id content (cm/strongest-value content n))))
                       (nb/install-cell n (meters i) (->Meter 0 nil) (->Meter 0 nil))
                       (map vector (range) (groups i) (:choices (slices i)))))
        install (fn [[n tasks] i]
                  (let [own (groups i)
                        peers (when (= mode :peer) (groups (bit-xor i 2)))
                        step (observer origin (:checks q) (:choices (slices i))
                                       (or peers (repeat nil)))
                        [id next-net] ((prop/construct-propagator ::observe step own
                                        (into [(meters i)] (concat own peers))) n)]
                    [next-net (conj tasks id)]))
        [n tasks] (reduce install [(reduce init net/empty-net (range 4)) []] (range 4))
        execution (run (set tasks) {:tasks tasks :network n :budget 96})
        settled (:network execution)
        results (mapv #(net/network-cell-content settled %) meters)
        status (:status execution)]
    (assert (and (empty? (:failures execution)) (#{:paused :completed} status)))
    (doseq [i (range 4) [id choice] (map vector (groups i) (:choices (slices i)))]
      (let [b (net/network-cell-content settled id)]
        (assert (= (set (:values choice)) (set (:options b))))
        (assert (= (select-value b) (net/network-cell-strongest settled id)))))
    (let [rows (mapv (fn [g] (mapv #(:value (net/network-cell-strongest settled %)) g)) groups)
          verified (keep-indexed (fn [i {:keys [latest]}]
                                   (when (and (= :satisfied (:status latest))
                                              (= (rows i) (:row latest))) (rows i))) results)]
      {:status (cond (= status :paused) :budget
                     (= 4 (count verified)) :satisfied
                     (some #(= :pending (:status (:latest %))) results) :pending
                     :else :stalled)
       :answers (vec verified)
       :tells (* 3 (reduce + (map :attempts results)))})))

(defn benchmark-cells [threads base [kind _ expected :as fixture] reverse? parallel]
  (let [[root _] (prepare base fixture)
        q (assoc (first (facts/questions root)) :all? false)
        topology #(vec (app/application-topologies (:program/net root)))
        before (topology)
        modes [:relay :local :peer :ties]]
    (assert (and (:closed? q) (seq before) (= 3 (count (:choices q)))))
    (doseq [i (range 5) mode (if (= reverse? (odd? i)) modes (reverse modes))]
      (let [seed (+ i (if reverse? 100 0))
            start (counters threads)
            out (if (= :relay mode)
                  (execute root q :relay parallel)
                  (autonomous root q mode seed parallel))
            [cpu alloc wall] (mapv - (counters threads) start)
            result (if (= :relay mode)
                     (let [counts (check out expected (if (seq expected) #{'satisfied} #{'unsatisfiable}))]
                       {:answers expected :tells (:tells counts)
                        :status (if (seq expected) :satisfied :unsatisfiable)})
                     out)]
        (assert (= before (topology)))
        (assert (every? (set expected) (:answers result)))
        (when (= :satisfied (:status result))
          (assert (= (frequencies expected) (frequencies (:answers result)))))
        (when (and (zero? i) (not= :relay mode))
          (with-redefs [ddb/evaluate (fn [& _] (throw (ex-info "Solver called" {})))]
            (assert (= result (autonomous root q mode seed parallel)))))
        (when (pos? i)
          (prn (assoc (dissoc result :answers) :solved (count (:answers result))
                      :case kind :mode mode :trial seed :bytes alloc :wall-ns wall :cpu-ns cpu))
          (flush))))))

(cell-handlers
 (fn []
   (let [b (bank :x [1 2])
         v (->Vote :event 1 false 1/2)
         b1 (cm/cell-merge b v net/empty-net)]
     (assert (= b1 (cm/cell-merge b1 v net/empty-net)))
     (assert (= 1 (:value (select-value b))))
     (assert (= 2 (:value (cm/strongest-value b1 net/empty-net)))))
   (if (#{"hard" "combined" "stages"} (nth *command-line-args* 2))
     (load-file "dev/workers/hard.clj")
     (main true (= "reverse" (last *command-line-args*)) benchmark-cells))))
