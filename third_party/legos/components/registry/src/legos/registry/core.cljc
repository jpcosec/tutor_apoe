(ns legos.registry.core
  "Arma el registry de piezas contra el que `legos.agent/materialize-agent`
   enlaza el cableado `uses`, DESDE EL GRAFO: cada `legos.onto/Piece`
   declarada en una carpeta de lego aporta su capability, puertos con tipo,
   efectos y SelfDoc (`purpose`, `does-not`); su `execute` es el de la
   `interface` del componente que nombra `implements`. No se inventa nada:
   si una declaracion no se sostiene (reglas de `legos.lego`) o no tiene
   implementacion, el registry falla al armarse, no al ejecutar.

   Lo que un lego necesita de afuera llega en el ctx, bajo el del loop:
   `:world`, `:llm-fn`, `:driver` (el decisor de prompt JSON o sexpr),
   `:jev-fn`, `:fork-opts` y `:registry` (un atom con el registry mismo,
   que `fork` usa para correr el turno hijo)."
  (:require [legos.compose.interface :as compose]
            [legos.drivers.interface :as drivers]
            [legos.lego.interface :as lego]
            [legos.world.interface :as world]))

(defn- invalid! [issues]
  (throw (ex-info "registry contains invalid piece declarations"
                  {:type :legos.registry/invalid-piece :issues (vec issues)})))

(defn- entry
  "The registry entry of declared piece `p` (see `legos.lego.interface/describe`).
   A code lego executes the `interface` of its component; a composed lego
   (`composition:<n>`) runs its Process with `compose/run-composition` over the
   live registry (`reg-atom`), so it is a node like any other."
  [static reg-atom {:keys [id component composition capability] :as p}]
  (let [f (when component
            (requiring-resolve (symbol (str "legos." component ".interface") "execute")))]
    (when-not (or f (:composition p))
      (invalid! [{:rule "L15" :focus id :message (str "L15: no implementation for " id)}]))
    (cond->
     {:id id
      :kind (if composition "composition" "primitive")
      :promises #{capability}
      :inputs (:inputs p) :outputs (:outputs p)
      :effects (:effects p)
      :purpose (:purpose p) :responsibilities (:responsibilities p) :does-not (:does-not p)
      :execute (if composition
                 (fn [ctx inputs]
                   (compose/run-composition (:composition p) (fn [pid] (get @reg-atom pid))
                                            (merge static (into {} (remove (comp nil? val)) ctx))
                                            inputs id))
                 (fn [ctx inputs]
                   (f (merge static (into {} (remove (comp nil? val)) ctx)) inputs)))}
      composition (assoc :composition (:composition p)))))

(defn current
  "The registry map of `r`: a plain map, or the value of the atom that
   `open-registry` returned."
  [r]
  (if (instance? clojure.lang.IDeref r) @r r))

(defn open-registry
  "Like `make-registry`, but returns the ATOM holding the registry map: the
   same one the pieces see as `:registry` in their ctx. Callers that run turns
   hand this atom to `legos.loop.interface/run-agent`, so a lego defined in a
   turn (see `:reload-registry!` below) is a tool in that same turn.

   The ctx of every piece carries `:reload-registry!`, a no-arg fn that
   re-reads the declared Pieces from the live graph of `world` into the atom
   (after a folder of a new lego was written and the world reloaded).

   Options as `make-registry`: `:world` `:llm-fn` `:protocol` `:jev-fn` `:fork-opts`."
  [{:keys [world llm-fn protocol jev-fn fork-opts] :or {protocol :prompt}}]
  (let [driver (case protocol
                 :sexpr (drivers/make-sexpr-driver llm-fn)
                 (drivers/make-prompt-driver llm-fn))
        reg-atom (atom nil)
        static-box (volatile! nil)
        build (fn []
                (let [issues (lego/static-findings world)
                      _ (when (seq issues) (invalid! issues))
                      root (world/project-root world)]
                  (let [db (world/db world)]
                    (into {}
                          (for [[id p] (lego/pieces-of db)]
                            [id (entry @static-box reg-atom (lego/describe db root p))])))))
        static {:world world :llm-fn llm-fn :driver driver :jev-fn jev-fn
                :fork-opts (assoc fork-opts :jev-fn (or (:jev-fn fork-opts) jev-fn))
                :registry reg-atom
                :reload-registry! (fn [] (reset! reg-atom (build)))}]
    (vreset! static-box static)
    (reset! reg-atom (build))
    reg-atom))

(defn make-registry
  "The registry map of every Piece declared in the live graph of `world`
   (see `legos.world.interface/open-world`) given an `llm-fn`
   (`(fn [prompt {:json-object bool}] text)`). A snapshot: for a registry that
   follows the graph during a turn use `open-registry`.
   Options: `:protocol` `:prompt` (default) or `:sexpr` for the decide driver;
   `:jev-fn`; `:fork-opts` (`:records-dir`, `:max-depth`, `:driver`, jev
   wiring) forwarded to the fork lego."
  [opts]
  @(open-registry opts))
