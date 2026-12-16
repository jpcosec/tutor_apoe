(ns kimun.ports.treesitter
  "Host adapter for the tree-sitter pod (docs/v2/14 §11, decision 29): discovers,
   loads and calls the native parser of the M layer. Ring 1 — this is the only
   namespace that imports the pod, so the pod stays an implementation detail and
   the surfaces go through this narrow host port (docs/v2/03 §1).

   Pod lookup (docs/v2/08 §4, docs/v2/18 §5): a deterministic order shared by
   every reader — (a) `$KIMUN_POD`; (b) the user cache
   `~/.kimun/pods/<kimun-version>/<platform>/pod-kimun-treesitter` (where
   `kimun pod install` puts the pod, which is how a project that vendors
   kimun's source gets one); (c) the checkout development build
   `pods/treesitter/target/release/…`; (d) the bundle's `lib/` next to the
   running `bb` (`<dir of bb>/../lib/…`). A bundle launcher normally covers
   (d) through (a) by exporting `KIMUN_POD`. `install-pod!` is the supported
   way to fill (b) for a vendoring project: it downloads the release bundle
   for this platform, verifies it against the release `SHA256SUMS` and the
   pod against the bundle `MANIFEST.edn`, and extracts only the pod."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            #?(:clj [babashka.pods :as pods])))

(def parser-version
  "Version of the parser/extractor whose output the cache holds. Bump it to
   change every parse contract (`kimun.lib.models.parse-contract`) when the
   structure produced for the same file+class changes (docs/v2/14 §18.6)."
  "1")

(def known-platforms
  "The release platforms of `release.edn` (`:platforms`)."
  #{"linux-amd64" "linux-aarch64" "macos-amd64" "macos-aarch64" "windows-amd64"})

(defn pod-platform
  "Name of the platform this machine runs (`\"linux-amd64\"` …), or nil when
   it is not one of `known-platforms`. `opts` may carry `:platform` to name
   another one (tests, cross-checks)."
  ([] (pod-platform {}))
  ([{:keys [platform]}]
   (if platform
     (name platform)
     (let [os (str/lower-case (str (System/getProperty "os.name")))
           arch (str/lower-case (str (System/getProperty "os.arch")))
           os' (cond (str/includes? os "linux") "linux"
                     (str/includes? os "mac") "macos"
                     (str/includes? os "windows") "windows")
           arch' (cond (#{"amd64" "x86_64"} arch) "amd64"
                       (#{"aarch64" "arm64"} arch) "aarch64")]
       (when (and os' arch') (str os' "-" arch'))))))

(defn- exe-name-for
  "Pod executable name for `platform` (`.exe` on windows)."
  [platform]
  (if (and platform (str/starts-with? platform "windows"))
    "pod-kimun-treesitter.exe"
    "pod-kimun-treesitter"))

(defn kimun-version
  "Version of this kimun (`resources/VERSION`), or the `:version` of `opts`
   (a leading `v` is stripped), or `\"unknown\"` when no VERSION is on the
   classpath."
  ([] (kimun-version {}))
  ([{:keys [version]}]
   (let [v (or (when version (str/replace (str version) #"^v" ""))
               (try (some-> (io/resource "VERSION") slurp str/trim not-empty)
                    (catch #?(:clj Exception :cljs :default) _ nil)))]
     (or v "unknown"))))

(defn- bb-executable
  "Path of the babashka executable running this process, or nil: the first
   argument of `/proc/self/cmdline` (Linux) when it is a path that exists,
   else `bb` resolved on PATH. A bare `bb` argv0 (a PATH invocation) has no
   parent directory, which used to make the bundle candidate a relative
   `../lib/…` that resolved against the caller's cwd."
  []
  (let [cmdline #?(:clj (try (let [cmd (slurp "/proc/self/cmdline")
                                   s (subs cmd 0 (max 0 (str/index-of cmd "\u0000")))]
                               (when-not (str/blank? s) s))
                             (catch Exception _ nil))
                       :cljs nil)
        which (some-> (fs/which "bb") str)]
    (if (and cmdline (str/includes? cmdline "/") (fs/exists? cmdline))
      cmdline
      which)))

(defn- repo-root
  "Best guess of the repository root: the directory of `bb.edn` when babashka
   resolved one, else the working directory."
  []
  (let [cfg (System/getProperty "babashka.config")]
    (if (str/blank? cfg) (System/getProperty "user.dir") (str (fs/parent cfg)))))

(defn- home-dir
  "User home for the cache lookup: `:home` of `opts`, else the `HOME` of the
   effective environment, else the `user.home` property."
  [{:keys [home env]}]
  (let [env (or env (System/getenv))]
    (or (when home (str home))
        (not-empty (get env "HOME"))
        (not-empty (System/getProperty "user.home")))))

(defn cache-pod-path
  "Path of the pod in the user cache (lookup step b):
   `~/.kimun/pods/<kimun-version>/<platform>/<exe>`. `opts` may override with
   `:home`, `:version`, `:platform` or an explicit `:cache-root` directory
   (the directory that receives the pod; used by tests and embedders)."
  ([] (cache-pod-path {}))
  ([opts]
   (let [platform (pod-platform opts)
         exe (exe-name-for platform)]
     (cond
       (:cache-root opts) (str (fs/path (str (:cache-root opts)) exe))
       ;; a versioned cache needs both a version and a platform to be a path
       ;; at all; without a known platform there is no cache entry to look at
       (and platform (home-dir opts))
       (str (fs/path (home-dir opts) ".kimun" "pods" (kimun-version opts) platform exe))
       :else nil))))

(defn lookup-pod
  "Every place the pod is looked for, in lookup order, as
   `[{:source :path :exists?}]`: `:env` (`$KIMUN_POD`), `:cache`
   (`~/.kimun/pods/<version>/<platform>/…`), `:dev`
   (`pods/treesitter/target/release/…` in this checkout) and `:bundle`
   (`<dir of bb>/../lib/…`). Steps that cannot be formed (no `KIMUN_POD`, no
   known platform/home, no `bb`) are omitted. `opts` injects the pieces for
   tests: `:env` (map), `:home`, `:version`, `:platform`, `:root`, `:bb`,
   `:cache-root`."
  ([] (lookup-pod {}))
  ([{:keys [env root bb] :as opts}]
   (let [env (or env (System/getenv))
         env-val (not-empty (get env "KIMUN_POD"))
         platform (pod-platform opts)
         exe (exe-name-for platform)
         root' (or root (repo-root))
         bb' (if (contains? opts :bb) bb (bb-executable))
         entries [(when env-val {:source :env :path env-val})
                  (when-let [p (cache-pod-path opts)] {:source :cache :path p})
                  (when root' {:source :dev :path (str (fs/path root' "pods" "treesitter" "target" "release" exe))})
                  (when (not-empty bb') {:source :bundle :path (str (fs/normalize (fs/path (fs/parent bb') ".." "lib" exe)))})]]
     (vec (map #(assoc % :exists? (boolean (and (:path %) (fs/exists? (:path %)))))
               (filter some? entries))))))

