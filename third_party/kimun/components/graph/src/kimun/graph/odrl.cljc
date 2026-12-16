(ns kimun.graph.odrl
  "Acceptance policies as W3C ODRL (decision 35 rewritten onto the shipped
   `vocab.odrl`, owner 2026-12-15): who may do what with a contribution is an
   `odrl:Policy` declared as ordinary propositions, not a kimun-specific rule.

   A policy `P` is read from the propositions of a db value:
   `(vocab.odrl/permission P r)` / `(vocab.odrl/prohibition P r)` name its rules,
   `(vocab.odrl/action r A)` the action of each, `(vocab.odrl/assignee r X)` who
   it applies to (none: everyone) and `(vocab.odrl/duty r d)` +
   `(vocab.odrl/action d vocab.odrl/obtainConsent)` a permission that needs
   consent first.

   `decision` maps it to kimun's three decisions for a contribution by `by`:
   an applicable prohibition of `odrl:modify` → `:discard` (a prohibition
   wins); an applicable permission of `odrl:modify` with a consent duty →
   `:propose`; without one → `:accept`; no applicable rule → `:propose`
   (conservative: nothing enters without a rule that lets it). Pure.

   `keyword-policy` is the inverse, for export: the ODRL triples of a plain
   `:accept`/`:propose`/`:discard`."
  (:require [clojure.string :as str]))

(def ^:private ns-odrl "vocab.odrl/")

(defn- odrl [local] (str ns-odrl local))

(defn- term [n] (when (and (map? n) (contains? n :term)) (str (:term n))))

(defn- objects
  "The B terms of propositions `(r a ?)` in `props`, for relation `r` (full
   name, or any qualified spelling ending in its local name) and subject `a`."
  [props r a]
  (let [local (subs r (inc (str/last-index-of r "/")))]
    (vec (for [p props
               :let [pr (str (:r p))]
               :when (or (= pr r)
                         (str/ends-with? pr (str "/" local)))
               :when (= a (term (:a p)))
               :let [b (term (:b p))]
               :when b]
           b))))

(defn- applies?
  "True when rule `rule` applies to author `by`: it has no assignee, or one of
   its assignees is `by`."
  [props rule by]
  (let [as (objects props (odrl "assignee") rule)]
    (or (empty? as) (and (some? by) (contains? (set as) (str by))))))

(defn- action-is? [props rule action]
  (contains? (set (objects props (odrl "action") rule)) (odrl action)))

(defn- needs-consent? [props rule]
  (boolean (some #(action-is? props % "obtainConsent")
                 (objects props (odrl "duty") rule))))

(defn decision
  "`{:decision :accept|:propose|:discard :reason s :policy P}` of policy `P`
   (a term string) over the propositions of `db` for a contribution by `by`
   (nil: no author known, only assignee-less rules apply)."
  [db policy by]
  (let [props (:propositions db)
        P (str policy)
        modify-rules (fn [kind] (filterv #(and (action-is? props % "modify") (applies? props % by))
                                         (objects props (odrl kind) P)))
        prohibited (modify-rules "prohibition")
        permitted (modify-rules "permission")]
    (cond
      (seq prohibited)
      {:decision :discard :policy P
       :reason (str "odrl:prohibition of odrl:modify in " P " (" (first prohibited) ")")}

      (some #(needs-consent? props %) permitted)
      {:decision :propose :policy P
       :reason (str "odrl:permission of odrl:modify in " P " with an odrl:obtainConsent duty")}

      (seq permitted)
      {:decision :accept :policy P
       :reason (str "odrl:permission of odrl:modify in " P " (" (first permitted) ")")}

      :else
      {:decision :propose :policy P
       :reason (str "no odrl rule of " P " applies" (when by (str " to " by)) "; pending by default")})))

(defn keyword-policy
  "The ODRL statements `[[s p o] …]` (full names, terms as strings) equivalent
   to a plain decision keyword, for a policy named `P` and a rule node `R`:
   `:accept` → a permission of modify; `:discard` → a prohibition of modify;
   `:propose` → a permission of modify with an obtainConsent duty `D`."
  [decision P R D]
  (let [base [[P "vocab.rdf/type" (odrl "Policy")]]]
    (case decision
      :accept (into base [[P (odrl "permission") R]
                          [R "vocab.rdf/type" (odrl "Permission")]
                          [R (odrl "action") (odrl "modify")]])
      :discard (into base [[P (odrl "prohibition") R]
                           [R "vocab.rdf/type" (odrl "Prohibition")]
                           [R (odrl "action") (odrl "modify")]])
      :propose (into base [[P (odrl "permission") R]
                           [R "vocab.rdf/type" (odrl "Permission")]
                           [R (odrl "action") (odrl "modify")]
                           [R (odrl "duty") D]
                           [D "vocab.rdf/type" (odrl "Duty")]
                           [D (odrl "action") (odrl "obtainConsent")]])
      base)))
