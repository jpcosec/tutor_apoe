(ns legos.web-fetch.interface
  "Frente del lego piece.web-fetch: `execute` y nada mas publico."
  (:require [legos.web-fetch.core :as core]))

(defn execute
  "Fetches a public http(s) page and returns it as markdown, text or raw, guarded against SSRF."
  [ctx inputs]
  (core/execute ctx inputs))
