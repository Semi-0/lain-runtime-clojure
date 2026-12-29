(ns propagators.runtime.api
  "Public runtime session, inspection, and speculative execution entrypoints."
  (:require [propagators.runtime.inspection.operators :as operators]
            [propagators.runtime.session.commands :as commands]
            [propagators.runtime.session.program :as program]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.state :as state]
            [propagators.runtime.situation :as situation]
            [propagators.runtime.world :as world]))

(def open-project project/open-project)
(def control! project/control!)

(def capture-world world/capture)
(def world? world/world?)
(def world-tell world/tell)
(def world-possible? world/possible?)
(def extend-world world/extend)
(def spawn-world world/spawn)
(def observe-world world/observe)
(def inspect-world world/inspect)
(def world-lineage world/lineage)
(def world-definition-action world/definition-action)
(def world-diff world/diff)
(def world-sources world/sources)
(def world-bindings world/bindings)
(def evaluate-world world/evaluate)

(def initial-situation situation/initial)
(def situation? situation/situation?)
(def extend-situation situation/extend)
(def replay-situation situation/replay)
(def join-situations situation/join)
(def join-worlds situation/join-worlds)
(def situation-world situation/world-of)
(def situation-parent situation/parent)
(def situation-action situation/action)
(def situation-actions situation/actions)
(def observe-situation situation/observe)
(def situation-possible? situation/possible?)
(def current-situation-observation? situation/current?)

(defn create-session
  [options]
  (state/new-session options))

(defn load-program
  [session source]
  (if (string? source)
    {:session session
     :graph (program/compile-source! session source)}
    (throw (ex-info "runtime source must be a string"
                    {:source source}))))

(defn dispatch-command
  [session command]
  (if (and (map? command) (keyword? (:op command)))
    (commands/handle-command! session command)
    (throw (ex-info "runtime command must contain a keyword :op"
                    {:command command}))))

(defn- stable-edge
  [edge]
  (if (and (sequential? edge) (= 2 (count edge)))
    {:from (first edge) :to (second edge)}
    (throw (ex-info "semantic graph edge must contain two node IDs"
                    {:edge edge}))))

(defn- stable-graph
  [graph]
  (let [nodes (or (:nodes graph) {})
        values (or (:values graph) {})
        aliases (or (:node-aliases graph) (:aliases graph) {})]
    {:schema-version 1
     :nodes (into {}
                  (map (fn [[node-id label]]
                         [node-id {:label (str label)
                                   :value (get values node-id)}]))
                  nodes)
     :edges (mapv stable-edge (or (:edges graph) []))
     :aliases aliases}))

(defn inspect
  [session request]
  (if (not (map? request))
    (throw (ex-info "runtime inspection request must be a map"
                    {:request request}))
    (case (:kind request)
      :semantic-graph (stable-graph (:graph (state/require-state @session)))
      :call-graph (operators/call-graph @session (:name request))
      :trace-frame (operators/trace-frame @session (:name request) (:index request))
      :unresolved-operators (operators/unresolved @session)
      (if (keyword? (:op request))
        (dispatch-command session request)
        (throw (ex-info "unsupported runtime inspection request" {:request request}))))))
