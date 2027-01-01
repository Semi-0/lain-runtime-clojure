(require '[propagators.runtime.project :as p] '[propagators.runtime.session.file-loader :as loader] '[propagators.runtime.world :as w] '[propagators.infra.datastructures.event :as event] '[propagators.runtime.ddb.language :as ddb])
(def gate "(define flag (ttms:init true 1))
           (define gate ((hypo-net 'direct) [b] b))
           (define gate ((hypo-net 'inverse) [b] (= b false)))
           (define ready (gate flag))
           (ddb:close ready)
           (define report (ddb:solve-all ready))")
(defn submit [session src]
  (let [r (p/submit-source! session {:source src :client-id "bench"})]
    (assert (nil? (:error r)) (:error r))
    (assert (empty? (:runtime/errors @session)))
    (-> @session :ddb/queries vals first)))
(when (= ["probe"] (vec *command-line-args*))
(let [session (p/open-project {})]
(try
(loader/load-source! session "(load-lain \"lain:ddb\") (load-lain \"lain:ttms\")")
(doseq [src [gate "(ttms:send flag 2 false)" "(ttms:send flag 3 true)" "(ttms:send flag 1 false)" "(ttms:send flag 3 false)"]]
(let [q (submit session src)
 v (:value (w/observe (w/capture session) 'flag))]
(prn (keys (:query q)) (-> q :query :context count) (event/reading v) (when (event/event-projection? v) (event/combined-evidence [v])) (:nogoods q) (:report q))))
(finally (p/close! session) (shutdown-agents)))))

;; The input alphabet for this closed replay is *only* a send to flag.
;; No clock reads, effects, implicit sensors or changing definitions.
(defn version [state]
  (let [flag (w/inspect (w/speculative state) 'flag)
        v (:value flag)]
    (when (and (= :ready (:status flag)) (event/event-projection? v))
      (let [e (event/combined-evidence [v])
            t (:timestamp (first e))
            b (event/reading v)]
        (when (and (= 1 (count e)) (integer? t) (boolean? b))
          {:key [(:cell flag) (dissoc (first e) :timestamp) b]
           :time t :evidence e})))))

;; Store runs of consecutive *observed* times, never bridge unobserved holes.
;; Each event is a complete snapshot of the active set on this one input.
(defn advance [runs time keys]
  (let [[start end old] (peek runs)]
    (cond
      (and end (<= time end)) runs
      (and end (= (inc end) time) (= old keys))
      (conj (pop runs) [start time keys])
      :else (conj runs [time time keys]))))

(defn differential [before after]
  (concat (for [k before :when (not (contains? after k))] [k -1])
          (for [k after :when (not (contains? before k))] [k 1])))

(defn evaluate [original state q prior]
  (let [{:keys [key time evidence] :as v} (version state)
        scope (dissoc q :context)
        old (get-in state [:ddb/queries (:out q) :temporal])
        cache (when (and v (= scope (:scope old)) (>= time (:time old))) old)
        proofs (get-in cache [:proofs key])
        ;; Retain the old proof template, but justify this application with
        ;; current support. The solver independently verifies every survivor.
        result (original state q (if (seq proofs)
                                   {:nogoods (mapv #(assoc % :evidence evidence) proofs)}
                                   prior))
        learned (:nogoods result)
        valid (and v (seq learned) (every? #(= evidence (set (:evidence %))) learned))]
    (if-not valid
      result
      (let [templates (mapv #(dissoc % :evidence) learned)
            active (set (map #(vector key (:literals %)) templates))]
        (assoc result :temporal
               {:scope scope :time time :active active :hits (count proofs)
                :delta (vec (differential (:active cache) active))
                :runs (advance (or (:runs cache) []) time active)
                :proofs (assoc (:proofs cache) key templates)})))))

(def events [[2 true] [3 false] [4 false] [5 true] [6 true] [2 true] [6 false]])
(defn trace [base handler]
  (let [s (atom base)]
    (with-redefs [ddb/evaluate handler]
      (mapv (fn [src]
              (let [res (submit s src)
                    world (w/capture s)]
                {:report (:report res) :memory (:temporal res)
                 :observations (mapv #(-> (w/inspect world %) (select-keys [:cell :status :open? :node/inputs :node/outputs]) (update :node/inputs count) (update :node/outputs count)) '[flag ready report])}))
            (cons gate (for [[t b] events] (str "(ttms:send flag " t " " b ")")))))))

(defn verify [left right]
  (doseq [[x y] (map vector left right)]
    (let [fields [:status :answers :answer :premises :nogoods :conflicts :value]
          a (:report x) b (:report y)]
      (assert (= (select-keys a fields) (select-keys b fields)) [a b])
      (assert (= (:observations x) (:observations y)) :reflection)
      (assert (= (mapv :path (:tree a)) (mapv :path (:tree b))))
      (assert (= (:tells a) (+ (:tells b) (:pruned b))))))
  (assert (= '[ [[direct]] [[direct]] [[inverse]] [[inverse]] [[direct]] [[direct]] [[direct]] []]
             (mapv #(get-in % [:report :answers]) right)))
  (assert (= [1 2 3 4 5 6 6] (mapv #(get-in % [:memory :time]) (take 7 right))))
  (assert (= [0 1 0 1 1 1] (mapv #(get-in % [:memory :hits]) (take 6 right))))
  (assert (= [[1 2] [3 4] [5 6]]
             (mapv #(subvec % 0 2) (get-in right [5 :memory :runs]))))
  (assert (nil? (get-in right [7 :memory]))))

(def ^com.sun.management.ThreadMXBean clock (java.lang.management.ManagementFactory/getThreadMXBean))
(defn sample [base handler]
  (let [t (System/nanoTime) c (.getCurrentThreadCpuTime clock) m (.getCurrentThreadAllocatedBytes clock)
        out (trace base handler)]
    {:trace out
     :cost (mapv #(/ % 1e6) [(- (.getCurrentThreadAllocatedBytes clock) m)
                             (- (.getCurrentThreadCpuTime clock) c) (- (System/nanoTime) t)])}))
(when-not (= ["probe"] (vec *command-line-args*))
  (let [s (p/open-project {})]
    (try
      (loader/load-source! s "(load-lain \"lain:ddb\") (load-lain \"lain:ttms\")")
      (let [base @s original ddb/evaluate
            variants {:alpha original :reuse (partial evaluate original)}
            order (if (= "reverse" (first *command-line-args*)) [:reuse :alpha] [:alpha :reuse])]
        (dotimes [r 8]
          (let [pair (into {} (for [k order] [k (sample base (variants k))]))
                a (:trace (:alpha pair)) b (:trace (:reuse pair))]
            (when (zero? r)
              (prn (mapv (fn [{:keys [report memory]}]
                           [(:answers report) (:tells report) (:pruned report) (:time memory) (:hits memory) (count (:runs memory))]) b)))
            (verify a b)
            (when (>= r 3)
              (prn {:round r :alpha (:cost (:alpha pair)) :reuse (:cost (:reuse pair))})
              (flush)))))
      (finally (p/close! s) (shutdown-agents)))))
