(ns workers.async-choices
  "Bounded concurrent choice experiment. Cell atoms are private to one run."
  (:require [clojure.set :as sets]
            [propagators.infra.cells.cell :as cell]
            [propagators.infra.cells.merge :as cm]
            [propagators.infra.ids :as ids]
            [propagators.infra.message :as msg]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop])
  (:import [java.util.concurrent CyclicBarrier Executors ExecutorService Phaser TimeUnit]
           [java.util.concurrent.atomic AtomicLong]))

(defrecord Menu [axis supports])
(defrecord Narrow [source tags])

(defn with-choice [f]
  (let [merge* cm/cell-merge strongest* cm/strongest-value]
    (with-redefs [cm/cell-merge
                  (fn [old incoming n]
                    (if (instance? Menu old)
                      (update-in old [:supports (:source incoming)]
                                 #(if % (sets/intersection % (:tags incoming))
                                      (:tags incoming)))
                      (merge* old incoming n)))
                  cm/strongest-value
                  (fn [c n]
                    (if (instance? Menu c)
                      (let [tags (reduce sets/intersection (vals (:supports c)))
                            winner (first (sort tags))]
                        {:possible tags :tentative (when winner (winner (:axis c)))})
                      (strongest* c n)))]
      (f))))

(defn network [menus]
  (let [install (fn [n id m] (nb/install-cell n id m (cm/strongest-value m n)))
        wire (fn [n [from to]]
               (let [step (fn [_ _ g]
                            (let [tags (:possible (net/network-cell-strongest g from))]
                              [(msg/message to (->Narrow from tags))]))]
                 (second ((prop/construct-propagator ::offer step [from] [to]) n))))
        [a b] (keys menus)]
    (reduce wire (reduce-kv install net/empty-net menus) [[a b] [b a]])))

(defn execute [^ExecutorService pool base deliveries]
  (let [slots (into {} (for [[k v] (net/net-env base) :when (cell/cell? v)] [k (atom v)]))
        snap #(reduce-kv (fn [n id slot] (net/assoc-net-cell n id @slot)) base slots)
        active (Phaser. 1)
        error (promise)
        retries (AtomicLong.)
        ;; Test instrumentation only. Force two writers to observe the same
        ;; old cell, and both initial choices to read before either is delivered.
        writers (CyclicBarrier. 2)
        readers (CyclicBarrier. 2)]
    (letfn [(post [f]
              (.register active)
              (.execute pool ^Runnable
                        (fn []
                          (try (f)
                               (catch Throwable t (deliver error t))
                               (finally (.arriveAndDeregister active))))))
            (activate [pid initial?]
              (let [snapshot (snap)
                    p (net/network-env-lookup snapshot pid)
                    output (vec ((prop/prop-f p) nil nil snapshot))]
                (when initial? (.await readers 5 TimeUnit/SECONDS))
                (doseq [m output] (post #(receive m false)))))
            (receive [{:keys [id value]} collide?]
              (let [slot (slots id)]
                (loop [race? collide?]
                  (let [old @slot
                        content (cm/cell-merge (:content old) value base)
                        strongest (cm/strongest-value content base)
                        updated (assoc old :content content :strongest strongest)]
                    (when race? (.await writers 5 TimeUnit/SECONDS))
                    (when (not= old updated)
                      (if (compare-and-set! slot old updated)
                        (when (not= (:strongest old) strongest)
                          (doseq [pid (nb/neighbor-propagator-ids base id)]
                            (post #(activate pid false))))
                        (do (.incrementAndGet retries) (recur false))))))))]
      (doseq [[pid p] (net/net-env base) :when (prop/prop? p)]
        (post #(activate pid true)))
      (doseq [[i m] (map-indexed vector deliveries)]
        (post #(receive m (< i 2))))
      ;; Children register before the parent retires. There is no round barrier.
      (.awaitAdvanceInterruptibly active (.arriveAndDeregister active) 10 TimeUnit/SECONDS)
      (when (realized? error) (throw @error))
      (assert (pos? (.get retries)))
      [(snap) (.get retries)])))

(defn subsets [xs]
  (reduce (fn [ss x] (into ss (map #(conj % x) ss))) [#{}] xs))

(defn status [closed? tags]
  (cond (seq tags) :witness closed? :unsatisfiable :else :pending))

(defn exercise [pool left right total reverse?]
  ;; Each endpoint can compute its own proposal from x+y=total. No Cartesian
  ;; relation builder or precomputed compatible answer set drives the graph.
  (let [x (ids/new-node-id) y (ids/new-node-id)
        tags-x #(set (map (fn [u] [u (- total u)]) %))
        tags-y #(set (map (fn [v] [(- total v) v]) %))
        all #{1 2 3 4}
        base (network {x (->Menu 0 {:initial (tags-x all)})
                       y (->Menu 1 {:initial (tags-y all)})})
        ;; Independent reports whose intersection exactly reconstructs left.
        a (msg/message x (->Narrow :left (tags-x (into left #{1 3}))))
        b (msg/message x (->Narrow :bound (tags-x (into left #{2 4}))))
        c (msg/message y (->Narrow :right (tags-y right)))
        stale (msg/message x (->Narrow :left (tags-x all)))
        [g retries] (execute pool base (if reverse? [b a stale c c a] [a b c a stale c]))
        actual (mapv #(net/network-cell-strongest g %) [x y])
        expected (set (for [u left v right :when (= total (+ u v))] [u v]))
        bad (when (seq expected) (mapv #(apply min (map % expected)) [first second]))]
    (assert (= [(tags-x all) (tags-y all)]
               (mapv #(:possible (net/network-cell-strongest base %)) [x y])))
    (assert (= [expected expected] (mapv :possible actual)))
    (assert (= (or (first (sort expected)) [nil nil]) (mapv :tentative actual)))
    (assert (= (if (seq expected) :witness :pending)
               (status false (:possible (first actual)))))
    (assert (= (if (seq expected) :witness :unsatisfiable)
               (status true (:possible (first actual)))))
    {:runs 1 :retries retries :empty (if (seq expected) 0 1)
     :invalid-independent-minima (if (and bad (not (expected bad))) 1 0)}))

(defn -main []
  (let [pool (Executors/newFixedThreadPool 2)
        masks (subsets [1 2 3 4])]
    (try
      (with-choice
        #(prn (reduce (partial merge-with +) {}
                      (for [l masks r masks total (range 1 10) rev [true false]]
                        (exercise pool l r total rev)))))
      (finally (.shutdownNow pool)))))
