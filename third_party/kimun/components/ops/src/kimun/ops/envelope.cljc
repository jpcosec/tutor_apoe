(ns kimun.ops.envelope
  "Pure result envelopes for kimun commands and surfaces (docs/v2/06 §1):
   every command returns one envelope value, `{:ok true …}` or `{:ok false …}`.
   Constructing and inspecting envelopes performs no I/O and depends on no
   host or surface.")

(defn type-name
  "The wire form of an error type (docs/v2/06 §1): a keyword `:store/error`
   becomes the string \"store/error\"; strings pass through."
  [t]
  (if (keyword? t) (subs (str t) 1) (str t)))

(defn ok
  "A success envelope for `command` (a string such as \"stores check\")
   (docs/v2/06 §1). `extra` may carry `:store {:name :path}`, `:revision`
   (head or nil), `:data` and `:warnings` (default [])."
  [command {:keys [store revision data warnings]}]
  {:ok true
   :command command
   :store store
   :revision revision
   :data data
   :warnings (vec (or warnings []))})

(defn failure
  "A failure envelope (docs/v2/06 §1): `type` (keyword or string), a human
   `message`, the reproducing `data` (never a stacktrace) and the process
   `exit` code."
  [type message data exit]
  {:ok false
   :error {:type (type-name type) :message message :data (or data {})}
   :exit exit})

(defn exit-code
  "Process exit code of an envelope (docs/v2/06 §1): 0 for success, its
   `:exit` otherwise (70 when absent)."
  [envelope]
  (if (:ok envelope) 0 (or (:exit envelope) 70)))
