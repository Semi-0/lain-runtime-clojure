;; Run through scale.py for host memory protection.
(binding [*command-line-args* ["policies"]] (load-file "dev/workers/trial.clj"))
(in-ns 'workers.trial)

(defn problem [kind n]
  (let [xs (range 1 (inc n))
        domains (apply str (for [x '[a b c]] (str "(domain " x " (range 1 " n ")) ")))
        name-of #(symbol (str %1 "-" %2))]
    (case kind
      :triples [kind (str domains "(define goal (= (+ (* a a) (* b b)) (* c c)))")
                (vec (for [a xs b xs c xs :when (= (+ (* a a) (* b b)) (* c c))] [a b c]))]
      :unsat [kind (str domains "(define goal (> b (* b c)))") []]
      :chain (let [target (dec (* n (+ 5 n)))]
               [kind (str "(define goal (= (c (b (a 5))) " target ")) "
                          (apply str (for [[family op] '[[a +] [b *] [c -]] x xs]
                                       (str "(define " family " ((hypo-net '" (name-of family x)
                                            ") [x] (" op " x " x "))) "))))
                (vec (for [a xs b xs c xs :when (= target (- (* (+ 5 a) b) c))]
                       [(name-of 'a a) (name-of 'b b) (name-of 'c c)]))]))))

(defn measure [threads base [kind _ expected :as fixture] reverse? parallel]
  (let [evaluate ddb/evaluate
        [root reference] (with-redefs [ddb/evaluate
                          (fn [s q prior]
                            (binding [*out* *err*]
                              (prn :input (:closed? q) (:all? q) (boolean (:relation q))
                                   (mapv (comp count :values) (:choices q))))
                            (when-not (:relation q)
                              (throw (ex-info "Outside structural benchmark" {})))
                            (evaluate s q prior))]
                           (prepare base fixture))
        q (first (facts/questions root))
        n (parse-long (first *command-line-args*))
        _ (assert (and (:all? q) (:closed? q) (:relation q)
                       (= [n n n] (mapv (comp count :values) (:choices q)))))
        topology #(vec (app/application-topologies (:program/net root)))
        initial (topology)
        arms [[:single serial] [:silent parallel] [:relay parallel] [:local parallel]]
        rounds (parse-long (nth *command-line-args* 2))]
    (assert (seq initial))
    (doseq [i (range (inc rounds))
            [mode run] (if (= reverse? (odd? i)) arms (reverse arms))]
      (let [start (counters threads)
            out (execute root q mode run)
            [cpu alloc wall] (mapv - (counters threads) start)
            counts (check out expected)]
        (assert (= initial (topology)))
        (when (= mode :single) (assert (= reference (-> out first :report))))
        (prn (merge {:case kind :n n :answers (count expected) :mode mode
                     :trial i :cpu-ns cpu :bytes alloc :wall-ns wall} counts))
        (flush)))))

;; One paired observation for expensive queries. Include fallback to ordinary World search.
(defn screen [threads base [kind _ expected :as fixture] _ parallel]
  (let [n (parse-long (first *command-line-args*))
        evaluate ddb/evaluate
        timing (atom nil)
        [root reference] (with-redefs [ddb/evaluate
                                      (fn [s q prior]
                                        (binding [*out* *err*]
                                          (prn :relation (boolean (:relation q))))
                                        (let [start (counters threads)
                                              result (evaluate s q prior)]
                                          (reset! timing (mapv - (counters threads) start))
                                          result))]
                           (prepare base fixture))
        q (first (facts/questions root))
        topology #(vec (app/application-topologies (:program/net root)))
        initial (topology)
        emit (fn [mode [cpu alloc wall] out]
               (assert (= initial (topology)))
               (prn (merge {:case kind :n n :answers (count expected) :mode mode
                            :structural (boolean (:relation q)) :trial 1
                            :cpu-ns cpu :bytes alloc :wall-ns wall}
                           (check out expected)))
               (flush))]
    (assert (and (seq initial) (:all? q) (:closed? q) (nil? (:limit q))
                 (= [n n n] (mapv (comp count :values) (:choices q)))))
    (emit :single @timing [{:report reference :accepted 0}])
    (let [start (counters threads)
          out (execute root q :relay parallel)]
      (emit :relay (mapv - (counters threads) start) out))))

(defn transfer [kind n]
  (let [delta (if (= kind :flip) (dec n) 0)]
    [kind (str "(domain a (range 1 2)) (domain b (range 1 2)) (domain c (range 1 " n ")) "
               "(define test-value (network [x y z] (= z (+ (* 0 y) (- " n " (* (- x 1) " delta ")))))) "
               "(define goal (test-value a b c))")
     (vec (for [a [1 2] b [1 2]] [a b (if (and (= kind :flip) (= a 2)) 1 n)]))]))

(defn mixed [n]
  ;; The predicate accepts 1, 2 and n. A separate observation rules out 1 and 2.
  [:mixed (str "(domain a (range 1 2)) (domain b (range 1 2)) (domain c (range 1 " n ")) "
               "(require (> c 2)) "
               "(define goal (= (* (* (- c 1) (- c 2)) (- c " n ")) (* 0 (+ a b))))")
   (vec (for [a [1 2] b [1 2]] [a b n]))])

(let [[size workload rounds order] *command-line-args*
      kind (keyword workload)
      n (parse-long size)
      fixture (case kind
                :mixed (mixed n)
                (:same :flip) (transfer kind n)
                (problem kind n))]
  (with-redefs [fixtures [] partial-fixture fixture]
    (if (#{"rank" "online"} rounds)
      (do (load-file "dev/workers/policies.clj")
          (if (= rounds "online")
            (load-file "dev/workers/online.clj")
            (main true (= order "reverse") (resolve 'workers.trial/scaled-policies))))
      (main true (= order "reverse") (if (= rounds "screen") screen measure)))))
