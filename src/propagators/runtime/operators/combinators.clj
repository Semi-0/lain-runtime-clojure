(ns propagators.runtime.operators.combinators
  (:require [propagators.compiler.compiler.basis :as basis]
            [propagators.compiler.lowering.application :as application]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.compound-object :as obj]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.reducer-cell :as reducer]
            [propagators.infra.gur :as gur]
            [propagators.infra.ids :as node-id]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.infra.propagator :as prop]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.operators.input :as input]))

(defn- connection-effect [source target]
  (gur/declare-prop
   (ids/stable-node-id :pipe/connection source target)
   [source] [target]
   (fn [_ _ network]
     (let [content (net/network-cell-content network source)]
       (when-not (value/nothing? content)
         [(message target content)])))))

(defn- chain-effects [context input stages output]
  (if (seq stages)
    (loop [source input, todo (seq stages), effects []]
      (let [stage (first todo)
            next-todo (next todo)
            target (if next-todo (ids/stable-node-id :terminal/pipe output (count todo)) output)
            effects (conj effects (gur/declare-cell target)
                          (application/apply-closure-effect stage [context source] target))]
        (if next-todo (recur target next-todo effects) effects)))
    (if (= input output) []
        [(connection-effect input output) (connection-effect output input)])))

(def pipe
  (operator/operator-closure
   {:name '|>
    :compiler-activate
    (fn [_ _ context [input & stages] output]
      (when-not input
        (throw (ex-info "|> expects an input" {})))
      {:effects (chain-effects context input stages output)})}))

(defn install-struct
  "Bind the fields of a structure to ordinary live cells."
  [network slots output]
  (when-not (and (every? (comp symbol? first) slots)
                 (= (count slots) (count (set (map first slots)))))
    (throw (ex-info "struct requires distinct symbol keys such as 'temperature" {})))
  (let [[network props]
        (reduce (fn [[current props] [key endpoint]]
                  (let [[id next] ((obj/p:slot key endpoint output) current)]
                    [next (conj props id)]))
                [(nb/seed-cell network output (obj/empty-accessor-network)) []]
                slots)]
    [network props output]))

(def struct-operator
  (operator/operator-closure
   {:name 'struct
    :static-installer
    (fn [network args output]
      (when (odd? (count args))
        (throw (ex-info "struct expects key/value pairs" {})))
      (install-struct network
                      (mapv (fn [[key endpoint]] [(input/payload network key) endpoint])
                            (partition 2 args))
                      output))}))

(def compose-operator
  (operator/operator-closure
   {:name 'compose
    :compiler-activate
    (fn [_ _ _ args out]
      {:messages
       [(message out
                 (operator/operator-closure
                  {:name 'compose
                   :compiler-activate
                   (fn [_ _ context [input :as inputs] target]
                     (when-not (= 1 (count inputs))
                       (throw (ex-info "A composed stage expects one input" {})))
                     {:effects (chain-effects context input (reverse args) target)})}))]})}))

(def slot-operator
  (operator/operator-closure
   {:name 'slot
    :compiler-activate
    (fn [_ network _ [key-id :as args] output]
      (when-not (= 1 (count args))
        (throw (ex-info "slot expects a key" {})))
      (let [key (input/payload network key-id)]
        (cond
          (value/unusable? key) {:messages []}
          (not (symbol? key)) (throw (ex-info "slot requires a symbol key such as 'temperature" {}))
          :else
          {:messages [(message output
                               (operator/operator-closure
                                {:name 'slot
                                 :static-installer
                                 (fn [n [source] target]
                                   (let [[id props installed] (obj/install-slot-access n key source target)]
                                     [installed props id]))}))]})))}))

