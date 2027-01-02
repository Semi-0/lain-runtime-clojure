(in-ns 'workers.trial)

;; Preference and tentative coordinates belong to this immutable snapshot.
(def mode (nth *command-line-args* 4 nil))
(def async? (boolean (#{"async" "stale"} mode)))
(def ^:dynamic *reused* nil)
(defrecord Preference [ranks])
(defrecord Coordinate [axis candidate tag])
(defrecord Answers [rows])

(defn local-handlers [run]
  (let [ordinary cm/cell-merge]
    (with-redefs [cm/cell-merge
                  (fn [old incoming n]
                    (cond
                      (or (instance? Preference incoming) (instance? Coordinate incoming)) incoming
                      (instance? Answers old) (update old :rows conj incoming)
                      :else (ordinary old incoming n)))]
      (run))))

;; The pure finite fixtures have homogeneous support keys at every wire.
;; Use projections of those keys instead of scanning the output for each input.
(defn indexed-feedback [out]
  (let [tags (keys (:by-support out))
        ks (set (keys (first tags)))
        _ (assert (every? #(= ks (set (keys %))) tags))
        subsets (reduce (fn [xs k] (into xs (map #(conj % k) xs))) [#{}] ks)
        index (into #{} (for [tag tags subset subsets] (select-keys tag subset)))]
    (generic/->Restrict (fn [s _] (contains? index s)))))

(defn prefer [{:keys [cell values]} policy]
  (fn [_ [dest] n]
    (let [supports (:by-support (net/network-cell-strongest n cell))
          live (filterv #(contains? supports {cell %}) values)]
      (when (seq live)
        (let [head (policy live)
              ranks (zipmap (cons head (remove #{head} live)) (range))]
          [(msg/message dest (->Preference ranks))])))))

;; Each axis independently selects its coordinate. A common order over
;; supported tuples prevents independent marginal minima inventing a row.
(defn decide [axis goal expected refs preferences]
  (fn [_ [dest] n]
    (let [ranks (mapv #(:ranks (net/network-cell-strongest n %)) preferences)
          rows (:by-support (net/network-cell-strongest n goal))]
      (when (and (seq rows) (every? some? ranks))
        (let [eligible (for [[tag v] rows :when (= v expected)
                             :let [rank (mapv #(get %1 (get tag %2)) ranks refs)]
                             :when (every? some? rank)]
                         [rank tag])]
          (when-let [[_ winner] (first (sort-by first eligible))]
            [(msg/message dest (->Coordinate axis (get winner axis) winner))]))))))

(defn verify-tag [root q goal expected refs picks log]
  (let [origin (sit/initial (world/speculative root))]
    (fn [_ _ n]
      (let [coordinates (mapv #(net/network-cell-strongest n %) picks)
            tag (into {} (map (juxt :axis :candidate) coordinates))]
        (when (and (every? #(= tag (:tag %)) coordinates)
                   (= expected (get (:by-support (net/network-cell-strongest n goal)) tag)))
          (let [child (reduce #(sit/extend %1 (world/tell %2 (get tag %2))) origin refs)
                outcome (facts/inspect child (:checks q) (:choices q) tag)]
            (assert (not (or (:failed? outcome) (:pending? outcome))) outcome)
            [(msg/message log (mapv tag refs))
             ;; Enumeration consumes a witness, never records a nogood.
             (msg/message goal (generic/->Restrict (fn [s _] (not= s tag))))]))))))

(defn attach [[n jobs] [kind installer]]
  (let [[pid g] (installer n)]
    [g (conj jobs [pid kind])]))

(defn same-graph [root q policies]
  (let [choices (:choices q)
        refs (mapv :cell choices)
        {:keys [left expected]} (first (:checks q))
        goal (get-in q [:relation :definitions left] left)
        _ (assert (and (:closed? q) (true? expected) (= 1 (count (:checks q)))))
        [base tasks] (generic/wire (:program/net root) (:program/env root) choices (:relation q))
        prefs (mapv (fn [_] (ids/new-node-id)) choices)
        picks (mapv (fn [_] (ids/new-node-id)) choices)
        log (ids/new-node-id)
        base (reduce (fn [g {:keys [cell values]}]
                       (if (instance? workers.generic.Domain (net/network-cell-content g cell))
                         g
                         (generic/seed g cell (into {} (for [x values] [{cell x} x])))))
                     base choices)
        seed (reduce nb/ensure-cell (nb/install-cell base log (->Answers []) (->Answers []))
                     (concat picks prefs refs))
        initial (mapv (fn [id] [id :constraint]) tasks)
        extra (concat
               (map (fn [choice id]
                      [:choice (prop/construct-propagator ::prefer
                                  (prefer choice (policies (:cell choice))) [(:cell choice)] [id])])
                    choices prefs)
               (map (fn [id axis]
                      [:decision (prop/construct-propagator ::coordinate
                                    (decide axis goal expected refs prefs) (conj prefs goal) [id])]) picks refs)
               [[:verify (prop/construct-propagator ::witness
                           (verify-tag root q goal expected refs picks log)
                           (conj picks goal) [goal log])]])
        [g jobs] (reduce attach [seed []] extra)]
    [g (into (subvec jobs 0 (count choices)) initial) (into {} (concat jobs initial)) log goal]))

(def ^:dynamic *events* nil)

(defn traced-run [kinds run]
  (let [evaluate runner/evaluate-propagator
        driver (Thread/currentThread)
        counts (atom {})
        record (fn [phase content]
                 (when (instance? workers.generic.Domain content)
                   (assert (= (not async?) (identical? driver (Thread/currentThread))) phase)
                   (swap! counts update :threads (fnil conj #{}) (.getId (Thread/currentThread)))
                   (swap! counts update phase (fnil inc 0))))
        merge-cell cm/cell-merge
        strongest cm/strongest-value]
    (with-redefs [cm/cell-merge (fn [old incoming n]
                                  (record :merge old)
                                  (merge-cell old incoming n))
                  cm/strongest-value (fn [content n]
                                       (record :strongest content)
                                       (strongest content n))
                  runner/evaluate-propagator
                  (fn [id g k]
                    (if-let [kind (kinds id)]
                      (let [start (System/nanoTime)]
                        (evaluate id g (assoc k :success
                          (fn [v net]
                            (when (seq (:activation-result v))
                              (swap! *events* conj [kind id (.getId (Thread/currentThread))
                                                   start (System/nanoTime)]))
                            ((:success k) v net)))))
                      (evaluate id g k)))]
      (let [out (run)]
        (assert (pos? (get @counts :merge 0)))
        (assert (= (:merge @counts) (:strongest @counts)))
        (binding [*out* *err*]
          (println "domain" (:merge @counts) (:strongest @counts)
                   (count (:threads @counts)) (:retries out 0)))
        out))))

(defn overlap [events a b]
  (boolean
   (some (fn [[kind id worker start end]]
           (and (= kind a)
                (some (fn [[other pid thread t u]]
                        (and (= b other) (not= id pid) (not= worker thread)
                             (< (max start t) (min end u)))) events))) events)))

;; Only a fixed, closed question with shrinking support sets. Forward
;; images of supersets and their reverse projections remain upper bounds.
(defn reusable-domain? [kinds id {dest :id incoming :value} n]
  (when (and (= :constraint (kinds id))
             (or (instance? workers.generic.Restrict incoming)
                 (instance? workers.generic.Possible incoming)))
    (let [old (net/network-cell-content n dest)]
      (when (and (instance? workers.generic.Domain old) (:current old))
        (when *reused* (swap! *reused* inc))
        true))))

(defn drive-one [pool width root q policies]
  (binding [generic/*pair-budget* 8192]
    (let [[g ready kinds log goal] (same-graph root q policies)
          certified (set (keys kinds))
          drive (case mode
                  "stale" (concurrent/async-runner pool width certified
                              {:reusable? (partial reusable-domain? kinds)})
                  "async" (concurrent/async-runner pool width certified)
                  (concurrent/runner pool width certified))
          run #(drive
                {:network g :tasks (mapv first ready)} 10000)
          result (if *events*
                   (binding [*reused* (atom 0)]
                     (let [out (traced-run kinds run)]
                       (binding [*out* *err*] (println "reused" @*reused*))
                       out))
                   (run))]
      (when-let [err (:error result)] (throw err))
      (assert (and (= :completed (:status result)) (empty? (:failures result))))
      (let [settled (:network result)
            rows (:rows (net/network-cell-content settled log))
            remaining (:by-support (net/network-cell-strongest settled goal))]
        (assert (and (map? remaining) (empty? remaining)) :incomplete)
        {:answers rows :tells (* (count rows) (count (:choices q)))}))))

(defn one-case [pools base n kind reverse? control?]
  (let [[_ src answers] (problem kind n)
        root (submit (atom base) (str src " (ddb:solve-all goal) (ddb:close goal)"))
        topo #(vec (app/application-topologies (:program/net root)))
        snapshot (topo)]
    (doseq [i (range -1 4)
            width (if (= reverse? (odd? i)) [1 2 4 8] [8 4 2 1])]
      (let [[pool threads] (pools width)
            events (when (and (not control?) (= i -1)) (atom []))
            before (counters threads)
            out (binding [*parallel-dispatch* (partial (if control? sharded drive-one) pool width)
                          *events* events]
                  (wired root 'declared))
            [cpu alloc wall] (mapv - (counters threads) before)]
        (assert (= (frequencies answers) (frequencies (:answers out))) [kind width out])
        (when events
          (let [pairs [[:choice :choice] [:choice :constraint] [:constraint :constraint]
                       [:decision :decision]]
                seen (mapv #(if (apply overlap @events %) 1 0) pairs)]
            (assert (or (> width 1) (every? zero? seen)))
            (apply println "trace" n (name kind) width (count @events) seen)))
        (when (pos? i)
          (println "run" n (name kind) width i wall cpu alloc (:tells out) (count answers)))
        (flush)))
    (assert (= snapshot (topo)))))

(defn adaptive-slices [plan q budget slots]
  (let [sizes (mapv (comp count :values) (:choices q))
        axis (#'continuation/invoke plan (conj sizes budget slots))]
    (if (= 'stay axis)
      [q]
      (do
        (assert (and (> slots 1) (integer? axis) (< -1 axis 3) (> (sizes axis) 1)))
        (mapcat #(adaptive-slices plan (half-domain q axis %) budget (quot slots 2)) [0 1])))))

(defn adaptive-test [base pools]
  (let [program (submit (atom base) (slurp "dev/workers/adaptive.lain"))
        n (:program/net program)
        f (facts/base n (env/resolve-binding-id n (:program/env program) 'plan-partition))
        plan (#'continuation/application n f 5)]
    (doseq [[sizes expected] [[[20 10 5 500 1] 'stay] [[5 20 10 500 4] 1] [[5 10 20 500 4] 2]]]
      (assert (= expected (#'continuation/invoke plan sizes))))
    (doseq [[size slots leaves] [[10 8 1] [15 8 2] [20 8 4] [20 2 2]]]
      (let [[_ src answers] (problem :chain size)
            root (submit (atom program) (str src " (ddb:solve-all goal) (ddb:close goal)"))
            dispatch (fn [root q policies]
                       (let [parts (vec (adaptive-slices plan q 2048 slots))]
                         (assert (= leaves (count parts)))
                         (assert (= (* size size size)
                                    (reduce + (for [part parts]
                                                (reduce * (map (comp count :values) (:choices part)))))))
                         (run-slices (first (pools slots)) slots root parts policies)))
            out (hard-handlers #(binding [*parallel-dispatch* dispatch] (wired root 'declared)))]
        (assert (= (frequencies answers) (frequencies (:answers out))))
        (prn :chain size :workers slots :partitions leaves :answers (:answers out))))))

(load-file "dev/workers/partition.clj")

(let [[size workload _ order mode] *command-line-args*
      s (project/open-project {})
      pools (into {} (map #(vector % (pool-info %)) [1 2 4 8]))]
  (try
    (let [base (submit s (str "(load-lain \"lain:ddb\")\n" orders))
          kinds (if (= workload "batch") [:triples :chain :unsat] [(keyword workload)])]
      (cond
        (= mode "adaptive") (adaptive-test base pools)
        (= mode "choose") (partition-study base pools size workload order)
        :else (let [control? (= mode "indexed")]
          ((if control? hard-handlers local-handlers)
           #(with-redefs [generic/feedback indexed-feedback]
              (doseq [k (if (= order "reverse") (reverse kinds) kinds)]
                (one-case pools base (parse-long size) k (= order "reverse") control?)))))))
    (finally
      (doseq [[pool _] (vals pools)] (.shutdownNow ^ThreadPoolExecutor pool))
      (project/close! s)
      (shutdown-agents))))
