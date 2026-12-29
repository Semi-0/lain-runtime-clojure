(ns propagators.runtime.situation
  "Situation calculus over immutable runtime worlds."
  (:refer-clojure :exclude [extend])
  (:require [propagators.infra.cells.value :as value]
            [propagators.runtime.world :as world]))

(deftype Situation [world parent action])

(defn situation? [x] (instance? Situation x))

(defn- checked-situation [situation]
  (when-not (situation? situation)
    (throw (ex-info "Expected a situation" {})))
  situation)

(defn initial [world]
  (world/lineage world)
  (Situation. world nil {:op :initial}))

(defn world-of [situation]
  (.-world ^Situation (checked-situation situation)))

(defn parent [situation]
  (.-parent ^Situation (checked-situation situation)))

(defn action [situation]
  (.-action ^Situation (checked-situation situation)))

(defn extend
  "Apply an action in a new situation whose parent is the original situation."
  [situation action]
  (let [child (world/extend (world-of situation) action)]
    (Situation. child situation (:action (world/lineage child)))))

(defn actions
  "Read the ordered actions since the initial situation."
  [situation]
  (loop [current (checked-situation situation)
         history ()]
    (if-let [previous (parent current)]
      (recur previous (conj history (action current)))
      (vec history))))

(defn replay
  "Replay actions on a situation. Any failure leaves the situation intact."
  [situation actions]
  (when-not (sequential? actions)
    (throw (ex-info "Situation replay requires a sequence of actions" {})))
  (reduce extend (checked-situation situation) actions))

(defn observe [situation target]
  (world/observe (world-of situation) target))

(defn possible? [situation action]
  (world/possible? (world-of situation) action))

(defn current?
  "Check that an observation's settled value and evidence still agree."
  [situation observation]
  (and (#{:ready :contradiction} (:status observation))
       (= observation (observe situation (:cell observation)))))

(defn failure? [situation observation]
  (and (or (value/contradiction? (:value observation)) (false? (:value observation)))
       (current? situation observation)))

(defn root-id [situation]
  (loop [current situation]
    (if-let [previous (parent current)]
      (recur previous)
      (:id (world/lineage (world-of current))))))

(defn- suffix [origin tip]
  (loop [current tip
         steps ()]
    (cond
      (identical? origin current) steps
      (nil? current) nil
      :else (recur (parent current) (conj steps current)))))

(defn- join-steps [origin steps]
  (:joined
   (reduce
    (fn [{:keys [joined tells] :as result} step]
      (let [{:keys [op cell value] :as a} (action step)]
        (case op
          :forget (reduced nil)
          :tell (if (contains? tells cell)
                  (if (= value (get tells cell)) result (reduced nil))
                  {:joined (extend joined a) :tells (assoc tells cell value)})
          (assoc result :joined (extend joined a)))))
    {:joined origin :tells {}}
    steps)))

(defn join
  "Replay two descendants from origin, coalescing equal tells. Return
  :incompatible if actions conflict or any checked observation changes."
  ([origin left right] (join origin left right []))
  ([origin left right observations]
   (let [origin (checked-situation origin)
         left (suffix origin (checked-situation left))
         right (suffix origin (checked-situation right))
         written (set (mapcat (comp world/action-bindings action) left))]
     (or (when (and left right
                    (not-any? written (mapcat (comp world/action-bindings action) right)))
           (try
             (let [steps (concat left right)
                   joined (join-steps origin steps)]
               (when (and joined
                          (not (world/new-conflict? (world-of origin) (world-of joined)))
                          (every? #(current? joined %) observations)
                          (every? (fn [step]
                                    (let [{:keys [op cell value]} (action step)]
                                      (or (not= :tell op)
                                          (let [observation (observe step cell)]
                                            (and (= value (:value observation))
                                                 (current? joined observation))))))
                                  steps))
                 joined))
             (catch clojure.lang.ExceptionInfo _ nil)))
         :incompatible))))

(defn join-worlds [base left right]
  (let [origin (initial base)]
    (try
      (let [branch #(replay origin (world/diff base %))
            joined (join origin (branch left) (branch right))]
        (if (situation? joined) (world-of joined) joined))
      (catch clojure.lang.ExceptionInfo _ :incompatible))))
