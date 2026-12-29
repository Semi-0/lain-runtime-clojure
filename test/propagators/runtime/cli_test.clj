(ns propagators.runtime.cli-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [propagators.runtime.cli :as cli])
  (:import [java.io File StringWriter]))

(defn- session-output [args input]
  (let [out (StringWriter.)
        err (StringWriter.)]
    (binding [*out* out *err* err]
      (with-in-str input (apply cli/-main args)))
    {:out (str/replace (str out) #"(?:lain|\.\.\.)> " "")
     :err (str err)}))

(deftest bare-lain-evaluates-forms-in-one-project-session
  (let [{:keys [out err]}
        (session-output [] (str "; a comment\n"
                                "(define answer\n  (+ 40 2))\n"
                                "answer\n"
                                "(+ answer 1) false nil :ready\n"
                                "(define later)\nlater\n"
                                "{:invalid :map}\n"
                                "(+ 1 ]\n"
                                "(+ 2 3)\n"
                                ":quit\n"))]
    (is (= ["42" "43" "false" "nil" ":ready" "<pending>" "5"]
           (str/split-lines out)))
    (is (str/includes? err "Lain does not support map literals"))
    (is (str/includes? err "Unmatched delimiter"))))

(deftest repl-can-load-an-entry-file
  (let [entry (File/createTempFile "lain-repl" ".lain")]
    (try
      (spit entry "(define loaded 8)")
      (is (= "9\n" (:out (session-output ["repl" (.getPath entry)]
                                        "(+ loaded 1)\n:quit\n"))))
      (finally (.delete entry)))))

(deftest repl-reports-incomplete-forms-at-eof
  (let [{:keys [out err]} (session-output [] "(+ 1\n")]
    (is (str/blank? out))
    (is (str/includes? err "Incomplete Lain form"))))
