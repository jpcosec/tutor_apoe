(ns legos.apos-explore.interface
  "Frente de la pieza propia `piece.apos-explore`: `execute` y nada más público."
  (:require [legos.apos-explore.core :as core]))

(defn execute
  "Explora la base APOS con la búsqueda de Kimun (`search-terms`, K6) filtrada a `apos.onto/KnowledgeAtom`: devuelve los hits rankeados `{id title score tags}` de la consulta."
  [ctx inputs]
  (core/execute ctx inputs))