(defn- reducer-template [inputs calculate]
  (let [ports (zipmap (conj inputs :out) (repeatedly (fn [] (node-id/new-node-id))))
        ;; Each template is local to one history application.
        network (reduce-kv net/assoc-net-dict-entry (nb/install-cells (vals ports)) ports)
        [_ installed]
        ((prop/construct-propagator
          :history/reducer
          (fn [_ _ current]
            [(message (:out ports)
                      (calculate (mapv #(net/network-cell-strongest current (ports %)) inputs)))])
          (mapv ports inputs) [(:out ports)])
         network)]
    installed))

(defn- history-stage [capacity]
  (operator/operator-closure
   {:name 'history
    :static-installer
    (fn [network [input :as args] output]
      (when-not (= 1 (count args))
        (throw (ex-info "A history stage expects one input" {})))
      (let [merge-net (reducer-template [:content :update]
                                        (fn [[old new]]
                                          (if (> (get new :sequence 0) (get old :sequence 0))
                                            new old)))
            projection (reducer-template [:slots] (fn [[slots]] (mapv :value (:entries slots))))
            recorder (ids/stable-node-id :history output)
            cell #(reducer/reducer-cell recorder merge-net projection %)
            prepared (reduce nb/ensure-cell network [input output])
            [id installed]
            ((prop/construct-propagator
              recorder :history/record
              (fn [_ _ current]
                (let [stored (net/network-cell-content current output)
                      previous (if (reducer/reducer-cell? stored) (reducer/reducer-slots stored) {})
                      facts (event/latest-facts (net/network-cell-content current input))
                      v (input/payload current input)
                      fresh (if (seq facts)
                              (keep (fn [fact]
                                      (let [source [(event/input-id fact) (event/source fact)]
                                            stamp (event/timestamp fact)]
                                        (when (and (event/active? fact)
                                                   (not= stamp (get-in previous [:stamps source])))
                                          [source stamp (event/event-value fact)]))) facts)
                              (when (and (not (value/unusable? v)) (not= v (:scalar previous)))
                                [[::scalar v v]]))]
                  (when (seq fresh)
                    (let [entries (into (vec (:entries previous))
                                        (map (fn [[_ _ v]] {:value v})) fresh)]
                      [(message output
                                (cell (reduce (fn [state [source stamp _]]
                                                (if (= ::scalar source)
                                                  (assoc state :scalar stamp)
                                                  (assoc-in state [:stamps source] stamp)))
                                              (assoc previous
                                                     :entries (vec (take-last capacity entries))
                                                     :sequence (+ (or (:sequence previous) 0)
                                                                  (count fresh)))
                                              fresh)))]))))
              [input] [output])
             prepared)]
        [installed [id] output]))}))

(def history-operator
  (operator/operator-closure
   {:name 'history
    :compiler-activate
    (fn [_ network _ [capacity-id :as args] output]
      (when-not (= 1 (count args))
        (throw (ex-info "history expects a capacity" {})))
      (let [capacity (input/payload network capacity-id)]
        (cond
          (value/unusable? capacity) {:messages []}
          (pos-int? capacity) {:messages [(message output (history-stage capacity))]}
          :else (throw (ex-info "history requires a positive integer capacity" {})))))}))

(defn- filter-stage [predicate]
  (operator/operator-closure
   {:name 'switch
    :compiler-activate
    (fn [_ _ context [input :as args] output]
      (when-not (= 1 (count args))
        (throw (ex-info "A switch stage expects one input" {})))
      (let [test-id (ids/stable-node-id :switch output :test)
            gate (ids/stable-node-id :switch output :gate)]
        {:messages [(message gate (basis/switch-operator))]
         :effects [(gur/declare-cell test-id)
                   (gur/declare-cell gate)
                   (application/apply-closure-effect predicate [context input] test-id)
                   (application/apply-closure-effect gate [context input test-id] output)]}))}))

(def switch-operator
  (operator/operator-closure
   {:name 'switch
    :compiler-activate
    (fn [_ _ context args output]
      (if (= 1 (count args))
        {:messages [(message output (filter-stage (first args)))]}
        (let [gate (ids/stable-node-id :switch output :builtin)]
          {:messages [(message gate (basis/switch-operator))]
           :effects [(gur/declare-cell gate)
                     (application/apply-closure-effect gate (into [context] args) output)]})))}))

(def bindings
  [['|> pipe] ['compose compose-operator] ['struct struct-operator]
   ['slot slot-operator] ['history history-operator] ['switch switch-operator]])
