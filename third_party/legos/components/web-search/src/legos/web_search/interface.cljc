(ns legos.web-search.interface
  "Frente del lego piece.web-search: `execute` y nada mas publico."
  (:require [legos.web-search.core :as core]))

(defn execute
  "Searches the web through Exa's MCP server and returns title, url and snippet per result."
  [ctx inputs]
  (core/execute ctx inputs))
