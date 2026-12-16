(ns kimun.cli.commands.pod
  "The `kimun pod` group (docs/v2/06 §pod, docs/v2/08 §4): the supported way
   for a project that vendors kimun's source to get the tree-sitter pod.
   `pod path` prints which pod the lookup resolves and why (every candidate,
   in order); `pod install [--version V]` downloads the release bundle for
   this platform (`gh` when present, else `curl`), verifies it against the
   release `SHA256SUMS` and the extracted pod against the bundle
   `MANIFEST.edn`, and installs only `lib/pod-kimun-treesitter` into the
   user cache `~/.kimun/pods/<version>/<platform>/`. The work itself is
   `kimun.ops.interface.pod`; this namespace is the face (envelope, usage).
   `--version` of `pod install` is rewritten to `--pod-version` by
   `kimun.cli.main` before parsing (the bare `--version` belongs to the
   CLI), and `:pod-opts` in the context injects lookup/install options for
   embedders and tests."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.pod :as ops-pod]
            [kimun.out.interface.out :as out]))

(def spec
  "Options of the `pod` group (merged by `kimun.cli.main`)."
  {:pod-version {:ref "V" :desc "Release version to install the tree-sitter pod from (pod install; default: this kimun's version)"}})

(defn- usage!
  "Raises `:cli/usage` (exit 6) naming the `pod` group and `data`."
  [message data]
  (err/raise :cli/usage message (merge {:group "pod"} data)))

(defn- lookup-opts
  "Lookup options from the context: its environment (for `KIMUN_POD`/`HOME`)
   plus any injected `:pod-opts` (tests, embedders)."
  [ctx]
  (merge {:env (:env ctx)} (:pod-opts ctx)))

(defn- version-of
  "The `--version` of `pod install`: `--pod-version` after the main rewrite,
   a string `:version` when `dispatch` is called directly, else nil (the
   installed kimun's own version)."
  [opts]
  (let [v (or (:pod-version opts) (when (string? (:version opts)) (:version opts)))]
    (when (and v (not (true? v)) (str/blank? (str v)))
      (usage! "`pod install --version` needs a version value" {:option :version}))
    (when (and v (not (true? v))) (str v))))

(defn- install
  "`pod install [--version V]`: install the pod into the user cache."
  [args opts ctx]
  (when (seq args)
    (usage! (str "`pod install` takes no positional arguments (got " (str/join " " args) "); the version goes with --version V")
            {:args args}))
  (let [opts' (cond-> (lookup-opts ctx)
                (version-of opts) (assoc :version (version-of opts)))
        {:keys [path version platform sha256 asset]} (ops-pod/install-pod! opts')]
    (out/ok "pod install"
            {:data {:path path :version version :platform platform
                    :sha256 sha256 :asset asset
                    :hint "set KIMUN_POD to override the lookup, or see `kimun pod path`"}})))

(defn- path
  "`pod path`: which pod the lookup resolves, and why (every candidate)."
  [args opts ctx]
  (when (seq args)
    (usage! "`pod path` takes no arguments" {:args args}))
  (let [r (ops-pod/resolved-pod (lookup-opts ctx))]
    (out/ok "pod path"
            {:data {:path (:path r)
                    :source (some-> (:source r) name)
                    :found? (:found? r)
                    :version (:version r)
                    :platform (:platform r)
                    :candidates (mapv (fn [c] {:source (name (:source c))
                                                :path (:path c)
                                                :exists? (:exists? c)})
                                      (:candidates r))
                    :hint (when-not (:found? r)
                            "run `kimun pod install` or point KIMUN_POD at the pod executable (in a kimun checkout: `bb pod`)")}})))

(defn dispatch
  "Runs `kimun pod install [--version V]` or `kimun pod path`."
  [sub args opts ctx]
  (case sub
    "install" (install args opts ctx)
    "path" (path args opts ctx)
    (usage! (str "unknown subcommand `pod " (or sub "") "`; use `pod install [--version V]` or `pod path`")
            {:subcommand sub})))
