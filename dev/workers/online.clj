(in-ns 'workers.trial)
(require '[propagators.runtime.session.continuation :as cont]
         '[propagators.infra.cells.cell :as cell]
         '[propagators.infra.cells.merge :as merge])
(import 'java.util.SplittableRandom)

;; Gamma(shape,1) for shape >= 1, using Marsaglia and Tsang rejection sampling.
(defn gamma-draw [^SplittableRandom rng shape]
  (let [d (- (double shape) (/ 1.0 3)) c (/ 1.0 (Math/sqrt (* 9 d)))]
    (loop []
      (let [x (.nextGaussian rng)
            t (+ 1 (* c x))
            v (* t t t)]
        (if (and (pos? t)
                 (< (Math/log (.nextDouble rng))
                    (+ (* 0.5 x x) (* d (+ 1 (- v) (Math/log v))))))
          (* d v)
          (recur))))))

(defn observe [scores pairs success? fractional?]
  (let [weight (if (and fractional? (not success?) (seq pairs))
                 (/ 1 (count pairs)) 1)]
    (reduce (fn [s [k v]]
              (update-in s [k v (if success? :wins :losses)] (fnil + 0) weight))
            scores pairs)))

(defn history-scores [reports fractional?]
  (reduce (fn [s {:keys [answers names nogoods]}]
            (let [wins (reduce #(observe %1 (zipmap names %2) true fractional?) s answers)]
              (reduce #(observe %1 (:literals %2) false fractional?) wins nogoods)))
          {} reports))

(defn sample-order [scores values seed]
  (let [rng (SplittableRandom. (long seed))
        score (fn [v]
                (let [{:keys [wins losses] :or {wins 0 losses 0}} (get scores v)
                      a (gamma-draw rng (inc wins))
                      b (gamma-draw rng (inc losses))]
                  (/ a (+ a b))))]
    (mapv second (sort-by first > (mapv #(vector (score %) %) values)))))

(defn ranker [fractional?]
  (fn [history _ name values seed]
    (sample-order (get (history-scores history fractional?) name) values seed)))

;; Only bind immutable configuration inside the shard activation. Learned state
;; travels with the actual Lain continuation, isolated from other searches.
(def ^:dynamic *bias* nil)

(defrecord Posterior [state seed shuffle?])

(defn merge-evidence [before after]
  (let [win? (> (count (:answers after)) (count (:answers before)))
        loss? (> (count (:nogoods after)) (count (:nogoods before)))]
    (if-not (or win? loss?)
      after
      (let [{:keys [fractional? seed shuffle? initial]} *bias*
            pairs (if win? (:assignment after) (:literals (peek (:nogoods after))))
            scores (observe (get before ::scores initial) pairs win? fractional?)
            revision (inc (get before ::revision 0))]
        (assert (= revision (+ (:recoveries after) (count (:answers after)))))
        (->Posterior (assoc after ::scores scores ::revision revision) seed shuffle?)))))

(defn select-order [{:keys [state seed shuffle?]}]
  (let [order (fn [row field]
                (let [xs (field row)]
                  (if (< (count xs) 2)
                    row
                    (let [axis (.indexOf ^java.util.List (:outputs state) (:cell row))
                          draw (+ seed (* 1009 (::revision state)) axis)
                          scores (when-not shuffle? (get (::scores state) (:cell row)))
                          ys (sample-order scores xs draw)]
                      (assert (= (frequencies xs) (frequencies ys)))
                      (assoc row field ys)))))]
    (cond-> state
      (not= 'done (:next state))
      (assoc :stack (mapv #(order % :remaining) (:stack state))
             :choices (mapv #(order % :values) (:choices state))))))

(defn after-step [before after]
  (let [result (merge-evidence before after)]
    (if (instance? Posterior result) (select-order result) result)))

(defn live-slice [mode seed]
  (fn [root q proofs packets i]
    (let [names (mapv :name (:choices q))
          cells (mapv :cell (:choices q))
          fractional? (#{:live-frac :merge-frac} mode)
          scores (history-scores (map #(assoc (:report %) :names names) packets) fractional?)]
      (binding [*bias* {:seed (+ seed (* 13 i)) :fractional? fractional?
                        :merge? (#{:merge-full :merge-frac :merge-shuffle} mode)
                        :shuffle? (#{:shuffle :merge-shuffle} mode)
                        :initial (zipmap cells (map #(get scores % {}) names))}]
        (run-question root q proofs)))))

(def full (ranker false))
(def fractional (ranker true))
(def experiments [[:relay nil] [:random random-order] [:individual ind/rank-values]
                  [:conditional dep/rank-values] [:repair repair/rank-values]
                  [:full full] [:fractional fractional] [:shuffle (fn [_ _ _ xs seed] (sample-order nil xs seed))]
                  [:live-full full] [:live-frac fractional]
                  [:merge-shuffle (fn [_ _ _ xs seed] (sample-order nil xs seed))]
                  [:merge-full full] [:merge-frac fractional]])

(defn online [threads base [label _ expected :as fixture] reverse? parallel]
  (let [[root _] (prepare base fixture)
        first? (#{:same :flip :mixed} label)
        q (cond-> (first (facts/questions root)) first? (assoc :all? false))
        topology #(vec (app/application-topologies (:program/net root)))
        before (topology)]
    (assert (and (:closed? q) (seq before) (= (not first?) (boolean (:relation q)))))
    (doseq [i (range 5)
            [mode rank] (if (= reverse? (odd? i)) experiments (reverse experiments))]
      (let [seed (+ i (if reverse? 100 0))
            live? (#{:live-frac :live-full :shuffle :merge-frac :merge-full :merge-shuffle} mode)
            opts {:mode mode :rank rank :seed seed :run-slice (when live? (live-slice mode seed))}
            start (counters threads)
            out (execute root q opts parallel)
            [cpu alloc wall] (mapv - (counters threads) start)
            counts (if first? (check out expected #{'satisfied}) (check out expected))]
        (assert (= before (topology)))
        (when (zero? i)
          (assert (= out (execute root q opts serial)))
          (when (= mode :relay)
            (binding [*out* *err*]
              (prn :widths (frequencies (for [r out p (:proofs r)] (count (:literals p))))))))
        (when (pos? i)
          (prn (merge {:case label :mode mode :trial seed :bytes alloc
                       :wall-ns wall :cpu-ns cpu
                       :second (reduce + (map #(get-in % [:report :tells]) (drop 2 out)))} counts))
          (flush))))))

(assert (= 1/3 (get-in (observe {} {:a 1 :b 2 :c 3} false true) [:b 2 :losses])))
(defrecord WaitingForStep [prior])

;; Mark just the empty output of this immutable continuation application.
;; Its strongest value remains nothing until the Lain step publishes.
(defn mark-output [{:keys [out network] :as plan} prior]
  (assert (value/nothing? (net/network-cell-strongest network out)))
  (assoc plan :network (net/assoc-net-cell network out
                         (cell/cell (->WaitingForStep prior) value/nothing))))

(defn merge-step [ordinary content incoming network]
  (if (instance? WaitingForStep content)
    (merge-evidence (:prior content) incoming)
    (ordinary content incoming network)))

(let [invoke @#'cont/invoke
      ordinary merge/cell-merge
      strongest merge/strongest-value]
  (with-redefs-fn
    {#'merge/cell-merge (partial merge-step ordinary)
     #'merge/strongest-value (fn [content n]
                               (if (instance? Posterior content)
                                 (select-order content)
                                 (strongest content n)))
     #'cont/invoke
     (fn [plan [prior :as args]]
       (if (and *bias* (:choices prior) (:stack prior))
         (if (:merge? *bias*)
           (let [result (invoke (mark-output plan prior) args)]
             ;; This check reads the strongest result. It never writes scores.
             (assert (= (+ (:recoveries result) (count (:answers result)))
                        (get result ::revision 0)))
             result)
           (after-step prior (invoke plan args)))
         (invoke plan args)))}
    (fn []
      (let [frame {:cell :x :remaining [1 2 3]}
            before {:choices [{:cell :x :values [1 2 3]}] :stack [frame] :outputs [:x]
                    :recoveries 0 :answers [] :nogoods []}
            after (assoc before :recoveries 1 :nogoods [{:literals {:x 2}}])
            result (binding [*bias* {:seed 17 :initial {}}]
                     (merge/cell-merge (->WaitingForStep before) after net/empty-net))
            read-order #(merge/strongest-value result net/empty-net)]
        (assert (instance? Posterior result))
        (assert (= 1 (get-in result [:state ::scores :x 2 :losses])))
        (assert (= (read-order) (read-order))))
      (main true (= "reverse" (last *command-line-args*)) online))))
