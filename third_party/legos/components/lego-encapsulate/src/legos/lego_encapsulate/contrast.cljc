(ns legos.lego-encapsulate.contrast
  "El contraste de una reflexion con su evidencia (PLAN 23). Funciones puras:
   la abstraccion que el AGENTE declara (que es esencial, que varia, como
   se conectan los pasos) se compara con lo que realmente paso en los records
   que cito. Esto no deriva nada: no infiere pasos ni bindings de los records;
   solo dice donde lo afirmado choca con lo ocurrido.

   Formas (todas con claves string; `norm` convierte lo que llegue):

     steps       [{\"step\" s \"piece\" p \"why\" w \"inputs\" {port literal}
                   \"bindings\" {port {\"input\" param} | {\"step\" s2 \"port\" p2}}}]
     parameters  [{\"name\" n \"type\" t \"why\" w}]   (n aparece como {\"input\" n} de algun paso)
     invariants  [{\"what\" w \"why\" y \"at\" {\"step\" s \"input\" port | \"output\" port}
                   \"same_as\" {\"step\" s2 \"input\" port | \"output\" port}}]   (same_as opcional:
                   lo invariante es una RELACION entre dos lugares, no un valor fijo)
     result      {out-name {\"step\" s \"port\" p} | {\"input\" param}}

   Una corrida de evidencia son los eventos `tool` de un record, en orden."
  (:require [clojure.string :as str]))

(defn norm
  "`x` with every map key a string (keywords by name) and keyword values as strings, recursively."
  [x]
  (cond (map? x) (into {} (map (fn [[k v]] [(if (keyword? k) (name k) (str k)) (norm v)])) x)
        (sequential? x) (mapv norm x)
        (keyword? x) (name x)
        :else x))

(defn run-of
  "The run of a record: its `tool` events in order, `{:idx :target :inputs :outputs}` (string keys)."
  [record]
  (vec (map-indexed
        (fn [i {:keys [data]}]
          {:idx i :target (str (:target data)) :inputs (norm (:inputs data)) :outputs (norm (:outputs data))})
        (filter #(= "tool" (:kind %)) (:events record)))))

(defn- show [v]
  (let [s (pr-str v)] (if (> (count s) 90) (str (subs s 0 87) "...") s)))

(defn align
  "Finds, for each step in order, the event of `run` that plays it: the first
   event after the previous one on the same piece whose inputs carry the
   step's literal inputs. Returns `{:matched {step-id event} :findings [...]}`;
   stops at the first step that has no event."
  [steps run rid]
  (loop [[st & more] steps prev -1 matched {} findings []]
    (if-not st
      {:matched matched :findings findings}
      (let [sid (get st "step") piece (get st "piece") lits (get st "inputs")
            cands (filter #(and (> (:idx %) prev) (= piece (:target %))) run)
            hit (first (filter (fn [ev] (every? (fn [[k v]] (= v (get-in ev [:inputs k]))) lits)) cands))]
        (cond
          hit (recur more (:idx hit) (assoc matched sid hit) findings)
          (seq cands)
          (let [ev (first cands)
                bad (first (remove (fn [[k v]] (= v (get-in ev [:inputs k]))) lits))]
            (recur more (:idx ev) (assoc matched sid ev)
                   (conj findings {:kind :literal-varied :record rid :step sid
                                   :claim (str "step '" sid "' fixes input '" (key bad) "' to " (show (val bad)))
                                   :evidence (str "in record " rid " it ran with " (show (get-in ev [:inputs (key bad)]))
                                                  "; if it varies it is a parameter, not a literal")})))
          :else
          {:matched matched
           :findings (conj findings {:kind :step-not-in-evidence :record rid :step sid
                                     :claim (str "step '" sid "' runs " piece)
                                     :evidence (str "record " rid " has no " piece " act after the previous step")})})))))

(defn- sites
  "Where parameter `pname` is bound: `[[step-id port] ...]` in step order."
  [steps pname]
  (vec (for [st steps [port src] (get st "bindings") :when (= pname (get src "input"))]
         [(get st "step") port])))

(defn param-value
  "The value of parameter `pname` in the aligned record `matched`: what its first binding site received."
  [steps matched pname]
  (when-let [[s port] (first (sites steps pname))]
    (get-in matched [s :inputs port])))

(defn result-values
  "The outputs the composition would have produced in the aligned record `matched`."
  [steps result matched]
  (into {} (for [[oname src] result]
             [oname (if (contains? src "input")
                      (param-value steps matched (get src "input"))
                      (get-in matched [(get src "step") :outputs (get src "port")]))])))

(defn contrast
  "Contrasts `abstraction` (see ns doc) with `runs`, a seq of `{:record id :run [events]}`.
   Returns `{:findings [...] :checks n :cases [{:inputs :expect :source}]}`; every
   finding is `{:kind :claim :evidence :record?}` and the reflection is
   contradicted when there is any."
  [abstraction runs]
  (let [steps (get abstraction "steps")
        params (get abstraction "parameters")
        invs (get abstraction "invariants")
        result (get abstraction "result")
        aligned (for [{:keys [record run]} runs] (assoc (align steps run record) :record record))
        step-ids (map (fn [st] (get st "step")) steps)
        full (filter (fn [a] (every? (:matched a) step-ids)) aligned)
        checks (atom 0)
        chk (fn [] (swap! checks inc))
        f1 (vec (mapcat :findings aligned))
        ;; bindings between steps are supported by what each record shows
        f2 (vec (for [{:keys [matched record]} full
                      st steps [port src] (get st "bindings") :when (contains? src "step")
                      :let [_ (chk)
                            want (get-in matched [(get src "step") :outputs (get src "port")])
                            got (get-in matched [(get st "step") :inputs port])]
                      :when (not= want got)]
                  {:kind :binding-unsupported :record record
                   :claim (str "step '" (get st "step") "' input '" port "' comes from step '" (get src "step")
                               "' output '" (get src "port") "'")
                   :evidence (str "in record " record " that output was " (show want) " but the input was " (show got))}))
        ;; parameters: used by some step, bound consistently, and varying across the evidence
        f3 (vec (concat
                 (for [{pname "name"} params :when (empty? (sites steps pname))
                       :let [_ (chk)]]
                   {:kind :parameter-unused
                    :claim (str "parameter '" pname "' varies between runs")
                    :evidence (str "no step binds {\"input\" \"" pname "\"}: it is not an input of any step")})
                 (for [{pname "name"} params
                       {:keys [matched record]} full
                       :let [ss (sites steps pname) _ (chk)
                             vs (map (fn [[s port]] (get-in matched [s :inputs port])) ss)]
                       :when (and (> (count ss) 1) (apply not= vs))]
                   {:kind :parameter-inconsistent :record record
                    :claim (str "parameter '" pname "' feeds " (str/join ", " (map #(str (first %) "." (second %)) ss)))
                    :evidence (str "in record " record " those inputs held different values: " (str/join " / " (map show vs)))})
                 (for [{pname "name"} params
                       :when (and (seq (sites steps pname)) (> (count full) 1)
                                  (apply = (map #(param-value steps (:matched %) pname) full)))
                       :let [_ (chk)]]
                   {:kind :parameter-constant
                    :claim (str "parameter '" pname "' varies between runs")
                    :evidence (str "it held " (show (param-value steps (:matched (first full)) pname))
                                   " in all " (count full) " records: with this evidence it is an invariant; cite a record where it differs")})))
        ;; invariants: either the place the agent points at holds one value in all the
        ;; evidence, or (same_as) it holds, in every record, the value of another place
        place (fn [matched loc]
                (let [kind (if (contains? loc "input") :inputs :outputs)]
                  (get-in matched [(get loc "step") kind (or (get loc "input") (get loc "output"))])))
        label (fn [loc] (str (get loc "step") "." (or (get loc "input") (get loc "output"))))
        f4 (vec (concat
                 (for [{:strs [what at same_as]} invs :when (map? same_as)
                       {:keys [matched record]} aligned
                       :let [_ (chk) a (place matched at) b (place matched same_as)]
                       :when (not= a b)]
                   {:kind :invariant-broken :record record
                    :claim (str "invariant '" what "': " (label at) " is always the same as " (label same_as))
                    :evidence (str "in record " record " " (label at) " was " (show a) " and " (label same_as) " was " (show b))})
                 (for [{:strs [what at same_as]} invs :when (not (map? same_as))
                       :let [_ (chk)
                             vals (vec (for [{:keys [matched record]} aligned] [record (place matched at)]))]
                       :when (> (count (distinct (map second vals))) 1)]
                   {:kind :invariant-varied
                    :claim (str "invariant '" what "' at " (label at) " does not change")
                    :evidence (str "it changed: " (str/join "; " (map (fn [[r v]] (str "record " r " had " (show v))) vals))
                                   " (if what does not change is a relation between two places, say so with"
                                   " same_as {step, input|output}: it is checked record by record)")})))
        cases (vec (for [{:keys [matched record]} full]
                     {:source record
                      :inputs (into {} (for [{pname "name"} params] [pname (param-value steps matched pname)]))
                      :expect (result-values steps result matched)}))]
    {:findings (vec (concat f1 f2 f3 f4)) :checks @checks :cases cases}))

(defn explain
  "The text of the rejection: each finding as a line, claim against evidence."
  [findings]
  (str "the reflection is contradicted by its own evidence ("
       (count findings) " finding" (when (> (count findings) 1) "s") "):\n"
       (str/join "\n" (for [{:keys [kind claim evidence]} findings]
                        (str " - [" (name kind) "] you said: " claim ". But " evidence ".")))
       "\nRevise the abstraction (what is essential, what varies) and call again; a rejected reflection is information, not a failure."))

(defn expectation-gaps
  "How `actual` (port -> value) misses `expect` (port -> literal | {\"contains\" s}): `[{:port :expected :got}]`, empty when it matches."
  [expect actual]
  (vec (for [[port want] expect
             :let [got (get actual port)
                   ok? (if (and (map? want) (contains? want "contains"))
                         (str/includes? (str got) (str (get want "contains")))
                         (= want got))]
             :when (not ok?)]
         {:port port :expected want :got got})))
