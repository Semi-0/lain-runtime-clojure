(ns propagators.runtime.world-test
  (:require [clojure.test :refer [deftest is testing]]
            [propagators.infra.cells.value :as value]
            [propagators.infra.ids :as ids]
            [propagators.runtime :as runtime]
            [propagators.runtime.api :as api]))

(defn- session-with [source]
  (let [session (api/create-session {})]
    (when-let [error (:error (runtime/extend-source! session {:source source}))]
      (throw (ex-info (:message error) error)))
    session))

(deftest snapshots-isolate-branches-and-retain-native-support
  (let [session (session-with "(define a (let-cell [port] port)) (define b (let-cell [port] port)) (define sum (+ a b))")
        before @session
        root (api/capture-world session)
        a (:cell (api/observe-world root 'a))
        b (:cell (api/observe-world root 'b))
        left (api/extend-world root (api/world-tell a 2))
        sibling (api/extend-world root (api/world-tell "a" 8))
        complete (api/extend-world left (api/world-tell 'b 3))
        result (api/observe-world complete "sum")]
    (is (api/world? root))
    (is (identical? before @session))
    (is (= {:cell a :value value/nothing :status :pending :open? true
            :evidence #{} :versions #{}}
           (api/observe-world root a)))
    (is (= [2 8 2] (mapv #(get (api/observe-world % a) :value) [left sibling complete])))
    (is (= :pending (:status (api/observe-world left 'sum))))
    (is (= :ready (:status result)))
    (is (= 5 (:value result)))
    (is (= #{a b} (set (map :support/source (:evidence result)))))
    (is (= (set (map :support/premise (:evidence result)))
           (set (map :tms/premise (:versions result)))))
    (is (every? :tms/active? (:versions result)))
    (is (seq (:node/outputs (api/inspect-world root a))))
    (is (= (api/world-lineage left) (:parent (api/world-lineage complete))))
    (is (= {:op :tell :cell b :value 3} (:action (api/world-lineage complete))))
    (is (api/world-possible? root (api/world-tell a 9)))
    (is (false? (api/world-possible? left (api/world-tell a 9))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"open cell"
                          (api/extend-world left (api/world-tell a 9))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid world action"
                          (api/extend-world root {:op :unsupported :source "(define x 1)"})))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid world action"
                          (api/extend-world root (api/world-tell a root))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Unknown world cell"
                          (api/observe-world root (ids/new-node-id))))
    (is (= a (:cell (api/inspect-world (api/spawn-world root) a))))))

(deftest world-excludes-later-live-session-revisions
  (let [session (session-with "(define x (let-cell [port] port))")
        before (api/capture-world session)]
    (runtime/extend-source! session {:source "(-> 6 x) (define newer (+ x 1))"})
    (let [after (api/capture-world session)]
      (is (= :pending (:status (api/observe-world before 'x))))
      (is (= 6 (:value (api/observe-world after 'x))))
      (is (= 7 (:value (api/observe-world after 'newer))))
      (is (= 9 (:value (api/observe-world (api/extend-world before (api/world-tell 'x 9)) 'x))))
      (is (= 6 (:value (api/observe-world (api/capture-world session) 'x))))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Unknown world cell"
                            (api/observe-world before 'newer))))))

(deftest speculative-actions-do-not-deliver-runtime-boundary-effects
  (let [source-file (java.io.File/createTempFile "lain-world-boundary" ".lain")
        written (atom [])]
    (try
      (spit source-file "(define x (let-cell [port] port)) (|> x console:out)")
      (let [session (api/open-project {:file source-file :console-writer #(swap! written conj %)})
            before @session
            snapshot (api/capture-world session)]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"cannot send runtime boundary requests"
                              (api/extend-world snapshot (api/world-tell 'x 42))))
        (is (empty? @written))
        (is (identical? before @session))
        (is (= :pending (:status (api/observe-world snapshot 'x)))))
      (finally (.delete source-file)))))

(deftest situations-retain-actions-and-test-current-observations
  (let [root (-> (session-with "(define a (let-cell [port] port)) (define b (let-cell [port] port)) (define sum (+ a b))")
                 api/capture-world api/initial-situation)
        first-step (api/extend-situation root (api/world-tell 'a 6))
        spawn (api/extend-situation first-step {:op :spawn})
        tip (api/extend-situation spawn (api/world-tell 'b 4))
        actions (api/situation-actions tip)
        replay (api/replay-situation root actions)
        observation (api/observe-situation tip 'sum)]
    (is (api/situation? root))
    (is (nil? (api/situation-parent root)))
    (is (identical? spawn (api/situation-parent tip)))
    (is (= {:op :initial} (api/situation-action root)))
    (is (= [:tell :spawn :tell] (mapv :op actions)))
    (is (= actions (api/situation-actions replay)))
    (is (= 10 (:value observation)))
    (is (api/current-situation-observation? replay observation))
    (is (false? (boolean (api/current-situation-observation? root observation))))
    (is (= :pending (:status (api/observe-situation root 'sum))))
    (is (identical? root (api/replay-situation root [])))))

(deftest join-replays-and-checks-both-branches
  (let [root (-> (session-with "(define a (let-cell [port] port)) (define b (let-cell [port] port)) (define sum (+ a b))")
                 api/capture-world api/initial-situation)
        a (api/extend-situation root (api/world-tell 'a 2))
        b (api/extend-situation root (api/world-tell 'b 3))
        other-a (api/extend-situation root (api/world-tell 'a 9))
        same-a (api/extend-situation root (api/world-tell 'a 2))
        combined (api/join-situations root a b [(api/observe-situation a 'a)])]
    (is (api/situation? combined))
    (is (= 5 (:value (api/observe-situation combined 'sum))))
    (is (= :pending (:status (api/observe-situation a 'b))))
    (is (= :pending (:status (api/observe-situation b 'a))))
    (is (= [(api/situation-action a)]
           (api/situation-actions (api/join-situations root a same-a))))
    (is (= :incompatible (api/join-situations root a other-a)))
    (is (= :incompatible (api/join-situations root a b [(api/observe-situation other-a 'a)])))
    (is (= :incompatible (api/join-situations a a b))))
  (testing "different input cells can cause a contradiction in a shared output"
    (let [root (-> (session-with "(define a (let-cell [port] port)) (define b (let-cell [port] port)) (define shared (let-cell [port] port)) (-> a shared) (-> b shared)")
                   api/capture-world api/initial-situation)
          a (api/extend-situation root (api/world-tell 'a 1))
          b (api/extend-situation root (api/world-tell 'b 2))]
      (is (= :contradiction
             (:status (api/observe-situation (api/extend-situation a (api/world-tell 'b 2)) 'shared))))
      (is (= :incompatible (api/join-situations root a b))))))

(deftest pure-source-actions-and-shadowed-bindings
  (let [session (session-with "(define a 2) (define prior (network [] a))")
        root (api/capture-world session)
        left (api/extend-world root (api/world-definition-action :rewrite 'a "7"))
        right (api/extend-world root {:op :load :source "(define b (+ a (f 10))) (define f (network [x] (+ x 2)))"})
        shadow (api/extend-world left {:op :forget :name "a"})
        occupied (api/extend-world shadow (api/world-tell 'a 8))
        joined (api/join-worlds root left right)]
    (is (= [2 7 8] (mapv #(api/evaluate-world % "a") [root left occupied])))
    (is (= 2 (api/evaluate-world left "(prior)")))
    (is (= 14 (api/evaluate-world right "b")))
    (is (= 19 (api/evaluate-world joined "b")))
    (is (= 7 (:value (api/observe-world occupied (:cell (api/observe-world left 'a))))))
    (is (= :pending (:status (api/observe-world shadow 'a))))
    (is (= ['b 'f] (api/world-bindings right)))
    (is (= 1 (count (api/world-sources left))))
    (is (= [:rewrite :forget :tell] (mapv :op (api/world-diff root occupied))))
    (is (= :incompatible (api/join-worlds root left (api/extend-world root (api/world-definition-action :rewrite 'a "9")))))
    (is (false? (api/world-possible? root {:op :load :source "(define a 99)"})))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"already supplied"
                          (api/evaluate-world root "(load-lain \"no.lain\")")))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Unknown world cell"
                          (api/observe-world root 'b)))))
