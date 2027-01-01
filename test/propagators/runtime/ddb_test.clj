(ns propagators.runtime.ddb-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [propagators.compiler.lowering.application :as app]
            [propagators.compiler.model.env :as env]
            [propagators.infra.cells.value :as value]
            [propagators.infra.datastructures.event :as event]
            [propagators.infra.network :as net]
            [propagators.runtime.ddb.language :as ddb]
            [propagators.runtime.project :as project]
            [propagators.runtime.session.file-loader :as loader]
            [propagators.runtime.world :as world]))

(def ^:private baseline
  (delay
    (let [session (project/open-project {})]
      (try
        (loader/load-source! session "(load-lain \"lain:ddb\")")
        (assert (contains? (:session/extensions @session) :lain/ddb))
        @session
        (finally (project/close! session))))))

(defn- fresh [output]
  (atom (assoc-in @baseline [:runtime/options :console-writer]
                  #(swap! output conj (:value %)))))

(defn- submit [session text]
  (let [result (project/submit-source! session {:source text :client-id "test"})]
    (is (nil? (:error result)) (:error result))
    (is (empty? (:runtime/errors @session)))
    (:report (first (vals (:ddb/queries @session))))))

(defn- solve [text]
  (submit (fresh (atom [])) text))

(def question
  "(define result (c (b (a 5))))
   (<-> result 41)
   (define report (ddb:solve result))
   (|> report (slot 'value) console:out)
   (|> report (slot 'premises) console:out)")

(def alternatives
  "(define a ((hypo-net 'plus-one) [x] (+ x 1)))
   (define a ((hypo-net 'plus-ten) [x] (+ x 10)))
   (define b ((hypo-net 'double) [x] (* x 2)))
   (define b ((hypo-net 'triple) [x] (* x 3)))
   (define c ((hypo-net 'minus-one) [x] (- x 1)))
   (define c ((hypo-net 'minus-four) [x] (- x 4)))")

(deftest native-upstream-facts-precede-world-verification
  (let [outputs (atom [])
        s (fresh outputs)
        report (submit s (str question alternatives))
        result (world/observe (world/capture s) 'result)
        n (:program/net @s)]
    (is (= 'satisfied (:status report)))
    (is (= [3 3 0] ((juxt :tells :pruned :recoveries) report)))
    (is (= '[plus-ten triple minus-four] (:answer report)))
    (is (= #{41 '[[a plus-ten 1] [b triple 1] [c minus-four 1]]} (set @outputs)))
    (is (= 41 (:value result)))
    (is (= 3 (count (:evidence result))))
    (is (= #{1} (set (map :tms/epoch (:versions result)))))
    (is (some :frame-id (app/application-topologies n)))
    (doseq [label '[a b c]]
      (is (app/compiler-callable?
           (net/network-cell-strongest n (env/resolve-binding-id n (:program/env @s) label)))))))

(deftest a-late-family-can-complete-an-existing-query
  (let [out (atom []) s (fresh out)]
    (submit s (str/replace question "41" "42"))
    (is (= 'pending (:status (submit s alternatives))))
    (is (empty? @out))
    (let [r (submit s "(define c ((hypo-net 'minus-three) [x] (- x 3)))")]
      (is (= '[plus-ten triple minus-three] (:answer r)))
      (is (= 42 (:value r)))
      (is (some #{42} @out)))))

(deftest ordered-all-answers-are-live-and-do-not-retry-a-verified-leaf
  (let [out (atom []) s (fresh out)]
    (submit s "(define result (f 5)) (<-> result 15)
               (define report (ddb:solve-all result))
               (|> report (slot 'answers) console:out)")
    (submit s "(define f ((hypo-net 'one) [x] (+ x 1)))")
    (submit s "(define f ((hypo-net 'ten) [x] (+ x 10)))")
    (let [r (submit s "(define f ((hypo-net 'triple) [x] (* x 3)))")]
      (is (= 'completed (:status r)))
      (is (= '[[] [[ten]] [[ten] [triple]]] @out))
      (is (= 1 (:tells r)))
      (is (value/nothing? (:value (world/observe (world/capture s) 'f)))))))

(deftest enumerate-finite-arithmetic-with-the-same-operator
  (let [r (solve "(domain a (range 1 5)) (domain b (range 1 5)) (domain c (range 1 5))
                  (define goal (= (+ (* a a) (* b b)) (* c c)))
                  (ddb:solve-all goal)")]
    (is (= [[3 4 5] [4 3 5]] (:answers r)))
    (is (pos? (:pruned r)))))

(deftest choose-at-an-input-and-order-only-its-domain
  (let [r (solve "(domain x (list 1 2 3)) (domain y (list 1 2 3))
                  (choose x data:reverse) (choose y) (<-> (+ x y) 4)")]
    (is (= [3 1] (:answer r))))
  (is (= '[[ten two]] (:answers (solve "(ddb:open g f)
                  (define f ((hypo-net 'two) [x] (+ x 2)))
                  (define g ((hypo-net 'ten) [x] (+ x 10)))
                  (ddb:solve-all (= (f 0) 2))")))))

(deftest worlds-do-not-emit-tentative-effects
  (let [out (atom []) s (fresh out)
        r (submit s "(define f ((hypo-net 'one) [x] (+ (+ x 1) 0)))
                     (define f ((hypo-net 'two) [x] (+ (+ x 2) 0)))
                     (define trial (f 4))
                     (console:out trial)
                     (ddb:solve (= trial 6))")]
    (is (= '[two] (:answer r)))
    (is (= 1 (:recoveries r)))
    (is (= '[[f one]] (:literals (first (:nogoods r)))))
    (is (= 1 (count @out)))))

(deftest branch-limits-unknowns-and-closed-contradictions
  (let [r (solve "(domain x (list 1 2)) (ddb:solve (= x 1) 1)")]
    (is (= 'branch-limit (:status r)))
    (is (= [[1]] (:answers r))))
  (let [r (solve "(domain x (list 1 2)) (define goal (= x 3))
                  (ddb:solve goal) (ddb:close goal)")]
    (is (= 'unsatisfiable (:status r)))
    (is (empty? (:answers r))))
  (let [s (fresh (atom []))]
    (is (= 'pending (:status (submit s "(define f ((hypo-net 'late) [x] (+ x unknown)))
                                       (ddb:solve (= (f 2) 6))"))))
    (is (= '[late] (:answer (submit s "(define unknown 4)"))))))

(deftest one-hypothesis-can-be-passed-or-used-at-many-sites
  (let [r (solve "(define apply-to (network [op x] (op x)))
                  (define f ((hypo-net 'one) [x] (+ x 1)))
                  (define f ((hypo-net 'two) [x] (* x 2)))
                  (require (= (apply-to (ddb:choice f) 5) 10))
                  (require (= (f 8) 16))")]
    (is (= '[[two]] (:answers r)))))

(deftest a-conflict-can-skip-a-different-irrelevant-choice
  (let [r (solve "(domain x (list 1 2)) (domain spare (list 7 8)) (domain z (list 1 2))
                  (choose x) (<-> (+ x z) 4) (<-> (+ x x) 4)")]
    (is (= [2 7 2] (:answer r)))
    (is (some #(= '[[x 1]] (:literals %)) (:nogoods r)))))

(deftest structural-tags-follow-the-whole-definition-chain
  (let [r (solve "(domain x (list 1 2 3)) (define a x) (define b a) (define c b)
                  (define match (= (+ c 1) 3)) (define result match)
                  (ddb:solve-all result)")]
    (is (= [[2]] (:answers r)))))

(def clearance-query
  "(define travel ((hypo-net 'walk) [hops] (+ hops 1)))
   (define travel ((hypo-net 'rail) [hops] (+ hops 2)))
   (require clearance)
   (define fits (= (travel 4) 5))
   (ddb:close fits)
   (define report (ddb:solve-all fits))")

(deftest temporal-checks-use-the-active-reading-and-preserve-its-evidence
  (let [s (fresh (atom []))
        scalar #(solve (str "(define clearance " % ") " clearance-query))
        yes (scalar true)
        no (scalar false)
        settled (submit s (str "(load-lain \"lain:ttms\")
                                (define clearance (ttms:init true 1)) " clearance-query))
        denied (submit s "(ttms:send clearance 2 false)")
        restored (submit s "(ttms:send clearance 3 true)")
        conflict (submit s "(ttms:send clearance 3 false)")]
    (is (= '[[walk]] (:answers yes) (:answers settled) (:answers restored)))
    (is (= 'unsatisfiable (:status no) (:status denied)))
    (is (= [[false] [false]] (mapv :observed (:nogoods denied))))
    (is (= [[2] [2]] (mapv #(mapv :timestamp (:evidence %)) (:nogoods denied))))
    (is (= '[[[travel rail]]] (mapv :literals (:nogoods restored))))
    (is (= 'unsatisfiable (:status conflict)))
    (is (= '[contradiction contradiction] (mapv :reason (:nogoods conflict)))))
  (let [r (solve clearance-query)]
    (is (= 'pending (:status r)))
    (is (= '[[[travel rail]]] (mapv :literals (:nogoods r))))))

(defn- active-readings [s names]
  (let [w (world/capture s)]
    (mapv (fn [id]
            (let [v (:value (world/observe w id))]
              (cond (value/nothing? v) []
                    (event/event-projection? v) (mapv event/event-value (event/projection-facts v))
                    :else v)))
          names)))

(deftest live-winner-fields-retract-together-and-can-return
  (let [s (fresh (atom []))
        early '[answer1 premises1]
        late '[answer2 premises2]
        winner '[[[walk]] [[[travel walk 1]]]]
        none [[] []]
        initial (submit s (str "(load-lain \"lain:ttms\")
                                (define clearance (ttms:init false 1)) " clearance-query
                               "(define answer1 ((slot 'answer) report))
                                (define premises1 ((slot 'premises) report))"))
        {:keys [answer premises]} (:fields (first (vals (:ddb/queries @s))))
        report [answer premises]]
    (is (= 'unsatisfiable (:status initial)))
    (is (= none (active-readings s early)))
    (is (= '[[walk]] (:answers (submit s "(ttms:send clearance 2 true)"))))
    (is (= winner (active-readings s report) (active-readings s early)))
    (let [r (submit s "(ttms:send clearance 3 false)")]
      (is (= '[unsatisfiable []] ((juxt :status :answers) r)))
      (is (= none (active-readings s report) (active-readings s early))))
    (submit s "(define answer2 ((slot 'answer) report))
               (define premises2 ((slot 'premises) report))")
    (is (= none (active-readings s late)))
    (submit s "(ttms:send clearance 4 true)")
    (is (= winner (active-readings s report) (active-readings s early) (active-readings s late)))
    (doseq [id report]
      (let [events (event/facts (net/network-cell-content (:program/net @s) id))]
        (is (= [true false true] (mapv event/active? (sort-by event/timestamp events))))))))

(def nested-routes
  "(define route ((hypo-net 'relay) [n] (+ n 1)))
   (define route ((hypo-net 'tunnel) [n] (+ n 3)))
   (define motor ((hypo-net 'eco) [t] t))
   (define motor ((hypo-net 'boost) [t] (- t 2)))
   (define policy ((hypo-net 'direct) [n] (route n)))
   (define policy ((hypo-net 'assisted) [n] (motor (route n))))
   (define on-time (= (policy 4) 5))
   (define report (ddb:solve-all on-time))")

(deftest nested-search-reuses-only-supported-answers-and-direct-conflicts
  (let [s (fresh (atom []))
        retry "(define policy ((hypo-net 'retry) [n] (route (route n))))"
        before (submit s nested-routes)
        after (submit s retry)
        replay (solve (str nested-routes retry))
        proof-set #(set (map :literals (:nogoods %)))]
    (is (= '[[relay eco direct] [relay eco assisted] [relay boost direct] [tunnel boost assisted]]
           (:answers before) (:answers after) (:answers replay)))
    (is (= (proof-set after) (proof-set replay)))
    (is (= [13 8 15] (mapv :tells [before after replay])))
    (is (= [3 2 5] (mapv :recoveries [before after replay])))
    (is (= '[[tunnel boost assisted]]
           (:answers (submit s "(require (= (route 4) 7))"))))))

(deftest additions-to-opaque-or-changing-questions-need-fresh-worlds
  (let [s (fresh (atom []))
        original "(define route ((hypo-net 'walk) [n] (+ n lag)))
                  (define policy ((hypo-net 'direct) [n] (route n)))
                  (define report (ddb:solve-all (= (policy 4) 5)))"
        retry "(define policy ((hypo-net 'retry) [n] (route (route n))))"]
    (is (= 'pending (:status (submit s original))))
    (is (= '[[walk direct]] (:answers (submit s "(define lag 1)"))))
    (is (= 3 (:tells (submit s retry))))
    (is (empty? (:answers (submit s "(define lag 3)"))))))

(deftest recompiling-a-label-at-the-same-address-invalidates-old-proofs-and-answers
  (let [compile-query (fn [walk bus extra]
                        (let [s (fresh (atom []))]
                          (submit s (str "(define route ((hypo-net 'walk) [n] (+ n " walk ")))
                                          (define route ((hypo-net 'bus) [n] (+ n " bus ")))
                                          (define policy ((hypo-net 'direct) [n] (route n)))
                                          (ddb:solve-all (= (policy 4) 5))" extra))
                          (first (vals (:ddb/queries @s)))))
        original (compile-query 1 2 "")
        changed (compile-query 9 1 "(define policy ((hypo-net 'retry) [n] (route (route n))))")]
    (is (= (get-in original [:query :goal]) (get-in changed [:query :goal])))
    (is (= '[[walk direct]] (get-in original [:report :answers])))
    (is (= '[[route bus] [policy direct]] (get-in original [:report :nogoods 0 :literals])))
    (is (= '[[bus direct]] (get-in changed [:report :answers])))
    (is (not (#'ddb/reusable? original (:query changed))))))

(deftest returned-networks-keep-their-hypothesis-through-a-pipe
  (let [r (solve "(define route (network [t] (+ t 1)))
                  (define policy ((hypo-net 'once) [path] (network [t] (path t))))
                  (define policy ((hypo-net 'twice) [path] (network [t] (path (path t)))))
                  (define service (policy route))
                  (require (= (service 2) 4))
                  (ddb:solve-all (= (|> 2 service) 4))")]
    (is (= 'completed (:status r)))
    (is (= '[[twice]] (:answers r)))
    (is (= '[[[policy once]]] (mapv :literals (:nogoods r))))))

(deftest a-returned-field-can-itself-be-a-chosen-network
  (let [r (solve "(define route ((hypo-net 'relay) [x] (+ x 1)))
                  (define route ((hypo-net 'tunnel) [x] (+ x 3)))
                  (define policy
                    ((hypo-net 'once) [path]
                      (struct
                        'budget 2
                        'service (network [x] (path x)))))
                  (define policy
                    ((hypo-net 'twice) [path]
                      (struct
                        'budget 3
                        'service (network [x] (path (path x))))))
                  (define delivery (policy (ddb:choice route)))
                  (define transport ((slot 'service) delivery))
                  (require (= ((slot 'budget) delivery) 3))
                  (ddb:solve-all (= (|> 2 transport) 4))")]
    (is (= 'completed (:status r)))
    (is (= '[[relay twice]] (:answers r)))
    (is (= '#{[[policy once]] [[route tunnel] [policy twice]]}
           (set (map :literals (:nogoods r)))))))

(deftest a-versioned-predicate-returned-by-a-hypothesis-stays-live
  (let [s (fresh (atom []))
        r (submit s "(load-lain \"lain:ttms\")
                     (define flag (ttms:init true 1))
                     (define gate ((hypo-net 'direct) [b] b))
                     (define gate ((hypo-net 'inverse) [b] (= b false)))
                     (define ready (gate flag))
                     (ddb:close ready)
                     (ddb:solve-all ready)")
        reports [r (submit s "(ttms:send flag 2 false)") (submit s "(ttms:send flag 3 true)")]]
    (is (= '[[[direct]] [[inverse]] [[direct]]] (mapv :answers reports)))
    (is (= '[[[gate inverse]] [[gate direct]] [[gate inverse]]]
           (mapv #(get-in % [:nogoods 0 :literals]) reports)))
    (is (= [1 2 3] (mapv #(-> % :nogoods first :evidence first :timestamp) reports)))))

(deftest a-conflict-behind-a-captured-input-rejects-only-the-dependent-choice
  (let [s (fresh (atom []))
        waiting (submit s "(define estimate ((hypo-net 'fixed) [n] 7))
                           (define estimate ((hypo-net 'sensor) [n] (+ n lag)))
                           (ddb:solve-all (= (estimate 5) 7))")
        ready (submit s "(define lag 2)")
        conflict (submit s "(define lag 3)")]
    (is (= '[pending [[fixed]] []] ((juxt :status :answers :nogoods) waiting)))
    (is (= '[[fixed] [sensor]] (:answers ready)))
    (is (= '[completed [[fixed]]] ((juxt :status :answers) conflict)))
    (is (= '[[estimate sensor]] (get-in conflict [:nogoods 0 :literals])))
    (is (= 'contradiction (get-in conflict [:nogoods 0 :reason])))))

(deftest a-clocked-arm-keeps-every-choice-needed-to-reject-an-answer
  (let [s (fresh (atom []))
        source "(load-lain \"lain:ttms\")
                (define g (ttms:init true 1))
                (define a ((hypo-net 'one) [x] (+ x 1)))
                (define a ((hypo-net 'two) [x] (+ x 2)))
                (define b ((hypo-net 'ten) [x] (+ x 10)))
                (define b ((hypo-net 'twenty) [x] (+ x 20)))
                (ddb:open b a)
                (define subtotal (if g (a 0) 42))
                (define fits (= (+ subtotal (b 0)) 12))
                (ddb:close fits)
                (ddb:solve-all fits)"
        initial (submit s source)
        inactive (submit s "(ttms:send g 2 false)")
        restored (submit s "(ttms:send g 3 true)")
        exclusions #(set (map :literals (:nogoods %)))]
    ;; Rejecting 'ten alone after 'one fails would hide [ten two].
    (doseq [[r t] [[initial 1] [restored 3]]]
      (is (= 'completed (:status r)))
      (is (= '[[ten two]] (:answers r)))
      (is (= '#{[[b ten] [a one]] [[b twenty] [a one]] [[b twenty] [a two]]}
             (exclusions r)))
      (is (= #{t} (set (map :timestamp (mapcat :evidence (:nogoods r)))))))
    (is (= 'unsatisfiable (:status inactive)))
    (is (empty? (:answers inactive)))
    (is (= '#{[[b ten]] [[b twenty]]} (exclusions inactive)))))
