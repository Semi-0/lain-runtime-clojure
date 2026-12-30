(ns propagators.runtime.cli-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [propagators.runtime.cli :as cli]
            [propagators.runtime.session.clients :as clients]
            [propagators.runtime.session.program.source :as source])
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
                                "(+ answer 1) false nil 'ready\n"
                                "(define later (let-cell [port] port))\nlater\n"
                                "{:invalid :map}\n"
                                "(+ 1 ]\n"
                                "(+ 2 3)\n"
                                "(session:quit)\n"))]
    (is (= ["42" "43" "false" "nil" "ready" "<pending>" "5"]
           (str/split-lines out)))
    (is (str/includes? err "Lain does not support map literals"))
    (is (str/includes? err "Unmatched delimiter"))))

(deftest repl-can-load-an-entry-file
  (let [entry (File/createTempFile "lain-repl" ".lain")]
    (try
      (spit entry "(define loaded 8)")
      (is (= "9\n" (:out (session-output ["repl" (.getPath entry)]
                                        "(+ loaded 1)\n(session:quit)\n"))))
      (finally (.delete entry)))))

(deftest repl-reports-incomplete-forms-at-eof
  (let [{:keys [out err]} (session-output [] "(+ 1\n")]
    (is (str/blank? out))
    (is (str/includes? err "Incomplete Lain form"))))

(deftest repl-accepts-a-quote-across-lines-and-rejects-keyword-fields
  (let [{:keys [out err]}
        (session-output [] (str "'\nfield\n"
                                ":old-field\n"
                                "(struct :old-field 1)\n"
                                "(slot :old-field)\n"
                                "(session:quit)\n"))]
    (is (= "field\n" out))
    (is (= 3 (count (re-seq #"Lain does not support keyword literals. Use 'old-field." err))))))

(deftest runtime-does-not-inspect-or-rewrite-quoted-code
  (is (not (source/trace-form? "'(trace name result)")))
  (is (= "(quote (trace name result))"
         (source/normalize-trace-source "'(trace name result)")))
  (is (= [] (clients/block-targets "'(block 12)"))))

(deftest controls-are-ordinary-applications
  (let [{:keys [out err]}
        (session-output [] (str "(define pause-schedule (network [] (session:pause)))\n"
                                "(pause-schedule)\n"
                                "(session:status)\n"
                                "(session:resume)\n"
                                "(session:pause)\n"
                                "(session:help)\n"
                                "(session:quit)\n"
                                "(+ 5 6)\n"))]
    (is (str/includes? out "(session:topology 'label)"))
    (is (not (str/includes? out "11")))
    (is (not (str/includes? out "<pending>")))
    (is (= ["{:paused true}" "#:terminal{:paused? true}" "{:paused false}" "{:paused true}"]
           (str/split-lines err)))))

(deftest run-executes-session-forms-after-loading-an-entry
  (let [entry (File/createTempFile "lain-session" ".lain")
        exported (File/createTempFile "lain session graph" ".edn")]
    (try
      (spit entry "(define loaded 8)")
      (is (.delete exported))
      (let [{:keys [out err]}
            (session-output ["run" (.getPath entry)]
                            (str "(session:pause)\n"
                                 "(session:export-topology " (pr-str (.getPath exported)) ")\n"
                                 "(session:quit)\n"))]
        (is (str/blank? out))
        (is (= "{:paused true}\n" err))
        (is (str/starts-with? (slurp exported) "{:nodes [")))
      (finally
        (.delete entry)
        (.delete exported)))))
