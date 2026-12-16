(ns kimun.ops.vocab
  "Compiling an RDF vocabulary (Turtle / RDF-XML) to a deterministic `vocab.<p>`
   Clojure context, and checking compiled ones: source sha256 freshness and
   roundtrip isomorphism with categorized losses. Usage errors are `:cli/usage`."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.literal :as literal]
            [kimun.rdf.interface.engine :as engine]
            [kimun.rdf.interface.process :as process]
            [kimun.rdf.interface.turtle :as turtle]
            [kimun.rdf.interface.vocab :as vocab]
            [kimun.session.interface.session :as session]))

(defn- usage!
  "Raises `:cli/usage` for `vocab` `sub`."
  [sub message data]
  (err/raise :cli/usage message (merge {:group "vocab" :subcommand sub} data)))

(defn- require-arg!
  "Positional argument `i` of `args`, or a `:cli/usage` error naming the `what` `sub` needs."
  [args i what sub]
  (or (get args i) (usage! sub (str "`vocab " sub "` needs " what) {})))

(defn- sha256-bytes
  "Lowercase hex SHA-256 of byte array `bs`."
  [bs]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")
        digest (.digest md bs)]
    (apply str (map #(format "%02x" (bit-and % 0xff)) digest))))

(defn- sha256-file
  "Lowercase hex SHA-256 of file `path`."
  [path]
  (sha256-bytes (java.nio.file.Files/readAllBytes (java.nio.file.Paths/get (str path) (make-array String 0)))))

(defn- sha256-str
  "Lowercase hex SHA-256 of UTF-8 string `s`."
  [s]
  (sha256-bytes (.getBytes (str s) "UTF-8")))

(defn- read-manifest
  "Reads `resources/kimun/vocab/sources.edn` from `cwd` (or classpath fallback)."
  [cwd]
  (let [p (fs/path cwd "resources/kimun/vocab/sources.edn")]
    (cond
      (fs/regular-file? p) (edn/read-string (slurp (str p)))
      :else (when-let [u (io/resource "kimun/vocab/sources.edn")]
              (edn/read-string (slurp u))))))

(defn- rel-path
  "Relative slash-normalized path of `target` from `cwd` when inside `cwd`."
  [cwd target]
  (let [base (fs/normalize (fs/absolutize cwd))
        tgt (fs/normalize (fs/absolutize target))]
    (str/replace (str (if (fs/starts-with? tgt base) (fs/relativize base tgt) tgt)) "\\" "/")))

(defn- rdf-format-of
  "Infers `:turtle` or `:xml` from explicit `opt-fmt`, manifest `:format`, or file extension."
  [opt-fmt entry path]
  (cond
    opt-fmt (let [k (keyword (str/lower-case (str opt-fmt)))]
              (if (#{:turtle :xml} k)
                k
                (usage! "compile" (str "unsupported --rdf-format " (pr-str opt-fmt) "; use turtle or xml") {:rdf-format opt-fmt})))
    (:format entry) (:format entry)
    (or (str/ends-with? (str/lower-case (str path)) ".rdf")
        (str/ends-with? (str/lower-case (str path)) ".xml")) :xml
    :else :turtle))

(defn- ns-meta-of
  "Reads the `:iri`, `:source`, `:source-sha256`, `:by`, `:how` metadata from a compiled `vocab.*.clj` string."
  [clj-text]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. (str clj-text)))
        form (edn/read {:eof ::eof
                        :default (fn [tag v] (if-let [f (literal/tag-reader tag)] (f v) v))}
                       rdr)]
    (when (and (seq? form) (= 'ns (first form)))
      (assoc (or (first (filter map? (drop 2 form))) {})
             :ns (str (second form))
             :requires (vec (for [c (drop 2 form)
                                  :when (and (seq? c) (= :require (first c)))
                                  spec (rest c)]
                              (if (vector? spec) (str (first spec)) (str spec))))))))

(defn- scan-compiled-dir
  "Collects `{:vocabs {iri prefix} :relations {rel-iri {:prefix :local :kind}}}`
   from compiled `*.clj` files under `dir` (skipping `exclude-prefix`)."
  [dir manifest exclude-prefix]
  (let [m-vocabs (into {} (keep (fn [[k v]]
                                  (when (:iri v) [(:iri v) (name k)])))
                       manifest)]
    (if-not (fs/directory? dir)
      {:vocabs m-vocabs :relations {}}
      (reduce (fn [acc f]
                (let [stem (first (fs/split-ext (fs/file-name f)))]
                  (if (= stem exclude-prefix)
                    acc
                    (let [txt (slurp (str f))
                          meta-m (ns-meta-of txt)
                          rels (vocab/read-declared-relations txt)]
                      (cond-> (update acc :relations merge rels)
                        (:iri meta-m) (assoc-in [:vocabs (:iri meta-m)] stem))))))
              {:vocabs m-vocabs :relations {}}
              (sort (fs/glob dir "*.clj"))))))

(defn- triples->nt
  "Serializes raw Python `triples` list into N-Triples text for isomorphism checks."
  [triples]
  (let [fmt-term (fn [x]
                   (cond
                     (contains? x :iri) (str "<" (:iri x) ">")
                     (contains? x :bnode) (str "_:" (:bnode x))
                     :else (turtle/nt-term
                            (cond-> {:lex (:literal x)}
                              (:lang x) (assoc :lang (:lang x))
                              (:datatype x) (assoc :datatype (:datatype x))))))]
    (str (str/join "\n"
                   (map (fn [t]
                          (str (fmt-term (:s t)) " " (fmt-term (:p t)) " " (fmt-term (:o t)) " ."))
                        triples))
         "\n")))

(defn- collect-vocab-sources
  "Collects `vocab.<p>` and transitive required `vocab.*` `{:file :text}` entries
   from `vocab-dir` (with classpath fallback)."
  [vocab-dir start-file start-text]
  (loop [seen #{}
         queue [start-file]
         files {start-file {:file start-file :text start-text}}
         out []]
    (if (empty? queue)
      out
      (let [f (first queue)
            q (subvec queue 1)]
        (if (contains? seen f)
          (recur seen q files out)
          (let [entry (get files f)
                reqs (:requires (ns-meta-of (:text entry)))
                [next-files next-q]
                (reduce (fn [[fm q'] req-ctx]
                          (if (str/starts-with? req-ctx "vocab.")
                            (let [rp (subs req-ctx 6)
                                  rf (str "resources/kimun/vocab/" rp ".clj")]
                              (if (contains? fm rf)
                                [fm (conj q' rf)]
                                (let [disk-p (fs/path vocab-dir (str rp ".clj"))
                                      txt (cond
                                            (fs/regular-file? disk-p) (slurp (str disk-p))
                                            :else (when-let [u (io/resource (str "kimun/vocab/" rp ".clj"))]
                                                    (slurp u)))]
                                  (if txt
                                    [(assoc fm rf {:file rf :text txt}) (conj q' rf)]
                                    [fm q']))))
                            [fm q']))
                        [files q]
                        reqs)]
            (recur (conj seen f) next-q next-files (conj out entry))))))))

(defn- check-one
  "Runs freshness (sha256) and roundtrip isomorphism check for compiled vocabulary `p`."
  [cwd vocab-dir manifest en {:keys [vocabs relations]} p]
  (let [clj-path (fs/path vocab-dir (str p ".clj"))
        _ (when-not (fs/regular-file? clj-path)
            (err/raise :vocab/missing (str "compiled vocabulary not found: resources/kimun/vocab/" p ".clj") {:prefix p}))
        clj-text (slurp (str clj-path))
        out-sha (sha256-str clj-text)
        meta-m (ns-meta-of clj-text)
        entry (get manifest (keyword p))
        src-rel (or (:source meta-m) (:file entry))
        src-path (when src-rel (let [fp (fs/path src-rel)] (if (fs/absolute? fp) fp (fs/path cwd src-rel))))
        expected-sha (:source-sha256 meta-m)
        actual-sha (when (and src-path (fs/regular-file? src-path)) (sha256-file src-path))
        stale? (or (nil? expected-sha) (nil? actual-sha) (not= expected-sha actual-sha))]
    (if stale?
      {:prefix p
       :ns (:ns meta-m)
       :status :stale
       :source src-rel
       :expected-sha256 expected-sha
       :actual-sha256 actual-sha}
      (let [fmt (rdf-format-of nil entry src-path)
            src-text (slurp (str src-path))
            triples (:triples (engine/triples en src-text fmt))
            compiled (vocab/compile-vocab triples {:prefix p
                                                   :iri (:iri meta-m)
                                                   :source src-rel
                                                   :source-sha256 actual-sha
                                                   :url (or (:url entry) src-rel)
                                                   :author (or (:by meta-m) (:author entry))
                                                   :known-vocabs vocabs
                                                   :known-relations (into {} (remove (fn [[_ v]] (= p (:prefix v)))) relations)})
            sources (collect-vocab-sources vocab-dir (str "resources/kimun/vocab/" p ".clj") clj-text)
            sess (session/open {:sources sources})
            exported (turtle/compile-db (:db (session/snapshot sess))
                                        {:contexts #{(:ns meta-m)}
                                         :format :turtle
                                         :provenance? false
                                         :relation-meta? false})
            lost-triples (set (keep :triple (:lost compiled)))
            kept-triples (remove lost-triples triples)
            expected-nt (triples->nt kept-triples)
            iso-minus (engine/isomorphic en {:text (:text exported) :format :turtle} {:text expected-nt :format :nt})
            iso-full (if (empty? lost-triples)
                       iso-minus
                       (engine/isomorphic en {:text (:text exported) :format :turtle} {:text src-text :format fmt}))]
        {:prefix p
         :ns (:ns meta-m)
         :iri (:iri meta-m)
         :status (if (:isomorphic iso-minus) :ok :mismatch)
         :source src-rel
         :source-sha256 actual-sha
         :out-sha256 out-sha
         :triples-source (count triples)
         :triples-exported (:triples exported)
         :isomorphic-full (:isomorphic iso-full)
         :isomorphic-without-lost (:isomorphic iso-minus)
         :only-exported (vec (take 20 (:only-a iso-minus)))
         :only-source (vec (take 20 (:only-b iso-minus)))
         :lost-summary (frequencies (map :what (:lost compiled)))
         :lost-total (count (:lost compiled))}))))

(defn compile!
  "`vocab compile SOURCE --prefix P [--iri I] [--out F]`: compiles Turtle or RDF/XML
   `SOURCE` into deterministic Clojure context `vocab.<P>` and writes it. Returns
   `{:prefix :ns :iri :source :source-sha256 :out :out-sha256 :relations :propositions
   :lost :lost-summary}`."
  [args opts {:keys [cwd]}]
  (let [src-arg (require-arg! args 0 "a SOURCE RDF file" "compile")
        src-path (let [p (fs/path src-arg)] (if (fs/absolute? p) p (fs/path cwd src-arg)))
        _ (when-not (fs/regular-file? src-path)
            (err/raise :vocab/missing (str "vocabulary source file not found: " src-arg) {:source src-arg}))
        prefix (or (:prefix opts)
                   (usage! "compile" "--prefix PREFIX is required" {}))
        manifest (read-manifest cwd)
        entry (get manifest (keyword prefix))
        _ (when (true? (:declared entry))
            (err/raise :vocab/declared (str "vocabulary `" prefix "` is declared by hand (sources.edn :declared), not compiled from RDF") {:prefix prefix}))
        iri (or (:iri opts)
                (:iri entry)
                (usage! "compile" (str "--iri IRI is required (not in sources.edn for `" prefix "`)") {:prefix prefix}))
        out-arg (or (:out opts) (str "resources/kimun/vocab/" prefix ".clj"))
        out-path (let [p (fs/path out-arg)] (if (fs/absolute? p) p (fs/path cwd out-arg)))
        vocab-dir (fs/parent out-path)
        fmt (rdf-format-of (:rdf-format opts) entry src-path)
        src-sha (sha256-file src-path)
        src-rel (rel-path cwd src-path)
        out-rel (rel-path cwd out-path)
        src-text (slurp (str src-path))
        {:keys [vocabs relations]} (scan-compiled-dir vocab-dir manifest prefix)
        en (process/engine)
        triples (:triples (engine/triples en src-text fmt))
        compiled (vocab/compile-vocab triples {:prefix prefix
                                               :iri iri
                                               :source src-rel
                                               :source-sha256 src-sha
                                               :url (or (:url opts) (:url entry) src-rel)
                                               :author (or (:author opts) (:author entry))
                                               :known-vocabs vocabs
                                               :known-relations relations})]
    (when-let [parent (fs/parent out-path)]
      (fs/create-dirs parent))
    (spit (str out-path) (:source-text compiled))
    (let [out-sha (sha256-str (:source-text compiled))]
      {:prefix prefix
                      :ns (:ns compiled)
                      :iri iri
                      :source src-rel
                      :source-sha256 src-sha
                      :out out-rel
                      :out-sha256 out-sha
                      :relations (count (:relations compiled))
                      :propositions (:propositions compiled)
                      :lost (mapv #(dissoc % :triple) (:lost compiled))
                      :lost-summary (frequencies (map :what (:lost compiled)))})))

(defn check-all
  "`vocab check [PREFIX]`: checks source sha256 freshness (`:vocab/stale`) and
   roundtrip isomorphism with categorized losses. A vocabulary declared by hand
   (`:declared true` in `sources.edn`, e.g. SCXML, which publishes no RDF) has no
   source: it is skipped, and naming it is `:vocab/declared`. Returns `{:results :stale
   :mismatches}`; the caller decides what a stale or mismatching one means."
  [args _opts {:keys [cwd]}]
  (let [vocab-dir (fs/path cwd "resources/kimun/vocab")
        manifest (read-manifest cwd)
        declared? (fn [p] (true? (:declared (get manifest (keyword p)))))
        _ (when-let [p (get args 0)]
            (when (declared? p)
              (err/raise :vocab/declared (str "vocabulary `" p "` is declared by hand (sources.edn :declared), not compiled: there is no source to check") {:prefix p})))
        compiled (when (fs/directory? vocab-dir)
                   (->> (fs/glob vocab-dir "*.clj")
                        (map #(first (fs/split-ext (fs/file-name %))))
                        sort
                        vec))
        prefixes (if-let [p (get args 0)]
                   [p]
                   (->> compiled
                        (filter #(contains? manifest (keyword %)))
                        (remove declared?)
                        vec))
        _ (when (empty? prefixes)
            ;; A file that exists but is not in the manifest is a different gap from an empty
            ;; directory, and saying "no compiled vocabularies" for it sends the reader to the
            ;; wrong place: `vocab compile` writes the `.clj` and does not register the prefix
            ;; in `sources.edn`, so the manifest entry is what is missing (probed 2026-12-13).
            (err/raise :vocab/missing
                       (if (seq compiled)
                         (str "no compiled vocabulary is declared in resources/kimun/vocab/sources.edn"
                              " (compiled and not registered: " (str/join ", " compiled)
                              "); add them to the manifest or run `vocab check PREFIX`")
                         "no compiled vocabularies found in resources/kimun/vocab/")
                       {:compiled (vec compiled)}))
        en (process/engine)
        known (scan-compiled-dir vocab-dir manifest nil)
        results (mapv #(check-one cwd vocab-dir manifest en known %) prefixes)
        stale (filterv #(= :stale (:status %)) results)
        mismatches (filterv #(= :mismatch (:status %)) results)]
    {:results results :stale stale :mismatches mismatches}))
