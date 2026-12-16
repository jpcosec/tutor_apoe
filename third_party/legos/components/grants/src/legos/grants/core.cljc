(ns legos.grants.core
  "Autorizacion por scopes para leer/escribir conocimiento.

   Una lectura o escritura solo procede cuando el scope del target esta en
   la declaracion del agente (`can-read`/`can-write` en `legos.onto`,
   que el agente expone como `:read`/`:write`) **y**, si el
   llamador entrego grants, tambien en los del llamador. Escribir exige
   ambas capas: la declaracion sola nunca basta (declaracion del agente + grant del llamador).")

(defn scope-of
  "The authorization scope of `target`. Map targets carry `:scope`, or a
   proposition `:r` under `legos.onto/` counts as the resident `own` world.
   String targets: the prefix before `/` when qualified; a bare term of the
   resident graph (e.g. `agent.zero`) is also `own` —declarative scopes
   name worlds (`own`, `legos`), not individual terms."
  [target]
  (cond
    (map? target) (or (:scope target)
                      (let [r (str (:r target))]
                        (if (clojure.string/starts-with? r "legos.onto/")
                          "own"
                          (name (or (:r target) "")))))
    (string? target) (cond
                       (clojure.string/starts-with? target "legos.onto/") "own"
                       (clojure.string/includes? target "/") (first (clojure.string/split target #"/"))
                       :else "own")
    :else (str target)))

(defn granted?
  "True when `scopes` (a collection of scope ids) contains target's scope
   or the target itself."
  [scopes target]
  (boolean (some (set [(scope-of target) target]) scopes)))

(defn- denied!
  "Raises `ex-info` `:legos.grants/denied`."
  [kind target data]
  (throw (ex-info (str "knowledge " kind " not granted for target " (pr-str target))
                  (assoc data :type :legos.grants/denied :action kind :target target))))

(defn authorize!
  "Checks `target` for `kind` (:read/:write) against the agent's declared
   scopes and, when non-nil, the caller's grants. Returns the target when
   authorized; raises `:legos.grants/denied` otherwise (fail closed)."
  [kind agent-scopes caller-scopes target]
  (when-not (granted? agent-scopes target)
    (denied! kind target {:layer :agent-declaration}))
  (when (and (some? caller-scopes) (not (granted? caller-scopes target)))
    (denied! kind target {:layer :caller-grant}))
  target)
