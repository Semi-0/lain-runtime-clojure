(ns propagators.runtime.project
  (:require [propagators.runtime.inspection.sequence :as sequence-trace]
            [propagators.runtime.operators.trace :as trace-ops]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [propagators.compiler.lowering.one-time-network :as inspection]
            [propagators.runtime :as runtime]
            [propagators.runtime.boundary.session-control :as control-effects]
            [propagators.runtime.boundary.terminal :as terminal-effects]
            [propagators.runtime.boundary.time :as time-effects]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.operators.session-control :as session-control]
            [propagators.runtime.operators.terminal :as terminal]
            [propagators.runtime.operators.time :as time]
            [propagators.runtime.operators.ttms :as ttms]
            [propagators.runtime.operators.combinators :as combinators]
            [propagators.runtime.session.extension :as extension]
            [propagators.runtime.session.environment-io :as environment-io]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.runtime.session.program :as program]
            [propagators.runtime.session.state :as state]
            [propagators.runtime.world.language :as world-language])
  (:import [clojure.lang Compiler DynamicClassLoader RT]))

(defn- manifest [root]
  (let [file (io/file root "lain.edn")]
    (if (.isFile file) (edn/read-string (slurp file)) {})))

(defn- rooted [root path] (.getCanonicalFile (io/file root path)))

(defn- snapshot [root]
  (let [{:keys [extensions sources]} (manifest root)
        fingerprint (fn [path]
                      (let [file (rooted root path)]
                        [path (environment-io/file-digest file)]))]
    (concat (map (fn [entry]
                   [[:extension (:id entry)] entry
                    (mapv fingerprint (cond-> (:jars entry) (:script entry) (conj (:script entry))))])
                 extensions)
            (map (fn [source] [[:source source] source [(fingerprint source)]]) sources))))

(defn- install-host! [session root {:keys [script jars factory id]}]
  (let [thread (Thread/currentThread)
        previous (.getContextClassLoader thread)
        host-loader (DynamicClassLoader. (or (:terminal/class-loader @session) (RT/baseLoader)))]
    (doseq [jar jars] (.addURL host-loader (.toURL (.toURI (rooted root jar)))))
    (try
      (.setContextClassLoader thread host-loader)
      (with-bindings {Compiler/LOADER host-loader}
        (when script (load-file (.getPath (rooted root script))))
        (let [bundle ((requiring-resolve factory))]
          (when-not (= id (extension/extension-id bundle))
            (throw (ex-info "Extension factory returned a different id" {:id id})))
          (runtime/install-session-extension! session bundle {:outbox-id (ids/boundary-outbox-id)})))
      (swap! session assoc :terminal/class-loader host-loader)
      (finally (.setContextClassLoader thread previous)))))

(defn- check-entry!
  ([session] (check-entry! session nil))
  ([session before]
   (when-not (= (:runtime/errors before) (:runtime/errors @session))
     (when-let [error (last (:runtime/errors @session))]
       (throw (ex-info (:message error) error))))
   (doseq [[id {:keys [request status receipt]}] (:environment/effects @session)
           :when (and (= :failed status)
                      (not= status (get-in before [:environment/effects id :status]))
                      (#{:environment/load-lain :environment/load-primitive-environment}
                       (:boundary/kind request)))]
     (throw (ex-info (str "Failed to import " (get-in request [:boundary/payload :file])
                          ". " (get-in receipt [:diagnostics 0 :message]))
                     receipt)))))

