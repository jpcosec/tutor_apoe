(ns kimun.errors.errors
  "Error contract of kimun surfaces and CLI (docs/v2/06 §1): maps every kernel
   or surface error `:type` to a process exit code and turns any Throwable that
   escapes a command into a failure envelope (`kimun.ops.envelope/failure`),
   never a stacktrace."
  (:require [kimun.ops.interface.envelope :as env]))

(def ^:private exit-by-type
  {:eval/missing 1
   :eval/ambiguous 2
   :docs/no-file 1
   :models/no-file 1
   :validate/missing 3
   :plan/conflict 4
   :store/stale 4
   :store/busy 4
   :cli/no-store 5
   :cli/store-exists 5
   :cli/unknown-model 1
   :cli/usage 6
   :org.babashka/cli 6
   :eval/not-available 6
   :eval/read-only 3
   :file/not-found 1
   :ref/unknown 1
   :view/unknown 1
   :notation/unknown 1
   :path/forbidden 7
   ;; a path that is a directory where a file goes belongs to the same family (7, "cannot do
   ;; that here"); 70 hid it as an internal failure (2026-12-14).
   :path/not-a-file 7
   ;; deliberate codes for families whose namespace default would say otherwise (2026-12-14).
   ;; The whole table is audited against every type `src/` raises by
   ;; `runs/subagents/2026-12-14-exit-audit/audit.clj`.
   :action/failed 70               ; a hook threw: nothing the caller can fix
   :authoring/locked-sources-required 7 ; the operation needs a capability it lacks
   :cli/unexpected 70
   :datalevin/missing-fn 70        ; a port contract was broken by the host
   :datalevin/unavailable 7        ; the dependency is not there to use
   :detector/closed 70             ; a closed handle was used again
   :doctor/failed 3                ; the command passes 3 itself
   :engine/unsupported 7
   :mcp/no-runner 5                ; the MCP host failed to inject `:run`
   :pkg/engine-not-synced 7
   :pkg/exists 4
   :resident/already-running 4
   ;; `kimun pod install` (docs/v2/06 pod group): usage is 6 like every CLI
   ;; misuse, a bundle that does not verify is rejected input (3), and a
   ;; download or platform the host cannot serve is a capability (7).
   :pod/usage 6
   :pod/verify-failed 3
   :pod/download-failed 7
   :pod/unsupported-platform 7
   :scxml/unknown-machine 1
   :sparql/read-only 7
   :store/corrupt 5})

(def ^:private exit-by-namespace
  {"models" 3 "validate" 3 "docs" 3 "fields" 3 "graph" 3 "semantic" 3 "serve" 5
   "include" 3 "git" 3
   "declare" 3 "code-mode" 3 "session" 3 "author" 3 "types" 3 "plugins" 3 "ref" 3 "view" 3 "notation" 3 "export" 3 "projection" 3
   "markdown" 5 "pod" 7
   ;; A v1 store that cannot be opened is a store error, not an unexpected one: the command
   ;; says so itself (`:ingest/unreadable-store`) and exit 70 hid it (docs/v2/06 §1: 5 =
   ;; store errors, 70 = anything else).
   "ingest" 5
   ;; Families a user's input can break (3, rejection) or that need something the host does
   ;; not have (7); audited 2026-12-14, they were landing in 70 (unexpected).
   "action" 3 "amend" 3 "canon" 3 "datalog" 3 "db" 3 "pkg" 3 "propagate" 3 "reason" 3
   "repl" 3 "sparql" 3 "support" 3 "trees" 3 "vocab" 3 "persist" 3
   "rdf" 7 "edit" 3
   ;; two writers or two paths claiming one target: conflict, like `store/busy`.
   "write" 4})

(def ^:private exit-by-name
  "Exit code by the *name* of an error type, whatever its namespace: the
   convention every command group follows without editing this file."
  {"missing" 1 "empty" 1 "ambiguous" 2 "conflict" 4 "stale" 4})

(defn exit-for
  "Exit code for error `type` (a namespaced keyword) with its `data`: 0 for nil;
   1 missing; 2 ambiguous; 3 rejection (`:plan/rejected` unless the failed
   check is `:capability`, which is 7; `:models/*`, `:validate/*`, and the other
   command-group namespaces, e.g. a duplicate document, plus the families a
   user's input can break: `:action/*` `:amend/*` `:canon/*` `:datalog/*`
   `:db/*` `:pkg/*` `:propagate/*` `:reason/*` `:repl/*` `:sparql/*` `:support/*`
   `:trees/*` `:vocab/*`). By name, in any namespace: `*/missing` and `*/empty`
   are 1, `*/ambiguous` 2, `*/conflict` and `*/stale` 4;
   4 conflict/stale, `:store/busy` (another process holds the write lock),
   `:pkg/exists`, `:resident/already-running` and `:write/*` (two paths claiming
   one target); 5 store errors, corruption, missing or duplicate store, markdown
   and index errors, `:mcp/no-runner`; 6 usage (`:cli/usage`, `:pod/usage`);
   7 a capability the operation
   lacks (`:plan/rejected` with `{:check :capability}`, `:path/forbidden`,
   `:path/not-a-file`, `:sparql/read-only`, `:datalevin/unavailable`,
   `:engine/unsupported`, `:pkg/engine-not-synced`,
   `:authoring/locked-sources-required`, `:rdf/*`, `:pod/download-failed`,
   `:pod/unsupported-platform` and the rest of the `pod` family); 70 anything else, including
   the internal ones listed in `exit-by-type`."
  ([type] (exit-for type nil))
  ([type data]
   (cond
     (nil? type) 0
     (= :plan/rejected type) (if (= :capability (:check data)) 7 3)
     (contains? exit-by-type type) (exit-by-type type)
     (and (keyword? type) (contains? exit-by-name (name type))) (exit-by-name (name type))
     (and (keyword? type) (contains? exit-by-namespace (namespace type))) (exit-by-namespace (namespace type))
     :else 70)))

(defn- cli-data
  "The reproducing part of an ex-data: everything but the type, and for
   babashka.cli parse errors only the fields that describe the offending flag."
  [type data]
  (if (= :org.babashka/cli type)
    (select-keys data [:msg :cause :option :flag :value])
    (dissoc data :type)))

(defn wrap
  "Runs `thunk` and returns an envelope. A returned envelope passes through. An
   ExceptionInfo whose data carries `:type` becomes a failure envelope with that
   type, the exception message, the data minus `:type` and the exit of
   `exit-for`. Any other Throwable becomes type `cli/unexpected`, exit 70, with
   the exception message. The Throwable is kept as `:throwable` in the
   envelope's metadata so `--debug` can print it to stderr."
  [thunk]
  (try (thunk)
       (catch clojure.lang.ExceptionInfo e
         (let [data (ex-data e)
               type (:type data)]
           (if type
             (with-meta (env/failure type (ex-message e) (cli-data type data) (exit-for type data))
               {:throwable e})
             (with-meta (env/failure :cli/unexpected (ex-message e) (or data {}) 70)
               {:throwable e}))))
       (catch Throwable e
         (with-meta (env/failure :cli/unexpected (or (ex-message e) (str (class e))) {} 70)
           {:throwable e}))))
