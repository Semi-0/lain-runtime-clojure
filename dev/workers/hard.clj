(in-ns 'workers.trial)

;; A Context arrives from one fixed predecessor, in FIFO order. Only
;; exclusions accumulate. A new context replaces the current projection.
(defrecord Context [path situation])
(defrecord Reject [option because])
(defrecord Domain [source options context exclusions])
(defrecord Trace [tells exhausted jumps status row])
(defrecord Step [tell exhausted jump status row])

(defn covers? [path because]
  (every? (fn [[k v]] (= (find path k) [k v])) because))

(defn incorporate [bank update]
  (cond
    (instance? Context update) (assoc bank :context update)
    (instance? Reject update)
    (do (assert (contains? (set (:options bank)) (:option update)))
        (update-in bank [:exclusions (:option update)] (fnil conj #{}) (:because update)))
    :else (throw (ex-info "Unexpected choice message" {}))))

(defn project-choice [{:keys [source options context exclusions]}]
  (if-not context
    value/nothing
    (loop [[x & more :as remaining] options reason {}]
      (if (seq remaining)
        (if-let [why (some #(when (covers? (:path context) %) %) (exclusions x))]
          (recur more (merge reason why))
          {:context context :premise [source x]})
        ;; Resolve away this decision only after every option has a witness.
        {:exhausted reason}))))

(defn hard-handlers [f]
  (let [ordinary cm/cell-merge strongest cm/strongest-value]
    (with-redefs [cm/cell-merge
                  (fn [old incoming n]
                    (cond
                      (instance? Domain old) (incorporate old incoming)
                      (instance? Trace old)
                      (->Trace (+ (:tells old) (:tell incoming))
                               (+ (:exhausted old) (:exhausted incoming))
                               (+ (:jumps old) (:jump incoming))
                               (:status incoming) (:row incoming))
                      :else (ordinary old incoming n)))
                  cm/strongest-value
                  (fn [content n]
                    (if (instance? Domain content) (project-choice content)
                        (strongest content n)))]
      (f))))

;; One propagator per choice. No propagator evaluates a sibling's alternatives.
(defn activation [mode choices checks depth]
  (let [refs (mapv :cell choices)]
    (fn [[input] [trace & destinations] n]
      (let [{:keys [context premise exhausted]} (net/network-cell-strongest n input)
            report (fn [jump status row]
                     (msg/message trace (->Step (if premise 1 0) (if exhausted 1 0)
                                               jump status row)))
            reject (fn [support]
                     (if (empty? support)
                       [(report 0 :unsatisfiable nil)]
                       (let [i (last (keep-indexed #(when (contains? support %2) %1) refs))
                             owner (refs i)]
                         (assert (<= i depth))
                         [(report (if (< i (dec depth)) 1 0) :searching nil)
                          (msg/message (nth destinations i)
                                       (->Reject (support owner) (dissoc support owner)))])))]
        (if exhausted
          (reject exhausted)
          (let [[k v] premise
                path (assoc (:path context) k v)
                child (sit/extend (:situation context) (world/tell k v))
                {:keys [failed? pending? proof]} (facts/inspect child checks choices path)]
            (cond
              failed? (do (assert (and (empty? (:evidence proof))
                                       (covers? path (:literals proof))))
                          (reject (if (= mode :prefix) path (:literals proof))))
              (< (inc depth) (count refs))
              [(report 0 :searching nil)
               (msg/message (nth destinations (inc depth)) (->Context path child))]
              pending? [(report 0 :pending nil)]
              :else [(report 0 :satisfied (mapv path refs))])))))))

(defn install-path [origin mode q [n tasks logs] i]
  (let [slice (-> q (half-domain 0 (quot i 2)) (half-domain 1 (mod i 2)))
        choices (:choices slice)
        cells (mapv (fn [_] (ids/new-node-id)) choices)
        trace (ids/new-node-id)
        empty-log (->Trace 0 0 0 :searching nil)
        init (fn [g [j {:keys [cell values]}]]
               (let [d (->Domain cell values (when (zero? j) (->Context {} origin)) {})]
                 (nb/install-cell g (cells j) d (cm/strongest-value d g))))
        g (reduce init (nb/install-cell n trace empty-log empty-log) (map-indexed vector choices))
        wire (fn [[g ids] j]
               (let [[id next-g] ((prop/construct-propagator
                                   ::choice (activation mode choices (:checks q) j)
                                   [(cells j)] (into [trace] (take (+ 2 j) cells))) g)]
                 [next-g (conj ids id)]))
        [wired ids] (reduce wire [g []] (range (count choices)))]
    [wired (conj tasks ids) (conj logs trace)]))

(defn hard [root q mode run]
  (let [origin (sit/initial (world/speculative root))
        [n groups logs] (reduce (partial install-path origin mode q)
                                [net/empty-net [] []] (range 4))
        result (run (set (mapcat identity groups)) {:network n :tasks (mapv first groups) :budget 96})
        settled (runner/completed-network result)
        traces (mapv #(net/network-cell-content settled %) logs)]
    (assert (empty? (:failures result)))
    (assert (every? #(#{:satisfied :unsatisfiable :pending} (:status %)) traces))
    {:answers (vec (keep :row traces))
     :statuses (mapv :status traces)
     :tells (reduce + (map :tells traces))
     :exhausted (reduce + (map :exhausted traces))
     :jumps (reduce + (map :jumps traces))}))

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
(hard-handlers #(main true (= "reverse" (last *command-line-args*)) compare-hard))
