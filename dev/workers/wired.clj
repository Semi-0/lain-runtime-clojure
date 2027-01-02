(in-ns 'workers.trial)
(require '[propagators.infra.cells.merge :as cm]
         '[propagators.runtime.situation :as sit]
         '[propagators.runtime.world :as world]
         '[propagators.runtime.session.continuation :as continuation]
         '[propagators.compiler.model.env :as env]
         '[propagators.runtime.ddb.relations :as relations]
         '[workers.generic :as generic]
         '[clojure.edn :as edn] '[clojure.java.io :as io] '[clojure.string :as str])
(load-file "dev/workers/hard.clj")

(def ^:dynamic *first-only* false)

(defn policy [n callable]
  (let [plan (#'continuation/application n callable 1)]
    (fn [live]
      (let [ordered (#'continuation/invoke plan [live])]
        (assert (and (vector? ordered) (= (frequencies live) (frequencies ordered)))
                [live ordered])
        (first ordered)))))

(def ^:dynamic *parallel-dispatch* nil)
(def ^:dynamic *compile-policy* policy)

(defn local-search [root question policies]
  (let [n (:program/net root)
        env (:program/env root)
        choices (:choices question)
        ports (generic/infer n env choices (:relation question))
        mode {:order policies :first? *first-only*}
        [wired groups [log]] (install-path (sit/initial (world/speculative root))
                                          mode ports [net/empty-net [] []] question)
        result (runner/run-network (mapv first groups) wired)
        _ (when-let [e (:error result)] (throw e))
        settled (runner/completed-network result)
        {:keys [history tells jumps status]} (net/network-cell-content settled log)
        rows (fn [s] (mapv second (filter #(= s (first %)) history)))
        answers (rows :satisfied)
        pending (rows :pending)]
    (assert (or (#{:unsatisfiable :pending :done} status) (and *first-only* (= :satisfied status))) status)
    {:answers answers :pending pending :tells tells :jumps jumps
     :status (cond (and *first-only* (seq answers)) 'satisfied
                   (seq pending) 'pending (seq answers) 'completed
                   (:closed? question) 'unsatisfiable :else 'pending)}))

(defn no-solver [& _] (throw (ex-info "Called the centralized solver" {})))

(defn wired [root strategy]
  (let [original @#'facts/choices
        unranked (fn [n names calls order]
                   (let [explicit (into {} (for [{:keys [op args]} calls :when (= 'choose op)]
                                              [(first args) (second args)]))]
                     (mapv #(assoc % :policy (explicit (:target %)))
                           (original n names (mapv #(if (= 'choose (:op %))
                                                      (update % :args subvec 0 1) %) calls) order))))]
    (with-redefs-fn {#'ddb/evaluate no-solver #'ddb/upstream no-solver
                     #'relations/describe generic/describe #'facts/choices unranked}
      (fn []
        (when-let [q (first (facts/questions root))]
          (let [n (:program/net root)
                target (when strategy (env/resolve-binding-id n (:program/env root) strategy))
                by-cell (into {} (for [{:keys [policy cell]} (:choices q)] [cell (or policy target)]))
                plans (into {} (for [id (distinct (vals by-cell))]
                                 [id (*compile-policy* n (facts/base n id))]))]
            (generic/handlers #((or *parallel-dispatch* local-search) root q (comp plans by-cell)))))))))

(defn submit [s src]
  (let [r (with-redefs [ddb/handle-settle (fn [_ state _] {:state state})
                        ddb/evaluate no-solver]
            (project/submit-source! s {:source src :client-id "wired"}))]
    (assert (and (nil? (:error r)) (empty? (:runtime/errors @s))) [(:error r) (:runtime/errors @s)])
    @s))

(def orders (slurp "dev/workers/orders.lain"))
(defn demo []
  (let [s (project/open-project {})
        custom (System/getenv "SCRIPT")
        source (slurp (or custom "dev/workers/wired.lain"))]
    (try
      (let [root (submit s (str/replace source "(load-lain \"orders.lain\")" orders))
            result (hard-handlers #(wired root nil))]
        (when-not custom
          (assert (= [[4 1] [3 2] [1 4] [2 3]] (:answers result))))
        (binding [*out* *err*] (prn :example result)))
      (finally (project/close! s)))))

(defn baseline [root]
  (when-let [q (first (facts/questions root))]
    (let [report (:report (ddb/evaluate root (assoc q :all? (not *first-only*)) nil))]
      (assoc report :pending (mapv #(mapv second (:path %))
                                   (filter #(= 'pending (:status %)) (:tree report)))))))

(defn verify [label mode expected result]
  (let [[status answers pending] expected
        outcome [(or (:status result) 'waiting) (frequencies (:answers result))
                 (frequencies (:pending result))]]
    (if (and *first-only* (seq answers))
      (assert (and (= 'satisfied (:status result)) (= 1 (count (:answers result)))
                   (contains? (set answers) (first (:answers result)))
                   (every? (set pending) (:pending result))) [label mode expected outcome])
      (assert (= [status (frequencies answers) (frequencies pending)] outcome)
              [label mode expected outcome]))))

(defn compare-case [root label expected]
  (let [before (vec (app/application-topologies (:program/net root)))
        ids (long-array [(.getId (Thread/currentThread))])
        modes '[ddb declared newest narrow-first]
        reverse? (= "reverse" (nth *command-line-args* 3))]
    (doseq [i (range (if (= 'waiting (first expected)) 1 4))
            first? [true false]
            mode (if (= reverse? (odd? i)) modes (reverse modes))]
      (binding [*first-only* first?]
       (let [run (fn []
                  (let [start (counters ids)
                        out (if (= 'ddb mode) (baseline root) (wired root mode))
                        [cpu bytes ns] (mapv - (counters ids) start)]
                    (verify label mode expected out)
                    (when (pos? i)
                      (println (if first? "first" "all") (name label) mode i ns cpu bytes (:tells out)
                               (count (:answers out)) (count (:pending out)))
                      (flush))))]
        (if (= mode 'ddb) (run) (hard-handlers run)))))
    (assert (= before (vec (app/application-topologies (:program/net root)))))
    (binding [*out* *err*] (prn label (first expected)))))

(defn staged [base dir {:keys [id stages file]}]
  (let [s (atom base)
        examples (io/file dir "examples")
        src (slurp (io/file examples (or file (str id ".lain"))))
        parts (str/split (str/replace src "(load-lain \"lain:ddb\")" "") #"(?m)^;; --- [\w-]+$")]
    (assert (= (count parts) (count stages)))
    (doseq [[[stage & expected] part] (map vector stages parts)]
      (let [program (str/replace part #"\(load-lain \"(agents/\w+.lain)\"\)"
                                 (fn [[_ path]] (slurp (io/file examples path))))
            root (submit s program)]
        ;; Current compound projections resolve this historical pending case.
        (compare-case root (keyword (str id "-" stage))
                      (if (= id 'receipt) '[completed [[relay]]] expected))))))

(def additional
  [[:sum "(domain a (range 1 4)) (domain b (range 1 4))
          (define goal (= (+ a b) 7))" [[3 4] [4 3]]]
   [:one-definition "(define goal (= (+ (f 2) (f 3)) 8))
                     (define f ((hypo-net 'inc1) [x] (+ x 1)))
                     (define f ((hypo-net 'twice) [x] (* x 2)))" []]
   [:ordered "(domain a (range 1 4)) (domain b (range 1 4))
              (require (< a b)) (define goal (= (+ a b) 7))" [[3 4]]]
   [:odd-cycle "(domain a (range 1 2)) (domain b (range 1 2)) (domain c (range 1 2))
                (require (= (+ a b) 3)) (require (= (+ b c) 3))
                (define goal (= (+ c a) 3))" []]])

(defn run-suite []
  (demo)
  (let [session (project/open-project {:console-writer (constantly nil)})
        dir (io/file (nth *command-line-args* 4))]
    (try
      (let [base (submit session (str "(load-lain \"lain:ddb\")\n" orders))]
        (doseq [[label src expected] (into (conj fixtures partial-fixture) additional)]
          (compare-case (submit (atom base) (str src " (ddb:solve-all goal) (ddb:close goal)"))
                        label [(if (seq expected) 'completed 'unsatisfiable) expected]))
        (let [s (atom base)]
          (doseq [[label src _ expected] workers.domain-trial/revisions]
            (compare-case (submit s (str/replace src "(load-lain \"lain:ddb\")" ""))
                          (keyword (str "ttms-" (name label)))
                          [(if (seq expected) 'completed 'unsatisfiable) expected])))
        (doseq [item (edn/read-string (slurp (io/file dir "cases.edn")))]
          (staged base dir item)))
      (finally (project/close! session) (shutdown-agents)))))

(case (System/getenv "WIRED")
  "parallel" (load-file "dev/workers/parallel.clj")
  "demo" (do (demo) (shutdown-agents))
  "extra" (load-file "dev/workers/wired_extra.clj")
  (run-suite))
