(ns legos.knowledge-write.core
  "El lego `knowledge.write`: su `target` es un mapa de proposicion
   `{:r rel :a term :b value}`, ya autorizado por el loop. Se persiste con
   `assert!` de Kimun (K5) como declaracion en `kimun/<contexto>.clj` por el
   embudo K1: sobrevive a `reload!`, lo versiona git y se revierte con
   `revert!` (`effect.undo` del turno o de la actividad). Va con el grupo de la
   ejecucion, la pieza como actor y el motivo; la actividad queda en el turno."
  (:require [legos.kit.interface :as kit]))

(defn execute
  "Persists the proposition `target` as a declaration through Kimun's `assert!`."
  [ctx {:keys [target]}]
  (when-not (and (map? target) (:r target) (some? (:a target)))
    (throw (ex-info "write target must be a proposition map {:r rel :a term :b value}"
                    {:type :legos.knowledge/bad-write-target :target target})))
  (let [{:keys [context]} target
        res (kit/assert-knowledge! ctx "piece.knowledge-write" "knowledge.write" target
                                   (or context "legos.runtime"))]
    {:reference target :outcome "written" :propositions (if (:added res) 1 0)}))
