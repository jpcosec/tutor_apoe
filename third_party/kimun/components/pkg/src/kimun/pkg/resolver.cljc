(ns kimun.pkg.resolver
  "Multi-origin package discovery, ring monotonicity enforcement, SCC-aware
   topological ordering (strictly Ring 1 -> 2 -> 3 -> 4), and SHA-256 entry
   verification (`docs/v2/drafts/diseno-anillos-templates-y-paquetes.md` §3)."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.set :as set]
            [clojure.string :as str]
            [kimun.pkg.governance :as governance]
            [kimun.pkg.manifest :as manifest]))

(defn- read-bundled-sources
  "Reads `resources/kimun/vocab/sources.edn` from `root` on disk or classpath."
  [root]
  (let [p (when root (fs/path root "resources/kimun/vocab/sources.edn"))]
    (cond
      (and p (fs/regular-file? p))
      (edn/read-string (slurp (str p)))

      :else
      (when-let [res (io/resource "kimun/vocab/sources.edn")]
        (edn/read-string (slurp res))))))

(defn- load-manifest-text
  "Loads and parses a `pkg.edn` string `txt`, attaching `:origin` and
   `:manifest-path`. Returns `{:manifest map}` or `{:finding map}`."
  [txt origin manifest-path]
  (let [res (manifest/read-manifest txt)]
    (if-let [err (:error res)]
      {:finding (assoc err :origin origin :manifest-path manifest-path)}
      {:manifest (assoc (:ok res) :origin origin :manifest-path manifest-path)})))

(defn discover-bundled
  "Discovers bundled Ring 1 vocabulary packages listed in
   `resources/kimun/vocab/sources.edn`. Returns `{:manifests [...] :findings [...]}`."
  [root]
  (if-let [sources (read-bundled-sources root)]
    (reduce
     (fn [acc k]
       (let [prefix (name k)
             rel (str "kimun/vocab/packages/" prefix "/pkg.edn")
             disk-path (when root (fs/path root "resources" rel))
             txt (cond
                   (and disk-path (fs/regular-file? disk-path)) (slurp (str disk-path))
                   :else (when-let [res (io/resource rel)] (slurp res)))
             mpath (if (and disk-path (fs/regular-file? disk-path))
                     (str "resources/" rel)
                     rel)]
         (if-not txt
           (update acc :findings conj
                   {:code :pkg/missing-bundled-manifest
                    :pkg (symbol "vocab" prefix)
                    :origin :bundled
                    :manifest-path mpath
                    :message (str "missing bundled pkg.edn for vocab/" prefix " at " mpath)})
           (let [{:keys [manifest finding]} (load-manifest-text txt :bundled mpath)]
             (if finding
               (update acc :findings conj finding)
               (update acc :manifests conj manifest))))))
     {:manifests [] :findings []}
     (sort-by name (keys sources)))
    {:manifests [] :findings []}))

(defn discover-project
  "Discovers project-local packages under `<root>/kimun/packages/*/pkg.edn`.
   Returns `{:manifests [...] :findings [...]}`."
  [root]
  (let [pkg-dir (when root (fs/path root "kimun/packages"))]
    (if-not (and pkg-dir (fs/directory? pkg-dir))
      {:manifests [] :findings []}
      (let [files (->> (fs/glob pkg-dir "**/pkg.edn")
                       (sort-by str))]
        (reduce
         (fn [acc f]
           (let [rel (str/replace (str (fs/relativize (fs/absolutize root) (fs/absolutize f))) "\\" "/")
                 {:keys [manifest finding]} (load-manifest-text (slurp (str f)) :project rel)]
             (if finding
               (update acc :findings conj finding)
               (update acc :manifests conj manifest))))
         {:manifests [] :findings []}
         files)))))

(defn- lock-entries
  "Normalizes the structure of `kimun.lock.edn` (`[...]` or `{:packages [...]}`)."
  [parsed]
  (cond
    (vector? parsed) {:ok parsed}
    (and (map? parsed) (vector? (:packages parsed))) {:ok (:packages parsed)}
    :else {:error "kimun.lock.edn must be a vector or {:packages [...]}"}))

(defn- resolve-lock-manifest-path
  "Resolves lock entry `:path` relative to `root` to its `pkg.edn` file path."
  [root entry-path]
  (let [p (fs/path root (str entry-path))]
    (if (= "pkg.edn" (str (fs/file-name p)))
      p
      (fs/path p "pkg.edn"))))

