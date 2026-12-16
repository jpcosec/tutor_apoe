(ns legos.compose.core
  "Composicion de piezas: el runner generico y su validacion al declarar.

   Una composicion es una pieza nueva armada con piezas existentes:

     {:inputs  [{:name \"path\" :type \"string\"}]
      :outputs [{:name \"n\" :type \"int\"}]
      :steps   [{:step \"a\" :piece \"piece.fs-read\"
                 :inputs {\"limit\" 10}                      ; literales
                 :bindings {\"path\" {:input \"path\"}}}       ; de un input de la tool
                {:step \"b\" :piece \"piece.x\"
                 :bindings {\"text\" {:step \"a\" :port \"content\"}}}]
      :result  {\"n\" {:step \"b\" :port \"count\"}}}

   `validate-composition` aplica el `Output<A> -> Input<A>` de la spec antes
   de ejecutar: cada binding conecta un puerto de salida existente con uno
   de entrada existente de tipo compatible (estructural, sin comodin implicito:
   ver `type-problem`). Una composicion puede usar otra como paso (fractal); los ciclos
   se rechazan.")

(defn- fail! [type msg data]
  (throw (ex-info msg (assoc data :type type))))

(defn resolve-bindings
  "Merges literal `inputs` with `bindings` (`{port {:step s :port p}}`)
   resolved against `outputs-by-step`. Unresolvable bindings yield nil."
  [inputs bindings outputs-by-step]
  (into (vec inputs)
        (for [[in-port {:keys [step port]}] bindings]
          [in-port (get-in outputs-by-step [step port])])))

;; --- tipos (PLAN 24) --------------------------------------------------------
;; A type is a primitive name ("string" "number" "boolean" "array" "any") or the
;; structure `legos.lego` resolves from the graph: `{:kind "list" :name :items T}`,
;; `{:kind "record" :name :fields [{:name :type :required}]}`, `{:kind "ref" :name}`.

(defn type-label
  "A short, printable name of type `t`: the primitive or the declared name."
  [t]
  (cond (string? t) t
        (map? t) (or (:name t) (:kind t))
        :else (str t)))

(defn type-shape
  "The structure of `t` as plain data a model can read: a primitive name, `[items]` for a list,
   `{field type}` for a record (a trailing `?` on the field name marks it optional)."
  [t]
  (cond
    (string? t) t
    (= "list" (:kind t)) [(type-shape (:items t))]
    (= "record" (:kind t))
    (into (sorted-map)
          (for [{:keys [name type required]} (:fields t)]
            [(if required name (str name "?")) (type-shape type)]))
    (= "ref" (:kind t)) {:ref (:name t)}
    :else (str t)))

(declare type-problem)

(defn- record-problem [out in]
  (let [out-fields (into {} (map (juxt :name identity)) (:fields out))]
    (first
     (for [{fname :name ftype :type required :required} (:fields in)
           :let [o (get out-fields fname)]
           :when (or (and required (not (and o (:required o))))
                     (and o (type-problem (:type o) ftype)))]
       (cond (nil? o) (str "missing required field '" fname "'")
             (and required (not (:required o))) (str "field '" fname "' is optional where it is required")
             :else (str "field '" fname "': " (type-problem (:type o) ftype)))))))

(defn type-problem
  "Nil when a value of type `out` can feed an input of type `in`; else why not. Structural and
   recursive, with no implicit wildcard: `any` is accepted where `any` is expected (or anything is
   accepted as an input `any`), never the other way; a list feeds an `array`; a record feeds a
   record that has its required fields with compatible types."
  [out in]
  (let [mismatch #(str (pr-str (type-label out)) " received, " (pr-str (type-label in)) " expected")]
    (cond
      (= in "any") nil
      (and (some? out) (= out in)) nil
      (or (nil? out) (nil? in)) (mismatch)
      (and (= "array" in) (= "list" (:kind out))) nil
      (and (= "list" (:kind out)) (= "list" (:kind in)))
      (when-let [p (type-problem (:items out) (:items in))] (str (mismatch) ": items: " p))
      (and (= "record" (:kind out)) (= "record" (:kind in)))
      (when-let [p (record-problem out in)] (str (mismatch) ": " p))
      (and (= "ref" (:kind out)) (= "ref" (:kind in)) (= (:name out) (:name in))) nil
      :else (mismatch))))

(defn port-compatible?
  "True when an output of type `out-type` can feed an input of type `in-type` (see `type-problem`)."
  [out-type in-type]
  (nil? (type-problem out-type in-type)))

;; --- entradas en tiempo de ejecucion ------------------------------------------

(defn- field-value [m fname] (when (map? m) (let [v (get m fname)] (if (some? v) v (get m (keyword fname))))))

(defn- serialized? [v open] (and (string? v) (clojure.string/starts-with? (clojure.string/triml v) open)))

(defn value-problems
  "Why `v` is not a value of type `t`: a vector of messages, each prefixed by its path (empty when it
   conforms). A string that looks like JSON/EDN is accepted for a record or a list (a decision in s-expressions cannot
   nest): the piece parses it. Numbers and booleans may arrive as their text."
  [t v path]
  (let [at (fn [msg] [(str (if (seq path) (str (clojure.string/join "." path) ": ") "") msg)])]
    (cond
      (nil? v) []
      (= t "any") []
      (= t "string") (if (string? v) [] (at (str "expected a string, got " (pr-str (type v)))))
      (= t "number") (if (or (number? v) (and (string? v) (re-matches #"\s*-?\d+(\.\d+)?\s*" v))) [] (at (str "expected a number, got " (pr-str v))))
      (= t "boolean") (if (or (boolean? v) (#{"true" "false"} v)) [] (at (str "expected a boolean, got " (pr-str v))))
      (= t "array") (if (or (sequential? v) (serialized? v "[")) [] (at (str "expected a list, got " (pr-str v))))
      (= "list" (:kind t))
      (cond (serialized? v "[") []
            (not (sequential? v)) (at (str "expected a list of " (type-label (:items t)) ", got " (if (map? v) "a map" (pr-str v))))
            :else (vec (mapcat (fn [i x] (value-problems (:items t) x (conj path (str "[" i "]")))) (range) v)))
      (= "record" (:kind t))
      (cond (serialized? v "{") []
            (not (map? v)) (at (str "expected a map " (pr-str (type-shape t)) ", got " (if (sequential? v) "a list" (pr-str v))))
            :else (vec (mapcat (fn [{fname :name ftype :type required :required}]
                                 (let [x (field-value v fname)]
                                   (cond (and (nil? x) required)
                                         [(str (clojure.string/join "." (conj path fname)) ": missing required field, a "
                                               (pr-str (type-shape ftype)) " (the map has keys " (pr-str (vec (keys v))) ")")]
                                         :else (value-problems ftype x (conj path fname)))))
                               (:fields t))))
      :else [])))

(defn check-inputs!
  "Validates the `inputs` of piece `piece-id` against its declared input types (`ports`:
   `[{:name :type}]`) before it executes. Only the inputs that arrive are checked (each piece decides what
   it needs). Raises `:legos.contract/input-mismatch` naming the field that is missing or the type that does not fit."
  [piece-id ports inputs]
  (when (map? inputs)
    (let [problems (vec (for [{pname :name ptype :type} ports
                              :let [v (field-value inputs (str pname))]
                              :when (some? v)
                              pr (value-problems ptype v [(str pname)])]
                          pr))]
      (when (seq problems)
        (fail! :legos.contract/input-mismatch
               ;; what was expected and what arrived, side by side: the caller can only fix a form it can see
               (let [shown (fn [x] (let [t (pr-str x)] (if (> (count t) 300) (str (subs t 0 300) "...") t)))]
                 (str "inputs of " piece-id " do not fit its declared types: " (clojure.string/join "; " problems)
                      ". Expected " (shown (into {} (for [{pname :name ptype :type} ports] [(str pname) (type-shape ptype)])))
                      "; got " (shown inputs)))
               {:piece piece-id :problems problems
                :expected (into {} (for [{pname :name ptype :type} ports] [(str pname) (type-shape ptype)]))}))))
  inputs)

(defn- port-of [ports name]
  (first (filter #(= (str name) (str (:name %))) ports)))

(defn- lookup [m k] (when (map? m) (let [v (get m k)] (if (some? v) v (get m (name k))))))

(defn- step-value [outputs port]
  (let [v (get outputs port)]
    (if (some? v) v (when (string? port) (get outputs (keyword port))))))

(defn validate-composition
  "Checks `spec` for tool `id` against `contracts`, a fn from piece id to
   `{:inputs [...] :outputs [...]}` (nil when the piece does not exist), and
   `composition-of`, a fn from piece id to its composition spec or nil (for
   cycle detection). Raises `:legos.compose/port-mismatch`,
   `:legos.compose/unknown-piece` or `:legos.compose/cycle` with an
   actionable message; returns `spec` when valid."
  [id spec contracts composition-of]
  (let [tool-inputs (vec (:inputs spec))
        tool-outputs (vec (:outputs spec))
        steps (vec (:steps spec))
        mismatch! (fn [msg data] (fail! :legos.compose/port-mismatch msg data))
        src-type (fn [step-no done src where]
                   (cond
                     (contains? src :input)
                     (let [p (port-of tool-inputs (:input src))]
                       (when-not p
                         (mismatch! (str where ": the tool declares no input '" (:input src) "'")
                                    {:where where :input (:input src)}))
                       (:type p))
                     (not (and (map? src) (contains? src :step) (contains? src :port)))
                     ;; live: `(text (step "read" "content"))` arrived as a list and read as step ''
                     (mismatch! (str where ": a binding is {step S, port P} or {input I}, got "
                                     (let [t (pr-str src)] (subs t 0 (min 200 (count t)))))
                                {:where where :got src})
                     :else
                     (let [{s :step port :port} src
                           c (get done s)]
                       (when-not c
                         (mismatch! (str where ": step '" s "' does not exist or runs later (steps run in order)")
                                    {:where where :step s}))
                       (let [p (port-of (:outputs c) port)]
                         (when-not p
                           (mismatch! (str where ": step '" s "' (" (:piece c) ") has no output port '" port
                                           "'; its outputs are " (pr-str (mapv :name (:outputs c))))
                                      {:where where :step s :port port}))
                         (:type p)))))]
    (when-not (seq steps)
      (mismatch! "a composition needs at least one step" {}))
    (loop [[st & more] steps done {}]
      (if-not st
        (do
          (doseq [{oname :name otype :type} tool-outputs]
            (let [src (lookup (:result spec) oname)]
              (when-not src
                (mismatch! (str "result: the declared output '" oname "' is not bound in :result") {:output oname}))
              (let [t (src-type nil done src (str "result '" oname "'"))]
                (when-not (port-compatible? t otype)
                  (mismatch! (str "result '" oname "': type " (type-problem t otype))
                             {:output oname :expected otype :received t})))))
          (doseq [[oname _] (:result spec)]
            (when-not (port-of tool-outputs oname)
              (mismatch! (str "result binds '" oname "' but the tool declares no such output") {:output oname})))
          spec)
        (let [{sid :step pid :piece} st
              c (contracts pid)]
          (when-not c
            (fail! :legos.compose/unknown-piece
                   (str "step '" sid "' uses unknown piece " pid) {:step sid :piece pid}))
          (when (contains? done sid)
            (mismatch! (str "step id '" sid "' is repeated") {:step sid}))
          (doseq [lit (keys (:inputs st))]
            (when-not (port-of (:inputs c) lit)
              (mismatch! (str "step '" sid "' (" pid "): no input port '" lit "'; its inputs are "
                              (pr-str (mapv :name (:inputs c))))
                         {:step sid :port lit})))
          (doseq [[in-port src] (:bindings st)]
            (let [where (str "step '" sid "' input '" in-port "'")
                  ip (port-of (:inputs c) in-port)]
              (when-not ip
                (mismatch! (str "step '" sid "' (" pid "): no input port '" in-port "'; its inputs are "
                                (pr-str (mapv :name (:inputs c))))
                           {:step sid :port in-port}))
              (let [t (src-type nil done src where)]
                (when-not (port-compatible? t (:type ip))
                  (mismatch! (str where ": type " (type-problem t (:type ip)))
                             {:step sid :port in-port :expected (:type ip) :received t})))))
          (recur more (assoc done sid {:piece pid :outputs (:outputs c)})))))
    ;; fractal: a composition may be a step of another, but never of itself
    (letfn [(walk [pid path]
              (when (some #{pid} path)
                (fail! :legos.compose/cycle
                       (str "composition cycle: " (clojure.string/join " -> " (conj path pid)))
                       {:cycle (conj path pid)}))
              (when-let [sub (composition-of pid)]
                (doseq [s (:steps sub)] (walk (:piece s) (conj path pid)))))]
      (doseq [s steps] (walk (:piece s) [id])))
    spec))

(defn run-composition
  "Runs `spec` with the tool `inputs`: steps in order, each piece's
   `:execute` receiving `ctx` (plus `:via` = `via-id`, so its effects say
   which tool they came from). When `ctx` carries `:step-sink` (an atom), each
   step appends `{:via :step :piece :inputs :outputs}` to it: the child
   executions of the composition, for the record of the turn.
   `registry` is a map or a fn of piece id.
   Returns the declared outputs `{name value}` from `:result`."
  [spec registry ctx inputs via-id]
  (let [piece-of (fn [pid] (if (fn? registry) (registry pid) (get registry pid)))
        tool-in (into {} (map (fn [[k v]] [(str (if (keyword? k) (name k) k)) v])) inputs)
        step-outs (reduce
                   (fn [outs {sid :step pid :piece lits :inputs binds :bindings}]
                     (let [piece (or (piece-of pid)
                                     (fail! :legos.compose/unknown-piece (str "step '" sid "' uses unknown piece " pid)
                                            {:step sid :piece pid}))
                           bound (for [[in-port src] binds]
                                   [in-port (if (contains? src :input)
                                              (get tool-in (:input src))
                                              (step-value (get outs (:step src)) (:port src)))])
                           in (into {} (concat lits bound))
                           out ((:execute piece) (assoc ctx :via via-id :piece-id pid) in)]
                       (when-let [sink (:step-sink ctx)]
                         (swap! sink conj {:via via-id :step sid :piece pid :inputs in :outputs out}))
                       (assoc outs sid out)))
                   {} (:steps spec))]
    (into {}
          (for [[oname src] (:result spec)]
            [oname (if (contains? src :input)
                     (get tool-in (:input src))
                     (step-value (get step-outs (:step src)) (:port src)))]))))
