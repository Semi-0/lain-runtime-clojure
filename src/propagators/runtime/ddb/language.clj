(ns propagators.runtime.ddb.language
  "Session bindings for compiled, situation-based dependency-directed search."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [propagators.compiler.compiler.basis :as basis]
            [propagators.compiler.model.env :as env]
            [propagators.compiler.model.operator-value :as operator]
            [propagators.compiler.operators.tms :as tms]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.datastructures.tms.core :as support]
            [propagators.infra.message :refer [message]]
            [propagators.infra.network :as net]
            [propagators.infra.network-builder :as nb]
            [propagators.runtime :as runtime]
            [propagators.runtime.boundary :as boundary]
            [propagators.runtime.ddb.facts :as facts]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.operators.combinators :as combinators]
            [propagators.runtime.session.continuation :as continuation]
            [propagators.runtime.session.extension :as extension]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.runtime.session.input :as input]
            [propagators.runtime.situation :as situation]
            [propagators.runtime.world :as world]
            [propagators.runtime.world.language :as world-language]))

(defn- domain []
  (operator/propagator-operator
   {:name 'domain
    :plan (fn [[target options :as args] out]
            (when-not (= 2 (count args))
              (throw (ex-info "domain expects a cell and its alternatives" {})))
            {:inputs [(tms/choice-id target) options] :outputs [target] :out-id out})
    :activate (fn [n [choice] [target] _]
                (let [v (net/network-cell-strongest n choice)]
                  (when-not (value/unusable? v)
                    [(message target (or (support/distributed-forward-update v) v))])))}))

(defn- request [name arities]
  (operator/propagator-operator
   {:name name
    :input-selector (fn [args _ _]
                      (when-not (arities (count args))
                        (throw (ex-info (str name " has the wrong number of arguments")
                                        {:arity (count args)})))
                      args)
    :activate (fn [_ _ _ _]
                [(boundary/outbox-message
                  :ddb/settle {:boundary/effect true :boundary/id :ddb/settle
                               :boundary/port :ddb :boundary/kind :ddb/settle})])}))

(defn- put-fields [row & kvs]
  (reduce (fn [row [k v]] (assoc row (keyword k) v)) row (partition 2 kvs)))

(defn- labels [pairs]
  (str/join ", " (map (fn [[family v]] (str family "=" v)) pairs)))

(defn- describe [proofs]
  (str/join "\n" (for [{:keys [literals expected observed reason]} proofs]
                    (str (labels literals) " | " (pr-str (or reason observed))
                         " expected " (pr-str expected)))))

(defn- draw [tree]
  (str/join "\n"
            (for [{:keys [path status]} tree]
              (str (apply str (repeat (dec (count path)) "  "))
                   (labels [(peek path)]) "  " status))))

