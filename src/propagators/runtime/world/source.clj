(ns propagators.runtime.world.source
  "Pure source actions evaluated with the split compiler."
  (:require [propagators.compiler.main :as compiler]
            [propagators.compiler.model.env :as env]
            [propagators.runtime.ids :as ids]
            [propagators.runtime.session.program :as program]))

(defn forms [source]
  (when-not (and (string? source) (<= 1 (count source) 32768))
    (throw (ex-info "Expected 1–32768 characters of Lain source" {})))
  (let [forms (program/read-source-forms source)]
    (when (some '#{load-lain load-primitive-environment}
                (tree-seq coll? seq forms))
      (throw (ex-info "A world uses libraries already supplied by its host" {})))
    forms))

(defn definition-names [forms]
  (into []
        (keep (fn [form]
                (when (and (seq? form) (= 'define (first form))
                           (symbol? (second form)))
                  (second form))))
        forms))

(defn- binding-name [x]
  (when (or (string? x) (symbol? x))
    (let [s (str x)]
      (when (re-matches #"[A-Za-z_][A-Za-z0-9_?!:+*/<>=.-]*" s)
        (symbol s)))))

(defn definition [op label expression]
  (let [name (binding-name label)]
    (when-not (and (#{:define :rewrite} op) name (= 1 (count (forms expression))))
      (throw (ex-info "Expected a binding name and one Lain expression" {})))
    {:op op :name name :source (str "(define " name " " expression "\n)")}))

(defn action-data [lookup {:keys [op source name] :as action}]
  (case op
    :forget (when-let [sym (binding-name name)]
              (when (and (= action {:op :forget :name name}) (lookup sym))
                {:action {:op :forget :name sym} :names [sym]}))

    (:load :define :rewrite)
    (let [expressions (forms source)
          names (definition-names expressions)
          sym (binding-name name)]
      (when (case op
              :load (and (= action {:op op :source source}) (not-any? lookup names))
              (and (= action {:op op :name name :source source})
                   (= [sym] names) (= 1 (count expressions))
                   (= (= op :rewrite) (boolean (lookup sym)))))
        {:action (cond-> {:op op :source source} sym (assoc :name sym))
         :forms expressions :names names}))

    nil))

(defn install
  [network environment {:keys [action forms names]} lookup]
  (let [frame (ids/stable-node-id :world/frame environment action)
        bindings (mapv (fn [sym]
                         (let [id (ids/stable-node-id :world/binding sym (lookup sym) action)]
                           [sym (env/cell-binding id)]))
                       (distinct names))
        {:keys [net props]} (env/declare-child network environment frame bindings)
        settled (program/settle-application-props net props)]
    (if (seq forms)
      (let [{:keys [net env props cell]}
            (compiler/compile-program
             forms frame (program/runtime-compile-options {:net settled :seed frame}))]
        {:network (program/settle-application-props net props)
         :environment env :cell cell})
      {:network settled :environment frame})))