(defn resolved-pod
  "The pod the lookup resolves: `{:path :source :candidates :version
   :platform}`, where `:path`/`:source` are nil when no candidate exists and
   `:candidates` is `lookup-pod` (every place looked, with `:exists?`)."
  ([] (resolved-pod {}))
  ([opts]
   (let [candidates (lookup-pod opts)
         hit (first (filter :exists? candidates))]
     {:path (:path hit)
      :source (:source hit)
      :found? (boolean hit)
      :candidates candidates
      :version (kimun-version opts)
      :platform (pod-platform opts)})))

(defn pod-file
  "Existing path of the tree-sitter pod executable in this environment, or nil
   when none is installed, following `lookup-pod`'s order: `KIMUN_POD` →
   user cache → development build → bundle `lib/`."
  ([] (pod-file {}))
  ([opts]
   (:path (resolved-pod opts))))

(defn install-hint
  "How to get the pod when the lookup found none."
  []
  "run `kimun pod install` or point KIMUN_POD at the pod executable (in a kimun checkout: run `bb pod`)")

(defn missing-pod-message
  "Message naming every place the lookup looked and the install command."
  ([] (missing-pod-message {}))
  ([opts]
   (let [candidates (lookup-pod opts)]
     (str "Markdown is read only with the tree-sitter pod, and it is not available"
          (when (seq candidates)
            (str " (looked for: "
                 (str/join "; " (map #(str (name (:source %)) (when-not (:exists? %) " (missing)") " " (:path %)) candidates))
                 ")"))
          ": " (install-hint)))))

(defn unavailable-data
  "The `:data` of a parser-unavailable error: the pod it resolved (nil), every
   place it looked, and how to install one."
  ([] (unavailable-data {}))
  ([opts]
   (let [r (resolved-pod opts)]
     {:pod (:path r)
      :source (:source r)
      :looked (:candidates r)
      :hint (install-hint)})))

(defn sha256-file
  "Lower-case hex SHA-256 of the file at `f`."
  [f]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")]
    (with-open [in (io/input-stream (fs/file f))]
      (let [buf (byte-array 65536)]
        (loop [] (let [n (.read in buf)] (when (pos? n) (.update md buf 0 n) (recur))))))
    (str/join (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- bundle-asset
  "Release bundle asset name of `version` for `platform`."
  [version platform]
  (str "kimun-" version "-" platform (if (str/starts-with? platform "windows") ".zip" ".tar.gz")))

(defn- release-url
  "Download URL of `asset` in the GitHub release `v<version>` of `repo`."
  [repo version asset]
  (str "https://github.com/" repo "/releases/download/v" version "/" asset))

(defn- default-fetcher
  "The network fetcher of `install-pod!`: `(fn [asset dest] …)` downloads
   `asset` of release `v<version>` of `repo` with `gh` when present, else
   `curl -fL`; when `gh` is present but fails (e.g. unauthenticated), `curl`
   is tried before giving up. Throws (`:pod/download-failed`) on failure."
  [repo version]
  (fn [asset dest]
    (let [dest (str dest)
          url (release-url repo version asset)
          parent (str (fs/parent dest))
          curl (fn [] (process/shell {:continue true :out :string :err :string}
                                     "curl" "-fL" "--retry" "3" "-o" dest url))
          gh-result (when-let [gh (fs/which "gh")]
                      (process/shell {:continue true :out :string :err :string}
                                     (str gh) "release" "download" (str "v" version)
                                     "--repo" repo "--pattern" asset "--dir" parent "--clobber"))
          r (if (and gh-result (zero? (:exit gh-result)) (fs/exists? dest))
              gh-result
              (curl))]
      (when-not (zero? (:exit r))
        (err/raise :pod/download-failed
                   (str "could not download " asset " from " url ": "
                        (or (not-empty (str/trim (str (:err r)))) (not-empty (str/trim (str (:out r)))) (str "exit " (:exit r))))
                   {:asset asset :url url :exit (:exit r)}))
        ;; `gh --pattern` writes into --dir under the asset name; curl already
        ;; wrote to dest. Both leave the file at dest.
        (when-not (fs/exists? dest)
          (err/raise :pod/download-failed
                     (str "download of " asset " produced no file at " dest)
                     {:asset asset :url url})))))

(defn- fetcher-for
  "The fetcher of `install-pod!`: `:fetcher` of `opts`, else one copying from
   the local `:release-dir` (offline tests and mirrors), else the network
   default."
  [opts repo version]
  (cond
    (:fetcher opts) (:fetcher opts)
    (:release-dir opts) (let [dir (str (:release-dir opts))]
                          (fn [asset dest]
                            (let [src (fs/path dir asset)]
                              (when-not (fs/exists? src)
                                (err/raise :pod/download-failed
                                           (str "no such asset in the release dir: " src)
                                           {:asset asset :path (str src)}))
                              (fs/create-dirs (fs/parent dest))
                              (fs/copy src dest {:replace-existing true}))))
    :else (default-fetcher repo version)))

(defn- expected-sha256
  "The SHA256SUMS line of `asset` (`\"<sha>  <asset>\"`), or nil."
  [sums-text asset]
  (some (fn [line]
          (let [[sha name] (str/split (str/trim line) #"\s+" 2)]
            (when (= asset name) sha)))
        (str/split-lines (or sums-text ""))))

(defn- extract-bundle!
  "Extracts `archive` (tar.gz, or zip on windows) into `dir`."
  [archive dir platform]
  (fs/create-dirs dir)
  (let [r (if (str/starts-with? platform "windows")
            (try (fs/unzip (str archive) (str dir) {:replace-existing true}) {:exit 0}
                 (catch #?(:clj Exception :cljs :default) e {:exit 1 :err (ex-message e)}))
            (process/shell {:continue true :out :string :err :string}
                           "tar" "-xzf" (str archive) "-C" (str dir)))]
    (when-not (zero? (:exit r))
      (err/raise :pod/verify-failed
                 (str "could not extract the release bundle " (str archive) ": "
                      (or (not-empty (str/trim (str (:err r)))) (str "exit " (:exit r))))
                 {:asset (str (fs/file-name archive))}))))

(defn install-pod!
  "Installs the tree-sitter pod of release `v<version>` for `platform` into
   the user cache (`cache-pod-path`), and returns
   `{:path :version :platform :sha256 :asset}`.

   Downloads the bundle `kimun-<version>-<platform>` and the release
   `SHA256SUMS` from `jpcosec/kimun` on GitHub (`gh` when present, else
   `curl`; `:repo` overrides the slug), verifies the bundle against
   `SHA256SUMS`, extracts it in a temporary directory, verifies the extracted
   pod's sha256 against the bundle `MANIFEST.edn` (`:pod :sha256`), and only
   then installs the pod (executable) at the cache path. Nothing is installed
   when a verification fails.

   `opts`: `:version` (default this kimun's), `:platform` (default this
   machine's), `:home` / `:cache-root` (the destination), `:repo`,
   `:fetcher` — `(fn [asset dest] …)` replacing the network download (tests,
   mirrors; throws to fail) — or `:release-dir`, a local directory holding
   the assets. Failures are typed: `:pod/usage` (6), `:pod/download-failed`
   (7), `:pod/unsupported-platform` (7), `:pod/verify-failed` (3)."
  ([] (install-pod! {}))
  ([{:keys [repo] :or {repo "jpcosec/kimun"} :as opts}]
   (let [version (kimun-version opts)
         platform (pod-platform opts)
         exe (exe-name-for platform)
         asset (bundle-asset version platform)]
     (when (or (str/blank? version) (= "unknown" version) (when (:version opts) (str/blank? (str (:version opts)))))
       (err/raise :pod/usage
                  "a release version is needed: pass {:version \"2.0.0-alpha.2\"} or run from a kimun checkout with resources/VERSION"
                  {:version (:version opts)}))
     (when-not (contains? known-platforms platform)
       (err/raise :pod/unsupported-platform
                  (str "no tree-sitter pod is published for platform " (pr-str platform)
                       "; known platforms: " (str/join ", " (sort known-platforms)))
                  {:platform platform}))
     (let [dest (cache-pod-path (assoc opts :version version :platform platform))
           _ (when-not dest
               (err/raise :pod/usage
                          "no cache destination: pass :home or :cache-root (or run where user.home/HOME is set)"
                          {:version version :platform platform}))
           fetch! (fetcher-for opts repo version)
           tmp (str (fs/create-temp-dir {:prefix "kimun-pod-"}))]
       (try
         (let [archive (fs/path tmp asset)
               sums (fs/path tmp "SHA256SUMS")]
           (fetch! asset (str archive))
           (fetch! "SHA256SUMS" (str sums))
           (when-not (fs/exists? archive)
             (err/raise :pod/download-failed (str "download produced no bundle at " archive) {:asset asset}))
           (when-not (fs/exists? sums)
             (err/raise :pod/download-failed (str "download produced no SHA256SUMS at " sums) {:asset "SHA256SUMS"}))
           (let [expected (expected-sha256 (slurp (str sums)) asset)]
             (when-not expected
               (err/raise :pod/verify-failed
                          (str "SHA256SUMS does not list " asset ": the release cannot be verified")
                          {:asset asset}))
             (let [actual (sha256-file archive)]
               (when-not (= expected actual)
                 (err/raise :pod/verify-failed
                            (str "sha256 mismatch for " asset ": SHA256SUMS says " expected ", the download hashes " actual)
                            {:asset asset :expected expected :actual actual}))))
           (let [extract (fs/path tmp "extract")]
             (extract-bundle! archive extract platform)
             (let [pod (first (fs/glob extract (str "**/lib/" exe)))
                   manifest-file (first (fs/glob extract "**/MANIFEST.edn"))]
               (when-not pod
                 (err/raise :pod/verify-failed
                            (str "the bundle contains no lib/" exe ": nothing to install")
                            {:asset asset}))
               (when-not manifest-file
                 (err/raise :pod/verify-failed
                            (str "the bundle contains no MANIFEST.edn: the pod cannot be verified")
                            {:asset asset}))
               (let [manifest (try (edn/read-string (slurp (str manifest-file)))
                                   (catch #?(:clj Exception :cljs :default) e
                                     (err/raise :pod/verify-failed
                                                (str "MANIFEST.edn is not readable EDN: " (ex-message e))
                                                {:asset asset})))
                     expected (get-in manifest [:pod :sha256])
                     actual (sha256-file pod)]
                 (when-not expected
                   (err/raise :pod/verify-failed
                              (str "MANIFEST.edn records no pod sha256 (:pod is " (pr-str (:pod manifest)) "): the pod cannot be verified")
                              {:asset asset :manifest (str manifest-file)}))
                 (when-not (= expected actual)
                   (err/raise :pod/verify-failed
                              (str "sha256 mismatch for the bundled pod: MANIFEST.edn says " expected ", lib/" exe " hashes " actual)
                              {:asset asset :expected expected :actual actual}))
                 (fs/create-dirs (fs/parent dest))
                 (fs/copy pod dest {:replace-existing true})
                 (try (fs/set-posix-file-permissions dest "rwxr-xr-x") (catch #?(:clj Exception :cljs :default) _ nil))
                 {:path dest :version version :platform platform :sha256 actual :asset asset}))))
         (finally
           (fs/delete-tree tmp)))))))

(def ^:private pod
  (delay
    (when-let [f (pod-file)]
      (try
        (let [loaded (pods/load-pod f)
              id (:pod/id loaded)
              ns (symbol (if (string? id) id (str id)))]
          (require ns)
          {:ns ns :vars (ns-publics ns)})
        (catch Throwable _ nil)))))

(defn available?
  "True when the tree-sitter pod is discoverable and loaded. Loads it on first
   call (one pod process per Babashka process)."
  []
  (some? @pod))

(defn- call
  "Calls pod var `name` with `args` using the loaded pod; throws when the pod
   is not available so callers can fall back before reaching here."
  [name & args]
  (if-let [vars (:vars @pod)]
    (if-let [f (get vars (symbol name))]
      (apply f args)
      (throw (ex-info (str "tree-sitter pod has no var " name) {:var name})))
    (throw (ex-info (missing-pod-message)
                    (merge {:pod (pod-file)} (unavailable-data))))))

(defn version
  "`{:pod :version :tree_sitter :languages}` as reported by the pod."
  []
  (call "version"))

(defn blocks
  "Flat top-level Markdown block list, each
   `{:type :start_byte :end_byte :start_point :end_point}`: the pod segmentation
   without children or text (R2 §2 — never materialize the full CST here)."
  [text]
  (call "blocks" text))

(defn parse-block
  "Markdown **block** CST of `text` as `[root]`, no inline nodes."
  [text]
  (call "parse-block" text))

(defn parse-lang
  "CST of `text` as `[root]` under `language` (`\"markdown\"`,
   `\"markdown-inline\"`, `\"python\"`, `\"clojure\"`, `\"javascript\"`, `\"typescript\"`,
   `\"tsx\"` or `\"sql\"`): the pod's generic
   `parse-lang`, the entry point of the code-anchor adapters."
  [text language]
  (call "parse-lang" text language))

(defn with-final-newline
  "The text the pod's block grammar needs: a final newline. Without it an
   ATX-only document parses to an ERROR root (R2 §6)."
  [text]
  (if (str/ends-with? text "\n") text (str text "\n")))

(defn source-lines
  "Lines of `text` as the pod numbers them: internal blank lines kept, the empty
   line the trailing newline would add dropped (the convention of
   `kimun.lib.markdown.lines/split`)."
  [text]
  (let [raw (str/split text #"\n" -1)
        raw (if (str/ends-with? text "\n") (vec (butlast raw)) (vec raw))]
    (if (= text "") [] raw)))

(defn block-span
  "`[start-line end-line)` of a pod block: start/end point rows, end exclusive
   (an end column other than 0 belongs to the last line)."
  [node]
  (let [[sr _] (:start_point node)
        [er ec] (:end_point node)]
    [(long sr) (long (if (zero? ec) er (inc er)))]))