(defn- bindings []
  (into [['domain (domain)]
         ['ddb:solve (request 'ddb:solve #{1 2})]
         ['ddb:solve-all (request 'ddb:solve-all #{1 2})]
         ['ddb:open (request 'ddb:open pos?)]
         ['ddb:close (request 'ddb:close #{1})]
         ['choose (request 'choose #{1 2})]
         ['require (request 'require #{1})]]
        (map (fn [[name f]] [name (basis/primitive-operator f)]))
        [['range (fn [lo hi] (vec (range lo (inc hi))))]
         ['ddb:choice identity]
         ['data:put put-fields]
         ['data:pick (fn [test yes no] (if test yes no))]
         ['data:peek peek]
         ['data:pop pop]
         ['data:bind assoc]
         ['data:has? contains?]
         ['data:values (fn [row ks] (mapv row ks))]
         ['data:where-in (fn [rows key values]
                           (let [wanted (set values)]
                             (filterv #(contains? wanted (get % (keyword key))) rows)))]
         ['data:exclude (fn [xs ys] (vec (remove (set ys) xs)))]
         ['data:union (fn [xs ys] (vec (distinct (concat xs ys))))]
         ['data:column (fn [rows key] (mapv (keyword key) rows))]
         ['data:flatten-column (fn [rows key] (into [] (mapcat (keyword key)) rows))]
         ['fact:inspect facts/inspect]
         ['fact:match facts/match]
         ['ddb:draw-decisions draw]
         ['ddb:describe-conflicts describe]]))

(defn- named [choices assignment]
  (into [] (keep (fn [{:keys [name cell]}]
                   (when (contains? assignment cell) [name (assignment cell)]))) choices))

(defn- report [{:keys [choices tree nogoods answers] :as result} goal]
  (let [proofs (mapv #(update % :literals (partial named choices)) nogoods)
        path (mapv (fn [{:keys [assignment status]}]
                     {:path (named choices assignment) :status status}) tree)
        winner (first answers)]
    (cond-> (assoc (select-keys result [:status :tells :recoveries :pruned :answers])
                   :tree path :nogoods proofs :conflicts proofs)
      winner
      (assoc :answer winner
             :premises (mapv (fn [choice v] [(:name choice) v 1]) choices winner))
      (and winner goal (not (:all result)))
      (assoc :value (:value (situation/observe (:situation result) goal))))))

(defn- upstream [network frame choices relation]
  (when relation
    (let [step (facts/base network (env/resolve-binding-id network frame 'ddb:regress))
          order (zipmap (map :cell choices) (range))
          result (continuation/run network (assoc relation :blocked [] :next step))]
      (group-by #(apply max-key order (keys (:literals %)))
                (for [d (:blocked result) :when (seq d)]
                  {:literals d :reason 'unreachable})))))

(defn- prefix? [xs ys]
  (= xs (take (count xs) ys)))

(defn- reusable? [prior query]
  (let [before (:query prior)
        fields [:context :checks :goal :closed? :all? :limit :stable]]
    (and (or (and (:relation before) (:relation query))
             (and (:stable before) (:all? query) (= 'completed (get-in prior [:report :status]))))
         (= (select-keys before fields) (select-keys query fields))
         (prefix? (:bindings before) (:bindings query))
         (= (mapv :cell (:choices before)) (mapv :cell (:choices query)))
         (every? (fn [[old new]] (prefix? (:values old) (:values new)))
                 (map vector (:choices before) (:choices query))))))

(defn evaluate [state {:keys [choices limit checks closed? all? goal relation]} prior]
  (let [n (:program/net state)
        start (if (seq choices) 'ddb:enter 'ddb:inspect)
        f (facts/base n (env/resolve-binding-id n (:program/env state) start))
        outputs (mapv :cell choices)
        known (into #{} (map #(zipmap outputs %)) (get-in prior [:report :answers]))
        init {:next f :choices choices :checks checks :outputs outputs :known known
              :situation (situation/initial (world/speculative state))
              :ports (or (upstream n (:program/env state) choices relation) {})
              :stack [] :assignment {} :answers [] :nogoods (or (:nogoods prior) []) :tree []
              :limit (or limit 'unbounded) :all all? :closed closed? :pending false
              :tells 0 :recoveries 0 :pruned 0}
        result (continuation/run n init)]
    {:report (report result goal)
     :ports (:ports result)
     :nogoods (:nogoods result)
     :actions (when (= 'satisfied (:status result))
                (situation/actions (:situation result)))}))

(defn- publish-fields [state {:keys [out all?]} result prior]
  (let [report (:report result)
        fields (or (:fields prior)
                   (into {} (for [key [:answer :answers :value :status :premises :tree
                                      :tells :recoveries :pruned :conflicts :nogoods]]
                              [key (ids/stable-node-id :ddb/field out key)])))
        state (if (:fields prior)
                state
                (let [n (reduce nb/ensure-cell (:program/net state) (vals fields))
                      slots (mapv (fn [[k id]] [(symbol k) id]) fields)
                      [n props] (combinators/install-struct n slots out)]
                  (assoc state :program/net (nb/run-propagators n props))))
        tick (inc (or (:tick prior) 0))
        ;; A live report can lose its winner. Withdraw the old readings on
        ;; the same ports so existing and future readers see the same state.
        updates (for [[k id] fields
                      :let [v (get report k)]
                      :when (not= (find report k) (find (:report prior) k))]
                  {:cell-id id
                   :update (cond
                             (not all?) v
                             (contains? report k) (event/active-event id 'ddb tick v)
                             :else (event/retraction-event id 'ddb tick))})]
    (-> state
        (assoc-in [:ddb/queries out] (assoc result :fields fields :tick tick))
        (input/apply-program-updates (into (mapv world/tell-update (:actions result)) updates)))))

(defn- publish [state {:keys [out] :as query}]
  (let [prior (get-in state [:ddb/queries out])]
    (if (or (:actions prior) (= query (:query prior)))
      state
      (let [verified (when (reusable? prior query) prior)
            result (assoc (evaluate state query verified) :query query)]
        (if (or (:actions result) (:all? query) (:closed? query) (:limit query))
          (publish-fields state query result prior)
          (assoc-in state [:ddb/queries out] result))))))

(defn handle-settle [_ state _]
  (let [revision (:next-order state)]
    {:state
     (if (or (:source/pending? state) (= revision (:ddb/revision state)))
       state
       (let [ready (assoc state :ddb/revision revision)
             next-state (reduce publish ready (facts/questions ready))]
         (if (identical? (:program/net ready) (:program/net next-state))
           next-state
           (input/perform-boundary-effects next-state))))}))

(defn prepare! [session]
  (when-not (get-in @session [:session/extensions :lain/ddb])
    (world-language/prepare! session)
    (runtime/install-session-extension!
     session (extension/extension-bundle
              {:id :lain/ddb :bindings (bindings) :effects []
               :boundary-handlers
               [{:boundary/port :ddb :boundary/kind :ddb/settle
                 :effect/handler-symbol 'propagators.runtime.ddb.language/handle-settle}]})
     {:outbox-id (ids/boundary-outbox-id)})
    (loader/load-source! session (slurp (io/resource "propagators/runtime/ddb/search.lain"))))
  session)
