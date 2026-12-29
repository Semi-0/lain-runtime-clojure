#!/usr/bin/env bash
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
jdk=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}
cat > "$tmp/Greeting.java" <<'JAVA'
package demo;
public class Greeting {
  public static String text() { return "hello from the jar"; }
}
JAVA
mkdir "$tmp/classes"
"$jdk/bin/javac" --release 17 -d "$tmp/classes" "$tmp/Greeting.java"
"$jdk/bin/jar" cf "$tmp/greeting.jar" -C "$tmp/classes" .
cat > "$tmp/greeting.clj" <<'CLOJURE'
(ns demo.preview
  (:require [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.message :refer [message]]
            [propagators.runtime.session.extension :as extension])
  (:import [demo Greeting]))
(defn bundle []
  (extension/extension-bundle
   {:id :demo/format :effects []
    :bindings [['demo:greeting
                (operator/propagator-operator
                 {:name 'demo:greeting
                  :activate (fn [_ _ [out] _]
                              [(message out (Greeting/text))])})]]}))
CLOJURE
printf '%s\n' '42' > "$tmp/main.lain"
export LAIN_EXTENSION_FIXTURE="$tmp"
clojure -J-Xmx768m -J-XX:ActiveProcessorCount=2 -M -e '
(require (quote [propagators.runtime.project :as project])
         (quote [propagators.runtime.session.file-loader :as loader])
         (quote [clojure.java.io :as io]))
(let [root (System/getenv "LAIN_EXTENSION_FIXTURE")
      printed (atom [])
      session (project/open-project {:file (io/file root "main.lain")
                                     :console-writer #(swap! printed conj (:value %))})]
  (spit (io/file root "lain.edn")
        (pr-str {:extensions [{:id :demo/format :script "greeting.clj"
                               :jars ["greeting.jar"] :factory (symbol "demo.preview" "bundle")}]}))
  (assert (= {:added 1} (project/extend! session)))
  (assert (= {:added 0} (project/extend! session)))
  (loader/load-source! session "(|> (demo:greeting) console:out)")
  (assert (= ["hello from the jar"] @printed))
  (println "Java-backed live extension passed"))'