(defn discover-locked
  "Discovers externally pinned packages from `<root>/kimun.lock.edn` (if present),
   verifying lock `:id` and `:sha256` against each target `pkg.edn`. Returns
   `{:manifests [...] :findings [...]}`."
  [root]
  (let [lock-path (when root (fs/path root "kimun.lock.edn"))]
    (if-not (and lock-path (fs/regular-file? lock-path))
      {:manifests [] :findings []}
      (let [parsed (try {:ok (edn/read-string (slurp (str lock-path)))}
                        (catch Exception ex {:parse-error (or (.getMessage ex) (str ex))}))
            norm (if (:parse-error parsed)
                   {:error (:parse-error parsed)}
                   (lock-entries (:ok parsed)))]
        (if-let [msg (:error norm)]
          {:manifests []
           :findings [{:code :pkg/invalid-lock
                       :pkg nil
                       :origin :locked
                       :manifest-path "kimun.lock.edn"
                       :message (str "invalid kimun.lock.edn: " msg)}]}
          (reduce
           (fn [acc entry]
             (if-not (and (map? entry) (symbol? (:id entry)) (string? (:path entry)))
               (update acc :findings conj
                       {:code :pkg/invalid-lock
                        :pkg (:id entry)
                        :origin :locked
                        :manifest-path "kimun.lock.edn"
                        :message (str "invalid kimun.lock.edn entry: " (pr-str entry))})
               (let [mpath (resolve-lock-manifest-path root (:path entry))
                     manifest-rel (let [nm (fs/normalize (fs/absolutize mpath))
                                        nr (when root (fs/normalize (fs/absolutize root)))]
                                    (str/replace (str (if (and nr (fs/starts-with? nm nr))
                                                        (fs/relativize nr nm)
                                                        nm))
                                                 "\\" "/"))]
                 (if-not (fs/regular-file? mpath)
                   (update acc :findings conj
                           {:code :pkg/lock-missing
                            :pkg (:id entry)
                            :origin :locked
                            :manifest-path manifest-rel
                            :message (str "locked package manifest not found at " mpath)})
                   (let [{:keys [manifest finding]} (load-manifest-text (slurp (str mpath)) :locked manifest-rel)]
                     (if finding
                       (update acc :findings conj finding)
                       (let [id-err (when (not= (:id entry) (:id manifest))
                                      {:code :pkg/lock-id-mismatch
                                       :pkg (:id entry)
                                       :origin :locked
                                       :manifest-path manifest-rel
                                       :message (str "lock :id " (:id entry) " does not match manifest :id " (:id manifest))})
                             sha-err (when (and (:sha256 entry)
                                                (not= (:sha256 entry) (:sha256 manifest)))
                                       {:code :pkg/lock-sha256-mismatch
                                        :pkg (:id manifest)
                                        :origin :locked
                                        :manifest-path manifest-rel
                                        :expected (:sha256 entry)
                                        :actual (:sha256 manifest)
                                        :message (str "lock sha256 mismatch for " (:id manifest))})
                             acc' (cond-> acc
                                    id-err (update :findings conj id-err)
                                    sha-err (update :findings conj sha-err))]
                         (update acc' :manifests conj manifest))))))))
           {:manifests [] :findings []}
           (:ok norm)))))))

(defn discover-all
  "Discovers packages across all three explicit origins (`:bundled`, `:project`,
   `:locked`) under `root`. Returns `{:manifests [...] :findings [...]}`."
  [root]
  (let [b (discover-bundled root)
        p (discover-project root)
        l (discover-locked root)]
    {:manifests (vec (concat (:manifests b) (:manifests p) (:manifests l)))
     :findings (vec (concat (:findings b) (:findings p) (:findings l)))}))

(defn- tarjan-sccs
  "Computes strongly connected components of directed graph `adj` (`node -> seq of nodes`)
   over `nodes` using Tarjan's algorithm."
  [nodes adj]
  (let [state (atom {:index 0 :stack [] :on-stack #{} :indices {} :low {} :sccs []})]
    (letfn [(strongconnect [v]
              (let [idx (:index @state)]
                (swap! state #(-> %
                                  (assoc-in [:indices v] idx)
                                  (assoc-in [:low v] idx)
                                  (update :index inc)
                                  (update :stack conj v)
                                  (update :on-stack conj v))))
              (doseq [w (get adj v [])]
                (let [s @state]
                  (cond
                    (not (contains? (:indices s) w))
                    (do (strongconnect w)
                        (let [lw (get-in @state [:low w])
                              lv (get-in @state [:low v])]
                          (when (< lw lv)
                            (swap! state assoc-in [:low v] lw))))

                    (contains? (:on-stack s) w)
                    (let [iw (get-in @state [:indices w])
                          lv (get-in @state [:low v])]
                      (when (< iw lv)
                        (swap! state assoc-in [:low v] iw))))))
              (when (= (get-in @state [:low v]) (get-in @state [:indices v]))
                (loop [comp []]
                  (let [w (peek (:stack @state))]
                    (swap! state #(-> %
                                      (update :stack pop)
                                      (update :on-stack disj w)))
                    (let [comp' (conj comp w)]
                      (if (= w v)
                        (swap! state update :sccs conj comp')
                        (recur comp')))))))]
      (doseq [v (sort-by str nodes)]
        (when-not (contains? (:indices @state) v)
          (strongconnect v)))
      (:sccs @state))))

(defn- order-ring-manifests
  "Orders manifests belonging to `ring` topologically using `by-id` and `scc-of-id`."
  [ring by-id scc-of-id]
  (let [ring-ids (->> (vals by-id)
                      (filter #(= ring (:ring %)))
                      (map :id)
                      set)
        sccs (->> ring-ids (map scc-of-id) distinct (sort-by (comp str first)) vec)
        deps-of (into {}
                      (map (fn [scc]
                             [scc (->> scc
                                       (mapcat #(keys (get-in by-id [% :requires])))
                                       (filter ring-ids)
                                       (map scc-of-id)
                                       (remove #(= % scc))
                                       set)]))
                      sccs)
        rdeps-of (reduce (fn [acc [scc deps]]
                           (reduce (fn [a d] (update a d (fnil conj #{}) scc)) acc deps))
                         {}
                         deps-of)
        init-deg (into {} (map (fn [scc] [scc (count (get deps-of scc))])) sccs)
        init-ready (into (sorted-set-by #(compare (str (first %1)) (str (first %2))))
                         (filter #(zero? (get init-deg %)) sccs))]
    (loop [ready init-ready
           deg init-deg
           ordered []]
      (if (empty? ready)
        (let [seen (set ordered)
              leftover (remove seen sccs)]
          (mapv by-id (mapcat identity (concat ordered leftover))))
        (let [curr (first ready)
              ready' (disj ready curr)
              [deg' ready'']
              (reduce (fn [[d r] dep-scc]
                        (let [n (dec (get d dep-scc 0))
                              d' (assoc d dep-scc n)]
                          [d' (if (zero? n) (conj r dep-scc) r)]))
                      [deg ready']
                      (get rdeps-of curr))]
          (recur ready'' deg' (conj ordered curr)))))))

(defn resolve-packages
  "Validates manifests, enforces ring monotonicity (`dep-ring <= pkg-ring`),
   detects missing dependencies and forbidden cycles (allowing mutual Ring 1
   vocabulary groups in `:mutual-ring1`), and returns deterministic load order
   strictly by ring `1 -> 2 -> 3 -> 4`."
  [manifests]
  (let [validation-findings (vec (mapcat manifest/validate-manifest manifests))
        [by-id dup-findings]
        (reduce (fn [[acc dups] m]
                  (let [id (:id m)]
                    (if (and (symbol? id) (some? (namespace id)))
                      (if-let [existing (get acc id)]
                        (let [h1 (or (:sha256 existing) (:source-sha256 existing))
                              h2 (or (:sha256 m) (:source-sha256 m))]
                          (if (and (:iri existing) h1
                                   (= [(:id existing) (:iri existing) h1]
                                      [(:id m) (:iri m) h2]))
                            [acc dups]
                            [acc (conj dups {:code :pkg/duplicate-id
                                             :pkg id
                                             :message (str "duplicate package `:id` " id)})]))
                        [(assoc acc id m) dups])
                      [acc dups])))
                [{} []]
                manifests)
        ids (set (keys by-id))
        dep-findings
        (vec
         (for [id (sort-by str ids)
               :let [m (get by-id id)
                     pkg-ring (:ring m)]
               [dep _ver] (sort-by (comp str key) (:requires m))
               :let [dep-m (get by-id dep)]
               finding
               (cond
                 (= id dep)
                 [{:code :pkg/cycle
                   :pkg id
                   :cycle [id]
                   :message (str "package " id " cannot require itself")}]

                 (nil? dep-m)
                 [{:code :pkg/missing-dependency
                   :pkg id
                   :requires dep
                   :message (str "package " id " requires unknown package " dep)}]

                 (and (contains? manifest/valid-rings pkg-ring)
                      (contains? manifest/valid-rings (:ring dep-m))
                      (> (:ring dep-m) pkg-ring))
                 [{:code :pkg/ring-violation
                   :pkg id
                   :requires dep
                   :pkg-ring pkg-ring
                   :dep-ring (:ring dep-m)
                   :message (str "ring violation: " id " (Ring " pkg-ring
                                 ") cannot require " dep " (Ring " (:ring dep-m) ")")}]

                 :else nil)]
           finding))
        ;; Build adjacency over known packages respecting ring <= pkg-ring for SCC detection
        adj (into {}
                  (map (fn [id]
                         (let [m (get by-id id)
                               pr (:ring m)
                               deps (->> (keys (:requires m))
                                         (filter ids)
                                         (remove #(= % id))
                                         (filter #(or (not (number? pr))
                                                      (not (number? (:ring (get by-id %))))
                                                      (<= (:ring (get by-id %)) pr)))
                                         (sort-by str)
                                         vec)]
                           [id deps])))
                  ids)
        sccs (tarjan-sccs ids adj)
        sorted-sccs (mapv #(vec (sort-by str %)) sccs)
        scc-of-id (into {} (for [scc sorted-sccs id scc] [id scc]))
        mutual-ring1 (->> sorted-sccs
                          (filter #(and (> (count %) 1)
                                        (every? (fn [id] (= 1 (:ring (get by-id id)))) %)))
                          (sort-by (comp str first))
                          vec)
        cycle-findings (->> sorted-sccs
                            (filter #(and (> (count %) 1)
                                          (not (every? (fn [id] (= 1 (:ring (get by-id id)))) %))))
                            (sort-by (comp str first))
                            (mapv (fn [scc]
                                    {:code :pkg/cycle
                                     :pkg (first scc)
                                     :cycle scc
                                     :message (str "dependency cycle outside Ring 1: " (str/join " <-> " scc))})))
        by-ring (into {}
                      (map (fn [r] [r (order-ring-manifests r by-id scc-of-id)]))
                      [1 2 3 4])
        order (vec (mapcat #(get by-ring %) [1 2 3 4]))
        all-findings (vec (concat validation-findings dup-findings dep-findings cycle-findings))]
    {:ok (empty? all-findings)
     :order order
     :by-ring by-ring
     :mutual-ring1 mutual-ring1
     :findings all-findings}))

(defn- entry-sha256
  "Computes SHA-256 of package `:entry` relative to `root` or `:manifest-path`,
   or on classpath when `:bundled`. Returns `{:sha256 s}` or `{:missing path}`."
  [root {:keys [entry origin manifest-path]}]
  (let [candidates (cond-> []
                     (and root entry (= :bundled origin)) (conj (fs/path root "resources" entry))
                     (and root entry manifest-path)
                     (conj (fs/path (fs/parent (fs/path root manifest-path)) entry))
                     (and root entry) (conj (fs/path root entry)))
        found-file (first (filter fs/regular-file? candidates))]
    (cond
      found-file {:sha256 (manifest/sha256-file found-file)}
      (and (= :bundled origin) entry (io/resource entry))
      (with-open [in (io/input-stream (io/resource entry))]
        {:sha256 (manifest/sha256-bytes (.readAllBytes in))})
      :else {:missing (str (or (first candidates) entry))})))

(defn verify-entry-hashes
  "Checks that every manifest declaring `:entry` + `:sha256` resolves to an existing
   entry file whose SHA-256 matches `:sha256`."
  [root manifests]
  (vec
   (for [m manifests
         :when (:entry m)
         :let [res (entry-sha256 root m)]
         finding
         (cond
           (:missing res)
           [{:code :pkg/missing-entry
             :pkg (:id m)
             :entry (:entry m)
             :message (str "package " (:id m) " entry not found at " (:missing res))}]

           (and (:sha256 m) (not= (:sha256 m) (:sha256 res)))
           [{:code :pkg/sha256-mismatch
             :pkg (:id m)
             :entry (:entry m)
             :expected (:sha256 m)
             :actual (:sha256 res)
             :message (str "package " (:id m) " entry SHA-256 mismatch for " (:entry m))}]

           :else nil)]
     finding)))

(defn- public-pkg-summary
  "Compact package descriptor returned by `check-project` and `pkg list`."
  [m]
  (cond-> {:id (:id m)
           :ring (:ring m)
           :version (:version m)
           :origin (:origin m)
           :manifest-path (:manifest-path m)}
    (:default-prefix m) (assoc :default-prefix (:default-prefix m))
    (:iri m) (assoc :iri (:iri m))
    (:entry m) (assoc :entry (:entry m))
    (:quarantine? m) (assoc :quarantine? true :retire-when (:retire-when m))
    (:governance m) (assoc :governance (:governance m))
    (:sha256 m) (assoc :sha256 (:sha256 m))))

(defn check-iri-kind-conflicts
  "Pure detector for Ring 1 ontology term conflicts: rejects ONLY when two distinct
   packages claim the exact same `:iri` and define the same local relation with
   incompatible concrete `:kind` values (`:object` vs `:datatype` or `:annotation`,
   treating missing or `:property` as wildcard compatible). Sharing `:default-prefix`
   under different `:iri` produces zero findings."
  [pkg-rel-specs]
  (let [concrete-kinds #{:object :datatype :annotation}
        entries (for [{:keys [pkg iri relations]} pkg-rel-specs
                      :when (and pkg iri)
                      [local spec] relations
                      :let [k (or (:kind spec) (when (keyword? spec) spec) :property)]
                      :when (contains? concrete-kinds k)]
                  {:iri (str iri) :local (str local) :pkg pkg :kind k})]
    (vec
     (for [[[iri local] group] (sort-by key (group-by (juxt :iri :local) entries))
           :let [distinct-pkgs (vec (sort-by str (distinct (map :pkg group))))
                 distinct-kinds (vec (sort-by str (distinct (map :kind group))))]
           :when (and (> (count distinct-pkgs) 1)
                      (> (count distinct-kinds) 1))]
       {:code :pkg/incompatible-kind
        :iri iri
        :local local
        :packages distinct-pkgs
        :kinds distinct-kinds
        :message (str "incompatible `:kind` " (str/join " vs " distinct-kinds)
                      " for `" local "` under identical IRI `" iri
                      "` across packages " (str/join ", " distinct-pkgs))}))))

(defn check-project
  "Discovers, resolves, and verifies all packages for project `root`.
   Optional `opts`: `{:ring <1|2|3|4>}` filters the returned `:packages` summary
   while still checking full dependency closure."
  ([root] (check-project root {}))
  ([root opts]
   (let [ring-filter (:ring opts)
         _ (when (and (some? ring-filter) (not (contains? manifest/valid-rings ring-filter)))
             (throw (ex-info (str "invalid ring filter " (pr-str ring-filter) "; expected 1, 2, 3, or 4")
                             {:ring ring-filter})))
         {:keys [manifests findings]} (discover-all root)
         resolved (resolve-packages manifests)
         entry-findings (verify-entry-hashes root manifests)
         gov-res (governance/verify-governance root manifests)
         all-findings (vec (concat findings (:findings resolved) entry-findings (:findings gov-res)))
         ordered-all (:order resolved)
         filtered (if ring-filter
                    (filterv #(= ring-filter (:ring %)) ordered-all)
                    ordered-all)
         by-ring-counts (into {} (map (fn [r] [r (count (get-in resolved [:by-ring r]))])) [1 2 3 4])
         by-origin-counts (frequencies (map :origin manifests))]
     {:ok (empty? all-findings)
      :checked (count manifests)
      :ring-filter ring-filter
      :by-ring by-ring-counts
      :by-origin {:bundled (get by-origin-counts :bundled 0)
                  :project (get by-origin-counts :project 0)
                  :locked (get by-origin-counts :locked 0)}
      :order (mapv :id filtered)
      :packages (mapv public-pkg-summary filtered)
      :mutual-ring1 (:mutual-ring1 resolved)
      :governance {:lean-projects (:lean-projects gov-res)}
      :findings all-findings})))

(defn locked-clj-entries
  "Returns Ring-ordered `[{:abs path :real path :rel label :pkg-id sym}]` for
   `.clj` entry files pinned via `<root>/kimun.lock.edn` that exist on disk."
  [root]
  (let [{:keys [manifests]} (discover-locked root)
        ordered (sort-by (fn [m] [(long (or (:ring m) 99)) (str (:id m))]) manifests)]
    (first
     (reduce
      (fn [[acc seen] m]
        (let [entry (:entry m)
              mpath (:manifest-path m)]
          (if (and (string? entry) (str/ends-with? entry ".clj") mpath)
            (let [pkg-dir (fs/parent (if (fs/absolute? mpath)
                                       (fs/path mpath)
                                       (fs/path root mpath)))
                  abs (fs/normalize (fs/absolutize (fs/path pkg-dir entry)))]
              (if (fs/regular-file? abs)
                (let [rp (str (fs/real-path abs))]
                  (if (contains? seen rp)
                    [acc seen]
                    [(conj acc {:abs abs
                                :real rp
                                :rel (str "locked:" (:id m) "/" entry)
                                :pkg-id (:id m)})
                     (conj seen rp)]))
                [acc seen]))
            [acc seen])))
      [[] #{}]
      ordered))))
