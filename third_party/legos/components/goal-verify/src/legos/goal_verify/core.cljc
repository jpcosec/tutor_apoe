(ns legos.goal-verify.core
  "El lego `goal.verify`: la mitad independiente de la verificacion. Evalua
   cada criterio del objetivo contra el candidato propuesto, mas los recibos
   de herramientas requeridas u ordenadas ya observados en los eventos.
   `ctx :query-fn` resuelve terminos de referencia; sin el, se consulta el
   grafo vivo de `ctx :world`."
  (:require [legos.world.interface :as world]))

(defn- get-path
  "Value at `path` (sequence of keys/indexes) inside `v`, nil when absent."
  [v path]
  (reduce (fn [acc k]
            (cond (map? acc) (get acc k)
                  (sequential? acc) (when (integer? k) (nth acc k nil))
                  :else nil))
          v
          path))

(defn- check-criterion
  "Evaluates one goal criterion against `candidate`. `query-fn` resolves a
   reference term to a boolean (known in the world). Returns a report map."
  [query-fn read-refs candidate {:keys [name path operator expected]}]
  (let [got (get-path candidate path)
        passed (case operator
                 :equals (= got expected)
                 :exists (some? got)
                 :nonempty (boolean (seq got))
                 :knowledge_exists (boolean (query-fn (str (or got expected))))
                 :cited_and_read (let [cited (map str (or (:cited candidate) (get candidate "cited")))]
                                   (and (seq cited)
                                        (every? read-refs cited)
                                        (every? (fn [ref] (boolean (query-fn ref))) cited)))
                 false)]
    {:name name :operator operator :passed (boolean passed) :got got}))

(defn verify-goal
  "The independent half of `goal.verify`: evaluates every criterion of
   `goal` (plus `required_tools`/`ordered_tools` receipts already observed
   in `events`) against the proposed `candidate`. Returns
   `{:reports [...] :passed bool}`. `query-fn` resolves reference terms;
   `read-refs` is the set of targets actually read this turn."
  [query-fn read-refs events candidate goal]
  (let [reports (mapv (fn [c] (check-criterion query-fn read-refs candidate c))
                      (:criteria goal))
        receipts (filter #(= "tool" (:kind %)) events)
        receipt-targets (map #(get-in % [:data :target]) receipts)
        required (vec (:required-tools goal))
        missing (remove (set receipt-targets) required)
        ordered-ok (let [wanted (vec (:ordered-tools goal))
                         seen (vec (filter (set wanted) receipt-targets))]
                     (= wanted (vec (distinct seen))))
        extra (cond-> []
                (seq missing) (conj {:name "required_tools" :passed false
                                      :missing (vec missing)})
                (and (seq (:ordered-tools goal)) (not ordered-ok))
                (conj {:name "ordered_tools" :passed false :seen (vec receipt-targets)}))
        reports (into reports extra)]
    {:reports reports
     :passed (boolean (every? :passed reports))}))

(defn execute
  "Verifies `candidate` against `goal`: `{:reports [...] :passed bool}`."
  [ctx {:keys [candidate goal read-refs events]}]
  (let [query-fn (or (:query-fn ctx)
                     (fn [term] (boolean (seq (world/about (:world ctx) term)))))]
    (verify-goal query-fn (set read-refs) events candidate goal)))
