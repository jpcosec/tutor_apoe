;; Chequeo sin modelo del agente agent.tutor-apos: abre el mundo (kimun
;; vendorizado + legos como librería), arma el registry de piezas desde el
;; grafo, materializa el agente y ejecuta apos-explore y knowledge-read.
;; Uso: bb check-agent
(require '[legos.world.interface :as world]
         '[legos.registry.interface :as registry]
         '[legos.agent.interface :as agent])

(let [w (world/open-world ".")]
  (try
    (let [reg (registry/open-registry {:world w
                                       :llm-fn (fn [& _] "{}")
                                       :protocol :sexpr})
          mat (agent/materialize-agent (world/db w) "agent.tutor-apos"
                                       (registry/current reg))]
      (println :roles (:roles mat))
      (println :callable (sort (keys (:callable mat))))
      (println :scopes (:scopes mat))
      (let [explore (get (registry/current reg) "piece.apos-explore")
            out ((:execute explore) {:world w} {:query "encapsulación" :k 3})]
        (println :explore-class (:class out))
        (println :explore-hits (mapv :id (:hits out))))
      (let [read (get (registry/current reg) "piece.knowledge-read")
            out ((:execute read) {:world w}
                 {:target "atom-encapsulation-treats-a-process-as-a-static-entity"})]
        (println :read-outcome (:outcome out) :read-documents (count (:documents out))))
      (println :check-ok true))
    (finally
      (world/close-world w))))
