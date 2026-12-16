(ns legos.apos-explore.core
  "Pieza propia del tutor, `piece.apos-explore`: explora la base APOS con la
   búsqueda de Kimun (la misma del SDK `(search-terms query {:k n :class c})`
   y del CLI `kimun search`, K6) filtrada a la clase
   `apos.onto/KnowledgeAtom`, para que el agente no tenga que adivinar ids
   de átomo: `act` explora, `read` abre los hits elegidos. Solo lectura."
  (:require [kimun.ops.sdk.corpus :as corpus]
            [legos.world.interface :as world]))

(def apos-class
  "La clase de la búsqueda: solo átomos de conocimiento (con sus subclases,
   p. ej. SourceAtom), nunca ramas, categorías ni piezas del agente."
  "apos.onto/KnowledgeAtom")

(defn execute
  "Ranked lexical search over the live APOS graph (`ctx :world`, or a graph
   snapshot in `ctx :db` for tests): every hit is an instance of
   `apos.onto/KnowledgeAtom`. Inputs: `query` (string), optional `k`
   (default 8). Output: `{:query :class :hits [{:id :title :score :tags}]}`."
  [ctx inputs]
  (let [db (or (:db ctx) (world/db (:world ctx)))
        ;; el driver entrega los inputs con claves string (JSON) o keyword (host)
        query (str (or (:query inputs) (get inputs "query")))
        k (or (:k inputs) (get inputs "k"))
        hits (corpus/search-terms-in-db db query
                                        {:k (or k 8) :class apos-class})]
    {:query query
     :class apos-class
     :hits hits}))
