(in-ns 'workers.trial)

(defn choice-plan [n callable]
  (let [arity (count (:compiler-2/input-description callable))]
    (case arity
      1 {:order (policy n callable)}
      3 {:plan (#'continuation/application n callable 3)}
      (throw (ex-info "Expected an ordering or a partition policy" {:arity arity})))))

(defn volume [q] (reduce *' 1 (map (comp count :values) (:choices q))))

(defn offer [plans volume slots {:keys [cell values]}]
  (if-let [plan (:plan (plans cell))]
    (let [{:keys [priority order]} (#'continuation/invoke plan [values volume slots])]
      (when-not (and (nat-int? priority) (vector? order)
                     (= (frequencies order) (frequencies values))
                     (or (zero? priority) (and (> slots 1) (> (count order) 1))))
        (throw (ex-info "Invalid choice offer" {:priority priority :order order})))
      [priority order])
    [0 values]))

(defn split-choices [plans q slots]
  (let [offers (mapv (partial offer plans (volume q) slots) (:choices q))
        q (update q :choices #(mapv (fn [choice [_ order]] (assoc choice :values order)) % offers))
        priority (apply max (map first offers))]
    (if (zero? priority)
      [q]
      (let [axis (first (keep-indexed #(when (= priority (first %2)) %1) offers))
            left (quot slots 2)]
        (into (split-choices plans (half-domain q axis 0) left)
              (split-choices plans (half-domain q axis 1) (- slots left)))))))

(def ^:dynamic *timing* nil)

(defn dispatch-choices [pool width root q plans]
  (let [parts (split-choices plans q width)
        order (fn [cell] (or (:order (plans cell)) first))]
    (assert (and (<= 1 (count parts) width) (= (volume q) (reduce + (map volume parts)))))
    (when *timing* (reset! *timing* (System/nanoTime)))
    (binding [generic/*pair-budget* 8192]
      (assoc (run-slices pool width root parts order) :leaves (count parts)))))

(defn partition-run [pool width root]
  (binding [*parallel-dispatch* (partial dispatch-choices pool width)
            *compile-policy* choice-plan]
    (wired root 'declared)))

(defn check-demo [base pools source]
  (let [demo (-> (slurp "dev/workers/choose-partition.lain")
                 (str/replace "(load-lain \"partition.lain\")" source)
                 (str/replace "(load-lain \"lain:ddb\")" ""))
        expected [[1 4] [2 3] [3 2] [4 1]]]
    (doseq [[script leaves] [[demo 2]
                             [(str/replace demo "partition 8" "partition 16") 1]
                             [(str/replace demo "(choose x (adaptive-partition 8))" "(choose x newest)") 2]]]
      (let [root (submit (atom base) script)
            out (partition-run (first (pools 4)) 4 root)]
        (assert (and (= leaves (:leaves out))
                     (= (frequencies expected) (frequencies (:answers out)))) out)
        (prn out)))
    ;; Try an invalid candidate order through the actual Lain policy.
    (let [bad (str/replace demo "'order candidates" "'order (data:vector)")
          root (submit (atom base) bad)]
      (assert (try (partition-run (first (pools 4)) 4 root) false
                   (catch clojure.lang.ExceptionInfo e
                     (= "Invalid choice offer" (.getMessage e))))))
    ;; Compare every assignment in each odd-sized partition, including
    ;; infeasible assignments which answer-only tests cannot detect.
    (let [odd (str/replace demo "(range 1 4)" "(range 1 5)")
          root (submit (atom base) odd)
          rows (fn [q] (let [[xs ys] (map :values (:choices q))]
                         (for [x xs y ys] [x y])))
          dispatch (fn [_ q plans]
                     (doseq [width [1 2 3 4 8]]
                       (let [parts (split-choices plans q width)]
                         (assert (= (frequencies (rows q)) (frequencies (mapcat rows parts))))
                         (assert (<= 1 (count parts) width)))))]
      (binding [*parallel-dispatch* dispatch *compile-policy* choice-plan]
        (wired root nil)))))

(defn measure-partitions [base pools n kind reverse? profile?]
  (let [[_ src answers] (problem kind n)
        strategy (apply str (for [x '[a b c]] (str " (choose " x " (adaptive-partition 1024))")))
        root (submit (atom base) (str src strategy " (ddb:solve-all goal) (ddb:close goal)"))
        topology #(vec (app/application-topologies (:program/net root)))
        snapshot (topology)]
    (assert (seq snapshot))
    (doseq [i (range -1 4)
            width (if (= reverse? (odd? i)) [1 2 4 8] [8 4 2 1])]
      (let [[pool threads] (pools width)
            split (when profile? (atom nil))
            before (counters threads)
            out (binding [*timing* split] (partition-run pool width root))
            [cpu alloc wall] (mapv - (counters threads) before)]
        (assert (= (frequencies answers) (frequencies (:answers out))) [kind width out])
        (when (pos? i)
          (when split
            (binding [*out* *err*]
              (println "prepared" n (name kind) width i (- @split (last before)) wall)))
          (println "run" n (name kind) width i wall cpu alloc (:tells out)
                   (count answers) (:leaves out) (:threads out))
          (flush))))
    (assert (= snapshot (topology)))))

(defn partition-study [base pools size workload order]
  (let [source (slurp "dev/workers/partition.lain")
        reverse? (= order "reverse")
        kinds (if (= workload "batch") [:triples :chain :unsat] [(keyword workload)])]
    (hard-handlers
     (fn []
       (with-redefs [generic/feedback indexed-feedback]
         (if (= order "demo")
           (check-demo base pools source)
           (let [program (submit (atom base) source)]
             (doseq [kind (if reverse? (reverse kinds) kinds)]
               (measure-partitions program pools (parse-long size) kind reverse? (= order "profile"))))))))))
