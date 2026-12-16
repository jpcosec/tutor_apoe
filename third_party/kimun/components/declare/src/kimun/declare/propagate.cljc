(ns kimun.declare.propagate
  "Pure edit-propagation analysis and correction-proposal builders
   (`task-propagar-ediciones-de-markdown-y-codigo-con-nodos-de-correccion`).
   Computes anchor degradations and downstream Sostén consequences after an edit
   and formats reviewable `:proposed` correction forms without mutating history.

   A correction proposal is a W3C Web Annotation (owner decision 2026-12-15,
   decision 31 rewritten onto the shipped `vocab.oa`): `:rdf/type
   vocab.oa/Annotation`, `:oa/motivatedBy vocab.oa/editing` (a request to change
   the target), `:oa/hasTarget` the degraded anchor (else the node or path).
   `:status :proposed` stays as kimun's internal index of that annotation, never a
   truth value."
  ;; see docs/v2/drafts/preguntas-abiertas.md «Cerradas el 2026-12-15»
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.support.interface.support :as support]))

(defn- clean-path
  "Normalizes relative file path `p` by replacing backslashes and trimming `./`."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")))

(defn propagation-plan
  "Computes which anchors on `edited-path` degraded between `before-rows` and
   `after-rows` (`support/anchor-status`), calculates node certainties and
   transitive consequences across `propositions` (`support/consequences`), and
   emits non-destructive `:correction-proposal` items for review."
  [propositions before-rows after-rows edited-path]
  (let [target (clean-path edited-path)
        before-idx (into {} (map (fn [r] [[(:proposition r) (:ref r)] r])) (or before-rows []))
        on-file (filter #(= target (clean-path (or (get-in % [:anchor :path]) (:path %)))) (or after-rows []))
        degraded (vec
                  (keep (fn [ar]
                          (let [after-st (support/anchor-status (:status ar))
                                prev (get before-idx [(:proposition ar) (:ref ar)])
                                before-st (if prev (support/anchor-status (:status prev)) :resolved)]
                            (when (not= :resolved after-st)
                              {:proposition (:proposition ar)
                               :anchor (:ref ar)
                               :path target
                               :node (:other-ref ar)
                               :before before-st
                               :after after-st
                               :raw-status (:status ar)})))
                        on-file))
        cert (support/certainty after-rows)
        all-cons (support/consequences propositions after-rows)
        cons-by-node (into {} (map (juxt :from :reaches)) all-cons)
        affected (->> degraded (keep :node) distinct sort vec)
        proposals (mapv (fn [d]
                          (let [n (:node d)
                                reaches (vec (get cons-by-node n []))]
                            {:kind :correction-proposal
                             :status :proposed
                             :rdf/type "vocab.oa/Annotation"
                             :oa/motivatedBy "vocab.oa/editing"
                             :oa/hasTarget (or (:anchor d) n target)
                             :proposition (:proposition d)
                             :node n
                             :anchor (:anchor d)
                             :edited-path target
                             :before (:before d)
                             :after (:after d)
                             :node-certainty (get cert n)
                             :consequences reaches
                             :reason (str "Anchor " (:anchor d) " on " target " became " (name (:after d)))}))
                        degraded)]
    {:edited-path target
     :degraded-anchors degraded
     :affected-nodes affected
     :consequences (filterv #(contains? (set affected) (:from %)) all-cons)
     :proposals proposals}))

(defn correction-form
  "Renders an append-only declarative review/correction form string from a
   `:correction-proposal` map (never deleting existing declarations)."
  [{:keys [proposition node anchor edited-path consequences reason]}]
  (when-not (and (string? reason) (not (str/blank? reason)))
    (err/raise :propagate/no-reason "correction-form requires a non-blank :reason" {}))
  (let [meta-part (pr-str (cond-> {:correction/proposal true
                                   :status :proposed
                                   :rdf/type "vocab.oa/Annotation"
                                   :oa/motivatedBy "vocab.oa/editing"}
                            node (assoc :node node)
                            anchor (assoc :anchor anchor)
                            edited-path (assoc :path edited-path)
                            (seq consequences) (assoc :reaches (vec consequences))))]
    (if (and (string? proposition) (not (str/blank? proposition)))
      (str "^" meta-part " (correction prop:" proposition " " (pr-str reason) ")")
      (str "^" meta-part " (review " (pr-str (or node anchor edited-path)) " " (pr-str reason) ")"))))
