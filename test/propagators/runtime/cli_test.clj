(ns propagators.runtime.cli-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [propagators.runtime.boundary.terminal :as terminal]
            [propagators.runtime.cli :as cli]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.clients :as clients]
            [propagators.runtime.session.clock :as clock]
            [propagators.runtime.session.program.source :as source])
  (:import [java.io File StringWriter]))

(defn- session-output [args input]
  (let [out (StringWriter.)
        err (StringWriter.)]
    (binding [*out* out *err* err]
      (with-in-str input (apply cli/-main args)))
    {:out (str/replace (str out) #"(?:lain|\.\.\.)> " "")
     :err (str err)}))

(deftest cli-help-is-complete-and-does-not-open-a-project
  (with-redefs [project/open-project (fn [& _] (throw (AssertionError. "unexpected project")))]
    (let [guides (mapv #(session-output [%] "") ["help" "-h" "--help"])
          guide (:out (first guides))]
      (is (apply = guides))
      (is (= (session-output ["version"] "") (session-output ["--version"] "")))
      (is (empty? (:err (first guides))))
      (doseq [form ["lain repl [FILE]" "lain run FILE" "lain update VERSION"
                    "lain version" "lain --version" "lain help" "-h" "--help" "(session:help)"]]
        (is (str/includes? guide form))))))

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

(deftest nested-delivery-cannot-replay-an-older-value-or-revive-a-retracted-event
  (let [out (atom [])
        deliver (fn [s [id epoch value]]
                  (:state (terminal/handle-print
                           nil s {:boundary/id id :boundary/epoch epoch
                                  :boundary/payload {:value value :active? (some? value)
                                                     :source id}})))]
    (reduce deliver {:runtime/options {:console-writer #(swap! out conj (:value %))}}
            [[:a 3 :new] [:a 1 :old] [:b 1 :independent] [:a 3 :new]
             [:a 5 nil] [:a 4 :stale] [:a 6 :restored]])
    (is (= [:new :independent :restored] @out))))

(deftest console-explains-contradiction-with-or-without-an-existing-listener
  (let [conflict "Contradiction in a\n  1\n  2\n"]
    (is (= {:out (str conflict "true\n" conflict) :err ""}
           (session-output [] "(define a 1)\n(define a 2)\n(console:out a)\n(contradiction? a)\na\n")))
    (is (= {:out (str "1\n" conflict) :err ""}
           (session-output [] "(define a 1)\n(|> a console:out)\n(define a 2)\n")))
    (is (= {:out (str "1\n" conflict) :err ""}
           (session-output [] "(define a 1)\n(console:out a)\n(-> 2 a)\n")))
    (is (= {:out "1\n" :err ""}
           (session-output [] "(define a 1)\n(define a 1)\n(console:out a)\n")))))

(deftest a-listener-follows-active-claims-through-conflict-and-recovery
  (let [entry (File/createTempFile "lain-conflict" ".lain")
        observed "10\n [premises: east@3]\n"
        conflict "Contradiction in reading\n  10 [premises: east@3]\n  20 [premises: west@"]
    (try
      (spit entry "(define reading (premise-input 10 'east 3))
                   (console:out reading)
                   (premise-input 20 'west 2 reading)
                   (premise-retract 'west 4 reading)")
      (is (= {:out (str observed conflict "2]\n" observed conflict "5]\n") :err ""}
             (session-output ["run" (.getPath entry)]
                             "(premise-believe 'west 5 reading)\n(session:quit)\n")))
      (is (= {:out (str observed conflict "2]\n" observed conflict "5]\n") :err ""}
             (session-output ["repl" (.getPath entry)]
                             "(premise-believe 'west 5 reading)\n(session:quit)\n")))
      (finally (.delete entry)))))

(deftest console-prints-all-active-premise-epochs
  (let [entry (File/createTempFile "lain-premises" ".lain")]
    (try
      (spit entry "(define reading
                     (let-cell [value]
                       (premise-input 20 'calibration 3 value)
                       (premise-input 20 'confirmation 7 value)
                       value))
                   (|> reading console:out)")
      (is (= {:out "20\n [premises: calibration@3, confirmation@7]\n" :err ""}
             (session-output ["run" (.getPath entry)] "(session:quit)\n")))
      (finally (.delete entry)))))

(deftest conflicting-temporal-values-retain-both-source-revisions
  (let [entry (File/createTempFile "lain-events" ".lain")]
    (try
      (spit entry "(load-lain \"lain:ttms\")
                   (define east (ttms:init 10 3))
                   (define west (ttms:init 20 2))
                   (define reading (let-cell [in] in))
                   (-> east reading)
                   (-> west reading)
                   (console:out reading)
                   (console:out (contradiction? reading))")
      (is (= {:out (str "Contradiction in reading\n"
                        "  10 [source: east, timestamp: 3]\n"
                        "  20 [source: west, timestamp: 2]\ntrue\n")
              :err ""}
             (session-output ["run" (.getPath entry)] "")))
      (finally (.delete entry)))))

(deftest feedback-shows-each-visible-conflict-once-with-its-evidence
  (let [entry (File/createTempFile "lain-feedback" ".lain")]
    (try
      (spit entry "(load-lain \"lain:ttms\")
                   (define x (ttms:init 0 1))
                   (-> (+ x 0) x)
                   (ttms:send x 2 1)
                   (console:out x)")
      (is (= {:out (str "Contradiction in x\n"
                        "  0 [source: x, timestamp: 1]\n"
                        "  1 [source: x, timestamp: 2]\n"
                        "  <contradiction> [dependencies: x@1, x@2]\n")
              :err ""}
             (session-output ["run" (.getPath entry)] "")))
      (finally (.delete entry)))))

(deftest console-prints-contributing-sources-of-derived-events
  (let [out (StringWriter.)]
    ((#'cli/writer out) {:value 3
                        :source [:event/derived :addition]
                        :timestamp #{{:source :left :timestamp 1} {:source :right :timestamp 2}}
                        :event-dependencies #{[:left 1] [:right 2]}
                        :premises [:right-enabled :left-enabled]})
    (is (= "3\n [premises: left-enabled, right-enabled, dependencies: left@1, right@2]\n"
           (str out)))))

(deftest console-prints-clock-provenance-and-omits-empty-metadata
  (let [entry (File/createTempFile "lain-console" ".lain")]
    (try
      (spit entry (str "(|> 42 console:out)\n"
                       "(define pulse (time:in 60000))\n"
                       "(-> pulse (console:echo \"hello\"))\n"))
      (with-redefs [project/start! (fn [session]
                                    (let [id (first (keys (:clock/subscriptions @session)))]
                                      (clock/tick-clock! session id (constantly 1000))))]
        (let [{:keys [out err]} (session-output ["run" (.getPath entry)] "(session:quit)\n")]
          (is (= ["42" "hello" " [source: clock-1, timestamp: 1, premises: clock-1-enabled]"]
                 (take 3 (str/split-lines out))))
          (is (str/blank? err))))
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

(deftest imports-use-the-same-compiler-in-files-and-in-the-repl
  (let [source (slurp "examples/choose.lain")
        file (session-output ["run" "examples/choose.lain"] "(|> (session:undefined) console:out)\n(session:quit)\n")
        live (session-output [] (str source "\n(|> (session:undefined) console:out)\n(session:quit)\n"))]
    (doseq [{:keys [out err]} [file live]]
      (is (str/blank? err))
      (is (every? (set (str/split-lines out)) ["15" "[[shift ten 1]]" "[]"])))
    (is (= 3 (count (str/split-lines (:out file)))))))

(deftest undefined-returns-a-composable-snapshot
  (doseq [form ["(session:undefined)"
                "(|> (session:undefined) console:out)"
                "(define scan (session:undefined))\n(console:out scan)"]]
    (is (= {:out "[]\n" :err ""} (session-output [] (str form "\n")))))
  (let [{:keys [out err]} (session-output
                           [] (str "(later 5)\n"
                                   "(define before (session:undefined))\n"
                                   "(define later (network [x] x))\n"
                                   "(console:out before)\n"
                                   "(|> (session:undefined) console:out)\n"))]
    (is (str/blank? err))
    (is (str/includes? out ":operator later, :status :waiting-for-operator"))
    (is (str/ends-with? out "\n[]\n"))
    (is (not (str/includes? out "/queued")))))

(deftest sequence-is-an-opt-in-observer
  (let [{:keys [out err]}
        (session-output [] (str "(load-lain \"lain:sequence\")\n"
                                "(define x 5)\n"
                                "(define y (+ x 2))\n"
                                "(console:out y)\n"
                                "(|> (tracer:sequence y) (visualize:sequence) console:out)\n"))]
    (is (str/blank? err))
    (is (some #{"7"} (str/split-lines out)))
    (is (str/includes? out "@sequence "))
    (is (str/includes? out ":destination \"y\""))))
