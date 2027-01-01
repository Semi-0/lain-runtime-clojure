(ns propagators.runtime.semantic-application-test
  (:require [clojure.test :refer [deftest is]]
            [propagators.compiler.cps-core :as compiler]
            [propagators.runtime.inspection.semantic-graph :as semantic]
            [propagators.infra.network-builder :as nb]))

(deftest returned-member-boundaries-are-inspectable-without-mutation
  (let [compiled (compiler/compile-source
                  "(let-cell [a b] ((network (a b) (-> 2 a) (-> 3 b) (list a b)) a b) b)")
        network (nb/run-propagators (:net compiled) (:props compiled))
        graph (semantic/compiled-semantic-graph compiled network)
        edges (set (semantic/edge-labels graph))]
    (is (contains? edges ["call network [a b]" "a"]))
    (is (contains? edges ["call network [a b]" "b"]))
    (is (not-any? #{"slot a" "slot b"} (vals (:nodes graph))))
    (is (= graph (semantic/compiled-semantic-graph compiled network)))))

(deftest scalar-return-keeps-its-primary-output
  (let [compiled (compiler/compile-source
                  "(let [] (define inc (network (x) (+ x 1))) (inc 4))")
        network (nb/run-propagators (:net compiled) (:props compiled))
        graph (semantic/compiled-application-semantic-graph compiled network)
        edges (set (semantic/edge-labels graph))]
    (is (contains? edges ["4" "call inc"]))
    (is (contains? edges ["call inc" "result"]))
    (is (= graph (semantic/compiled-application-semantic-graph compiled network)))))

(deftest preview-preserves-the-original-print-prefix
  (doseq [x [[1 2 3 4 5] {:a {:b {:c [1 2 3]}}} '(x "escaped\n" λ)
             (vec (range 300)) (apply str (repeat 198 "a"))
             (apply str (repeat 199 "a"))]]
    (let [s (pr-str x)]
      (is (= (if (> (count s) 200) (str (subs s 0 200) "...") s)
             (semantic/display-cell-value x)))))
  (is (= "a/b" (semantic/display-cell-value :a/b))))

(deftest preview-does-not-walk-an-unseen-tail
  (let [tail (lazy-seq (throw (ex-info "unseen" {})))
        ;; Clojure print-sequential reads one element ahead before printing.
        xs (cons (apply str (repeat 230 "x")) (cons :lookahead tail))]
    (is (= 203 (count (semantic/display-cell-value xs))))
    (is (not (realized? tail)))))

(deftest preview-respects-caller-limits-and-propagates-print-errors
  (binding [*print-level* 2 *print-length* 3]
    (let [x [1 [2 [3]] 4 5]]
      (is (= (pr-str x) (semantic/display-cell-value x)))))
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"broken printer"
        (semantic/display-cell-value
         (lazy-seq (throw (ex-info "broken printer" {})))))))
