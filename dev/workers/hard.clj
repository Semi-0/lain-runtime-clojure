(in-ns 'workers.trial)

;; A Context arrives from one fixed predecessor, in FIFO order. Only
;; exclusions accumulate. A new context replaces the current projection.
(defrecord Context [path situation])
(defrecord Reject [option because])
(defrecord Visited [option prefix])
(defrecord Domain [source options context exclusions])
(defrecord Trace [tells exhausted jumps status row])
(defrecord Step [tell exhausted jump status row])

(defn covers? [path because]
  (every? (fn [[k v]] (= (find path k) [k v])) because))

(defrecord Structural [blocked])
(defrecord Reward [option])

(defn incorporate [bank update]
  (cond
    (instance? Visited update)
    (update-in bank [:visited (:option update)] (fnil conj #{}) (:prefix update))
    (instance? Context update) (assoc bank :context update)
    (instance? Structural update) (assoc bank :structural (:blocked update))
    (instance? Reward update) (update-in bank [:wins (:option update)] (fnil inc 0))
    (instance? Reject update)
    (do (assert (contains? (set (:options bank)) (:option update)))
        (let [{:keys [option because]} update
              known (get-in bank [:exclusions option])]
          (cond-> (update-in bank [:exclusions option] (fnil conj #{}) because)
            (and (:bayes bank) (not (contains? known because)))
            (update-in [:losses option] (fnil + 0) (/ 1 (inc (count because)))))))
    :else (throw (ex-info "Unexpected choice message" {}))))

(defn ranked [{:keys [wins losses options]}]
  (sort-by (fn [x]
             (let [w (get wins x 0)]
               (/ (inc w) (+ 2 w (get losses x 0))))) > options))

(defn wired-choice [{:keys [source context order options structural exclusions visited]}]
  (let [path (:path context)
        witness (fn [x] (some #(when (covers? path %) %)
                              (concat (exclusions x) (get structural x))))
        blocked (into {} (keep (fn [x] (when-let [why (witness x)] [x why]))) options)
        live (filterv #(not (or (contains? blocked %)
                                (contains? (get visited %) path))) options)]
    (cond
      (seq live) {:context context :premise [source (order live)]}
      ;; A branch containing an answer or a pending leaf was visited.
      ;; It cannot justify a learned contradiction.
      (< (count blocked) (count options)) {:visited path}
      :else {:exhausted (reduce merge {} (vals blocked))})))

(defn project-choice [{:keys [source options context exclusions structural bayes] :as bank}]
  (cond
    (not context) value/nothing
    (:order bank) (wired-choice bank)
    :else
    (loop [[x & more :as remaining] (if (and bayes (or (:wins bank) (:losses bank))) (ranked bank) options) reason {}]
      (if (seq remaining)
        (if-let [why (some #(when (covers? (:path context) %) %)
                           (if structural (concat (exclusions x) (get structural x)) (exclusions x)))]
          (recur more (merge reason why))
          {:context context :premise [source x]})
        {:exhausted reason}))))

(defn hard-handlers [f]
  (let [ordinary cm/cell-merge strongest cm/strongest-value]
    (with-redefs [cm/cell-merge
                  (fn [old incoming n]
                    (cond
                      (instance? Domain old) (incorporate old incoming)
                      (instance? Trace old)
                      (cond-> (->Trace (+ (:tells old) (:tell incoming))
                               (+ (:exhausted old) (:exhausted incoming))
                               (+ (:jumps old) (:jump incoming))
                               (:status incoming) (:row incoming))
                        (:history old) (assoc :history (cond-> (:history old)
                                                         (:row incoming)
                                                         (conj [(:status incoming) (:row incoming)]))))
                      :else (ordinary old incoming n)))
                  cm/strongest-value
                  (fn [content n]
                    (if (instance? Domain content) (project-choice content)
                        (strongest content n)))]
      (f))))

;; One propagator per choice. No propagator evaluates a sibling's alternatives.
(defn activation [mode choices checks depth closed?]
  (let [refs (mapv :cell choices)]
    (fn [[input] [trace & destinations] n]
      (let [{:keys [context premise exhausted visited]} (net/network-cell-strongest n input)
            report (fn [jump status row]
                     (msg/message trace (->Step (if premise 1 0) (if exhausted 1 0)
                                               jump status row)))
            reject (fn [support]
                     (if (empty? support)
                       [(report 0 (if closed? :unsatisfiable :pending) nil)]
                       (let [i (last (keep-indexed #(when (contains? support %2) %1) refs))
                             owner (refs i)]
                         (assert (<= i depth))
                         [(report (if (< i (dec depth)) 1 0) :searching nil)
                          (msg/message (nth destinations i)
                                       (->Reject (support owner) (dissoc support owner)))])))]
        (cond
          visited
          (if (zero? depth)
            [(report 0 :done nil)]
            (let [i (dec depth) owner (refs i)]
              [(report 0 :searching nil)
               (msg/message (nth destinations i)
                            (->Visited (visited owner) (dissoc visited owner)))]))
          exhausted (reject exhausted)
          :else
          (let [[k v] premise
                path (assoc (:path context) k v)
                child (sit/extend (:situation context) (world/tell k v))
                {:keys [failed? pending? proof]} (facts/inspect child checks choices path)]
            (cond
              failed? (do (assert (and (or (:order mode) (empty? (:evidence proof)))
                                       (covers? path (:literals proof))))
                          (reject (if (= mode :prefix) path (:literals proof))))
              (< (inc depth) (count refs))
              [(report 0 :searching nil)
               (msg/message (nth destinations (inc depth)) (->Context path child))]
              (and (:first? mode) (not pending?)) [(report 0 :satisfied (mapv path refs))]
              (:order mode)
              [(report 0 (if pending? :pending :satisfied) (mapv path refs))
               (msg/message (nth destinations depth) (->Visited v (:path context)))]
              pending? [(report 0 :pending nil)]
              :else (cond-> [(report 0 :satisfied (mapv path refs))]
                      (= mode :combined)
                      (into (map #(msg/message %1 (->Reward (path %2))) destinations refs))))))))))

(defn initialize [mode origin ports j cell values]
  (let [base (->Domain cell values (when (zero? j) (->Context {} origin)) {})
        bank (if (= mode :combined) (assoc base :bayes true) base)]
    (if-let [proofs (get ports cell)]
      (let [blocked (reduce (fn [m {:keys [literals]}]
                              (update m (literals cell) (fnil conj []) (dissoc literals cell)))
                            {} proofs)]
        (cm/cell-merge bank (->Structural blocked) net/empty-net))
      bank)))

(defn install-path [origin mode ports [n tasks logs] slice]
  (let [choices (:choices slice)
        cells (mapv (fn [_] (ids/new-node-id)) choices)
        trace (ids/new-node-id)
        empty-log (cond-> (->Trace 0 0 0 :searching nil)
                    (:order mode) (assoc :history []))
        init (fn [g [j {:keys [cell values]}]]
               (let [d (cond-> (initialize mode origin ports j cell values)
                         (:order mode) (assoc :order ((:order mode) cell)))]
                 (nb/install-cell g (cells j) d (cm/strongest-value d g))))
        g (reduce init (nb/install-cell n trace empty-log empty-log) (map-indexed vector choices))
        wire (fn [[g ids] j]
               (let [[id next-g] ((prop/construct-propagator
                                   ::choice (activation mode choices (:checks slice) j (:closed? slice))
                                   [(cells j)] (into [trace] (take (+ 2 j) cells))) g)]
                 [next-g (conj ids id)]))
        [wired ids] (reduce wire [g []] (range (count choices)))]
    [wired (conj tasks ids) (conj logs trace)]))

(defn partitions [q]
  (mapv #(-> q (half-domain 0 (quot % 2)) (half-domain 1 (mod % 2))) (range 4)))

(defn run-paths [root q mode run slices]
  (let [origin (sit/initial (world/speculative root))
        ports (when (#{:structural :combined} mode)
                (#'ddb/upstream (:program/net root) (:program/env root) (:choices q) (:relation q)))
        [n groups logs] (reduce (partial install-path origin mode ports)
                                [net/empty-net [] []] slices)
        result (run (set (mapcat identity groups)) {:network n :tasks (mapv first groups) :budget (get q :activation-budget 96)})
        settled (runner/completed-network result)
        traces (mapv #(net/network-cell-content settled %) logs)]
    (assert (empty? (:failures result)))
    (assert (every? #(#{:satisfied :unsatisfiable :pending} (:status %)) traces))
    {:rows (mapv :row traces)
     :answers (vec (keep :row traces))
     :statuses (mapv :status traces)
     :tells (reduce + (map :tells traces))
     :exhausted (reduce + (map :exhausted traces))
     :jumps (reduce + (map :jumps traces))}))

(defn hard [root q mode run]
  (run-paths root q mode run (partitions q)))

(defn test-projection []
  (let [d (->Domain :c [1 2] (->Context {:a 1 :b 2} nil) {})
        no1 (->Reject 1 {:a 1})
        r (incorporate d no1)
        both (incorporate r (->Reject 2 {:b 2}))]
    (assert (= r (incorporate r no1)))
    (assert (= [:c 2] (:premise (project-choice r))))
    (assert (= {:a 1 :b 2} (:exhausted (project-choice both))))
    (assert (= [:c 1] (:premise (project-choice (incorporate both (->Context {:a 2 :b 2} nil))))))
    (assert (= [:c 1] (:premise (project-choice d))))))

(defn compare-hard [threads base [kind _ expected :as fixture] reverse? parallel]
  (let [[root _] (prepare base fixture)
        q (assoc (first (facts/questions root)) :all? false)
        topology #(vec (app/application-topologies (:program/net root)))
        before (topology)
        status (if (seq expected) :satisfied :unsatisfiable)
        modes [:relay :prefix :hard]]
    (assert (and (:closed? q) (seq before) (nil? (:limit q))))
    (doseq [i (range 5) mode (if (= reverse? (odd? i)) modes (reverse modes))]
      (let [start (counters threads)
            out (if (= mode :relay) (execute root q :relay parallel) (hard root q mode parallel))
            [cpu alloc wall] (mapv - (counters threads) start)
            result (if (= mode :relay)
                     (check out expected #{(symbol (name status))}) out)]
        (assert (= before (topology)))
        (when-not (= mode :relay)
          (assert (= (vec (repeat 4 status)) (:statuses out)) [kind mode out])
          (assert (= (frequencies expected) (frequencies (:answers out))) [kind mode out])
          (when (and (= kind :jump) (= mode :hard)) (assert (pos? (:jumps out))))
          (when (zero? i)
            (with-redefs [ddb/evaluate (fn [& _] (throw (ex-info "Unexpected solver" {})))]
              (assert (= out (hard root q mode serial))))))
        (when (pos? i)
          (prn (merge (select-keys result [:tells :exhausted :jumps])
                      {:mode mode :status status :case kind :trial (+ i (if reverse? 100 0))
                       :wall-ns wall :bytes alloc :cpu-ns cpu}))
          (flush))))))

(test-projection)
(when-not (= "wired" (nth *command-line-args* 2))
 (hard-handlers
 #(if (= "hard" (nth *command-line-args* 2))
    (main true (= "reverse" (last *command-line-args*)) compare-hard)
    (load-file "dev/workers/combined.clj"))))
