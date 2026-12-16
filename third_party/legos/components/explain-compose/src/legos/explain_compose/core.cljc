(ns legos.explain-compose.core
  "El lego `explain.compose`: ensamblador determinista que une los textos de
   sus fuentes citadas y lista exactamente sus referencias, en orden de cita.
   La entrada `sources` es `{:quotes [{:reference r :text t} ...]}` (claves
   string o keyword)."
  (:require [clojure.string :as str]))

(defn- getk
  "Keyword-or-string key lookup (inputs arrive from drivers either way)."
  [m k]
  (when (map? m)
    (let [v (get m k)] (if (some? v) v (get m (name k))))))

(defn execute
  "Joins the quoted texts and lists their references in citation order."
  [_ctx inputs]
  (let [sources (or (get inputs "sources") (:sources inputs))
        quotes (vec (or (getk sources :quotes) []))]
    {"explanation" {"text" (str/join "\n\n" (map #(getk % :text) quotes))
                    "cites" (mapv #(getk % :reference) quotes)}}))
