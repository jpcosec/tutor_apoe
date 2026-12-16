(ns kimun.ops.contrib
  "Adapters of the port `kimun.kernel.ports.contributor` and the registry the
   SDK's `ask-contributor!` reads. The only adapter is `stub-contributor`: fixed
   contributions read from an EDN file, for tests and demos. There is no real
   model here and no network client; a real System One or LLM adapter is still
   to be written (docs/v2/drafts/diseno-modelo-semantico-del-grafo.md §5.9)."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.contributor :as contributor]))

(defn stub-contributor
  "A `Contributor` that answers fixed contributions read from the EDN file
   `path` when it is asked: a vector of contributions answers every request; a
   map answers the request `:task` with the vector under that key (none: `[]`).
   A missing or unreadable file is `:action/bad-contributor`."
  [path]
  (reify contributor/Contributor
    (contribute [_ request]
      (contributor/check-request request)
      (let [p (str path)
            data (when (fs/regular-file? p)
                   (err/rescue-any (fn [e] (err/raise :action/bad-contributor
                                                      (str "stub contributor " p " does not read: " (ex-message e))
                                                      {:path p}))
                                   (edn/read-string (slurp p))))]
        (cond
          (vector? data) data
          (map? data) (vec (get data (:task request) []))
          :else (err/raise :action/bad-contributor
                           (str "stub contributor " p ": a vector of contributions, or a map {task [...]}, got " (pr-str data))
                           {:path p}))))))

(def registry
  "The contributors this process knows, `{name Contributor}`; `register!` adds
   one. The SDK merges the `:contributors` it was opened with over it."
  (atom {}))

(defn register!
  "Registers `c` (a `Contributor`) under the name `nm` (a string); returns `nm`."
  [nm c]
  (when-not (satisfies? contributor/Contributor c)
    (err/raise :action/bad-contributor (str "not a Contributor: " (pr-str c)) {:name (str nm)}))
  (swap! registry assoc (str nm) c)
  (str nm))

(defn unregister!
  "Forgets the contributor named `nm`."
  [nm]
  (swap! registry dissoc (str nm))
  nil)

(defn lookup
  "The contributor named `nm` in `extra` (a map) or the registry, else
   `:action/unknown-contributor`."
  [extra nm]
  (or (get extra (str nm))
      (get @registry (str nm))
      (err/raise :action/unknown-contributor (str "no contributor named `" nm "` is registered")
                 {:name (str nm) :known (vec (sort (keys (merge @registry extra))))})))
