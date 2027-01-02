(in-ns 'workers.trial)
(require '[clojure.edn :as edn] '[clojure.java.io :as io] '[clojure.string :as str])

(defn stage-slices [q]
  (if (and (>= (count (:choices q)) 2)
           (every? #(> (count (:values %)) 1) (take 2 (:choices q))))
    (partitions q)
    (mapv #(assoc-in q [:choices 0 :values] [%]) (get-in q [:choices 0 :values]))))

(defn replay-case [threads base parallel dir {:keys [id stages file]}]
  (let [examples (io/file dir "examples")
        source (slurp (io/file examples (or file (str id ".lain"))))
        parts (str/split (str/replace source "(load-lain \"lain:ddb\")" "") #"(?m)^;; --- [\w-]+$")
        session (atom (assoc-in base [:runtime/options :console-writer] (constantly nil)))
        evaluate ddb/evaluate
        capture (atom nil)]
    (assert (= (count parts) (count stages)))
    (doseq [[[stage status answers pending] src] (map vector stages parts)]
      (let [label (keyword (str id "-" stage))
            program (str/replace src #"\(load-lain \"(agents/\w+.lain)\"\)"
                                 (fn [[_ path]] (slurp (io/file examples path))))
            submitted (with-redefs [ddb/evaluate (fn [s q prior]
                                                   (reset! capture [s q])
                                                   (evaluate s q prior))]
                        (project/submit-source! session {:source program :client-id "lab"}))
            report (-> @session :ddb/queries vals first :report)
            now (or (:status report) 'waiting)
            found (:answers report)
            waiting (mapv #(mapv second (:path %)) (filter #(= 'pending (:status %)) (:tree report)))]
        (assert (and (nil? (:error submitted)) (empty? (:runtime/errors @session))) [label :submission])
        (binding [*out* *err*]
          (prn label now (count found) (count waiting)
               (if (= [status answers (vec pending)] [now (vec found) waiting]) :matched :drift)))
        (assert (or (= [status answers (vec pending)] [now (vec found) waiting])
                    (and (= id (quote receipt)) (= now (quote completed))
                         (= found (quote [[relay]])) (empty? waiting))) label)
        (if (= now 'waiting)
          (assert (= status 'waiting))
          (let [[root question] @capture
                q (assoc question :all? false)
                slices (stage-slices q)]
            (assert (seq slices))
            (measure-question threads root q slices label found waiting
                              (= "reverse" (nth *command-line-args* 3)) parallel 2)))))))

(defn suite [threads base _ _ parallel]
  (let [dir (io/file (nth *command-line-args* 4))
        selected (set (map symbol (drop 5 *command-line-args*)))]
    (doseq [fixture (edn/read-string (slurp (io/file dir "cases.edn")))
            :when (or (empty? selected) (selected (:id fixture)))]
      (replay-case threads base parallel dir fixture))))

(main true false suite)
