(ns bias.policy
  "Diagnostic ordering only. Lain still constructs, evaluates and verifies worlds.")

(defn- matches? [assignment clause]
  (every? (fn [[k v]] (and (contains? assignment k) (= v (assignment k))))
          clause))

(defn rank-values
  "Rank all alternatives by a one-coordinate repair of a recent conflict.
   The prefix supersedes historical decisions. Break ties by retaining the
   reference decision, then declaration order. Deterministic for any seed."
  [history prefix name values _seed]
  (let [values (vec values)
        options (set values)
        relevant (for [report history
                       {:keys [literals]} (:nogoods report)
                       :let [clause (into {} literals)]
                       :when (and (contains? clause name) (contains? options (clause name)))]
                   [report clause])]
    (if-let [[report anchor] (last relevant)]
      (let [path (some (fn [{:keys [status path]}]
                         (when (= 'conflict status)
                           (let [point (into {} path)]
                             (when (matches? point anchor) point))))
                       (reverse (:tree report)))
            point (merge (or path anchor) prefix)
            clauses (set (map second relevant))
            score (fn [value]
                    (let [candidate (assoc point name value)]
                      [(count (filter #(matches? candidate %) clauses))
                       (if (= value (anchor name)) 0 1)]))]
        (vec (sort-by score values)))
      values)))

(defn self-test []
  (let [history [{:names '[x y z] :answers [] :status 'unsatisfiable
                  :nogoods [{:literals '[[x 1] [y 1]]}]
                  :tree [{:status 'conflict :path '[[x 1] [y 1] [z 2]]}]}]
        rank #(rank-values history %1 %2 [1 2] 0)]
    ;; Take one step out of (1,1). Retain y when x has already changed.
    (assert (= [2 1] (rank {} 'x)))
    (assert (= [1 2] (rank {'x 2} 'y)))
    (assert (= [2 1] (rank {'x 1} 'y)))
    (assert (= [1 2] (rank {} 'z)))
    (assert (= [1 2] (rank-values [] {} 'x [1 2] 42)))
    ;; Adding an unrelated failure must leave x's order unchanged.
    (assert (= (rank {} 'x)
               (rank-values (conj history {:nogoods [{:literals '[[z 2]]}]})
                            {} 'x [1 2] 9)))
    ;; A second historical conflict makes one possible repair less attractive.
    (let [h [{:nogoods [{:literals '[[x b] [z 2]]}
                        {:literals '[[x a] [y 1]]}
                        {:literals '[[x a] [z 2]]}]}]]
      (assert (= '[c b a] (rank-values h {'y 1 'z 2} 'x '[a b c] 7)))
      (assert (= '[b c a] (rank-values h {'y 1 'z 3} 'x '[a b c] 7))))
    (assert (= [2 2 1] (rank-values history {} 'x [1 2 2] 42)))
    true))