(defn extend! [session]
  (locking session
    (let [root (:terminal/root @session)
          entries (vec (snapshot root))
          indexed (into {} (map (juxt first identity)) entries)
          installed (:terminal/extensions @session)]
      (when-not (= (count entries) (count indexed))
        (throw (ex-info "Project contains duplicate extension ids or sources" {})))
      (doseq [[key previous] installed]
        (when-not (= previous (indexed key))
          (throw (ex-info "An installed extension changed. Use (session:restart)." {:entry key}))))
      (let [candidate (atom (update @session :runtime/options dissoc :console-writer :port-writer))
            additions (remove #(contains? installed (first %)) entries)]
        (doseq [[[type _] entry] additions]
          (case type
            :extension (install-host! candidate root entry)
            :source (loader/load-file! candidate (rooted root entry))))
        (when (seq additions)
          (check-entry! candidate)
          (reset! session (-> @candidate
                              (assoc :terminal/extensions indexed)
                              (assoc :runtime/options (:runtime/options @session))
                              program/repair-unresolved-application-operators)))
        {:added (count additions)}))))

(defn- install-reflection! [session]
  (when-not (get-in @session [:session/extensions :lain/reflection])
    (runtime/install-session-extension!
     session (extension/extension-bundle
              {:id :lain/reflection :bindings (inspection/trace-environment) :effects []})
     {})))

(defn- install-sequence! [holder session]
  (when-not (:sequence/log @session)
    (runtime/install-session-extension!
     session (extension/extension-bundle
              {:id :lain/sequence
               :bindings [['tracer:sequence
                           (#'trace-ops/configured-observer 'tracer:sequence :high-level
                            {:sequence? true} (ids/runtime-graph-id) (ids/boundary-outbox-id))]
                          ['visualize:sequence sequence-trace/visualizer]]
               :effects []}) {})
    (swap! session assoc :sequence/log (reset! holder (sequence-trace/journal)))))

(defn open-project [{:keys [file console-writer port-writer libraries]}]
  (let [entry (when file (.getCanonicalFile (io/file file)))
        root (if entry (.getParentFile entry) (.getCanonicalFile (io/file ".")))
        holder (atom nil)
        session (runtime/new-session {:console-writer console-writer
                                      :port-writer port-writer
                                     :libraries (merge {"lain:sequence" (partial install-sequence! holder)
                                                 "lain:world" world-language/prepare!
                                                        "lain:reflection" install-reflection!
                                                        "lain:ttms" ttms/prepare!
                                                        "lain:ddb" ddb/prepare!} libraries)
                                     :after-clock-update runtime/schedule-trace-refreshes!})]
    (runtime/install-session-extension!
     session (extension/extension-bundle
              {:id :lain/terminal
               :bindings (into time/bindings (concat terminal/bindings combinators/bindings session-control/bindings))
               :effects []
               :boundary-handlers (into terminal-effects/handlers (concat time-effects/handlers control-effects/handlers))})
     {:outbox-id (ids/boundary-outbox-id)})
    (swap! session assoc :terminal/root root :sequence/holder holder)
    (loader/load-source! session (slurp (io/resource "propagators/runtime/terminal.lain")))
    (extend! session)
    (when entry (sequence-trace/observing holder #(loader/load-file! session entry)))
    (world-language/publish-when-requested! session)
    (check-entry! session)
    session))

(defn start! [session]
  (runtime/schedule-clock-subscriptions! session))

(defn close! [session]
  (loader/stop-session-resources! session))

(defn submit-source! [session request]
  (locking session
    (let [before @session
          result (sequence-trace/observing (:sequence/holder @session) #(runtime/extend-source! session request))]
      (when (seq (:blocks result))
        (runtime/refresh-trace-subscriptions! session)
        (start! session))
      (world-language/publish-when-requested! session)
      (check-entry! session before)
      result)))

(defn set-premise! [session name active?]
  (locking session
    (when-not (contains? (:terminal/premises @session) name)
      (throw (ex-info "Unknown clock premise" {:premise name})))
    (state/mutate-session! session #(time-effects/set-clock-premise % name active?))
    (start! session)))

(defn control! [session {:keys [op premise]}]
  (case op
    :pause (do (state/mutate-session! session #(assoc % :terminal/paused? true))
               {:paused true})
    :resume (do (state/mutate-session! session #(assoc % :terminal/paused? false))
                {:paused false})
    :assert (set-premise! session premise true)
    :retract (set-premise! session premise false)
    :extend (locking session
              (let [result (extend! session)]
                (when (pos? (:added result)) (start! session))
                result))
    :status (select-keys @session [:terminal/paused? :terminal/premises])
    (throw (ex-info "Unknown session control" {:op op}))))
