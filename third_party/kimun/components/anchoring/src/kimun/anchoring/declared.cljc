(ns kimun.anchoring.declared
  "The anchors written in declarations, resolved against the files and compared
   with what git keeps (docs/v2/drafts/diseno-evaluar.md §5, cut 2), for whatever
   languages the caller hands in (`:languages`, a vector of
   `kimun.kernel.trees.language` maps; the default registry is
   `kimun.lib.languages/default`). Pure: the texts arrive through `read-now` /
   `read-then` (`(fn [path] text-or-nil)`) and the paths git reports as changed
   arrive as data; nothing is read from disk or stored, and nothing is hashed here
   but a whole file (`canon/digest` of its text); the parts and their hashes are the
   language's.

   FORMS of `(at path & locator)` (the locator is what follows the path; the
   evaluator keeps it as the vector `:locator`), and what each becomes:
   - `[]`                          the whole file (kind `:file`: the hash of its
                                   text, any file type);
   - anything else                 read by the language that accepts the path
                                   (`:accepts?`, then `:locator`). With the default
                                   registry: in a Markdown file (`.md`,
                                   `.markdown`) `[PATH]` a section (`:section`),
                                   `[PATH {:type T :n N}]` a block of it (`:block`),
                                   `[PATH {:type T :n N} [S E]]` a range inside the
                                   block (`:span`), PATH a vector of titles, each
                                   `\"Title\"` or `[\"Title\" K]` (K and N 1-based,
                                   `[S E]` graphemes of the plain text, end
                                   excluded; `kimun.lib.markdown.anchors`); in a
                                   `.clj`/`.cljc` file the single-key selector
                                   `{:defn \"name\"}` (also `:def`, `:ns`,
                                   `:docstring`, `:ns-docstring`) of a top-level
                                   element (`kimun.clojure.interface`); in a
                                   code file (`.py`, `.js`, `.ts`, `.tsx`, `.sql`)
                                   `{:symbol \"Class.method\"}` or `{:docstring …}`
                                   (`kimun.code.anchors`); in a `.yaml`/`.yml`
                                   file `{:key [K …]}` (`kimun.yaml.interface`);
   - `PART… {:in ID} INNER…`       a RECURSIVE anchor (Web Annotation `refinedBy`):
                                   the steps before `{:in ID}` select exactly one
                                   part, its inner text (the `:content` of its
                                   language: a fenced code body, the YAML of a
                                   frontmatter, a docstring) is read with the
                                   language whose `:id` is ID (any of the
                                   registry, even one that accepts no path, as
                                   `:table`), and INNER is a locator of that
                                   language over it. Steps chain with no depth
                                   limit: `(at \"a.md\" [\"Intro\"] {:type :code :n 1}
                                   {:in :python} {:docstring \"f\"} {:in :markdown}
                                   [\"Uso\"])`. The kind is the innermost one, the
                                   row carries `:in [ID …]`, the lines are lines of
                                   the FILE (each inner reading is offset by the
                                   line where its text starts) and the hash is the
                                   innermost part's. The outer step selecting no
                                   part is unresolved, more than one ambiguous; a
                                   part without inner text is unresolved with
                                   `:why`. The states of a recursive anchor come
                                   from `:find` at every level (no candidates by
                                   hash). An unknown ID, a step with no locator
                                   after it, a `{:in}` first, or a part of a
                                   language without `:content` is
                                   `declare/bad-locator`.
   An inner locator the accepting language does not read, or one on a path no
   language accepts, is read only by the language of the registry marked
   `:reads-unaccepted` (`kimun.kernel.trees.language`; only to name its kind, and
   never the order of the registry; a malformed one is still
   `declare/bad-locator`) and is `:unsupported`, with the `:unsupported` reason of
   the language that could not place it. Without such a language it stays kind
   `:inner`.

   A badly formed locator, or a path that is absolute or leaves the project, is
   `:declare/bad-locator` carrying the `:file` and `:line` of the declaration."
  (:require [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.base.interface.ref :as ref]
            [kimun.trees.interface.language :as language]))

(defn- bad
  "Raises `declare/bad-locator` for the declaration at `at`."
  [at msg data]
  (language/bad-locator at msg data))

(defn- clean-path
  "`path` without a leading `./`, or a bad-locator when it is blank, absolute or leaves the
   project directory."
  [at path]
  (let [p (str/replace (str path) #"^(\./)+" "")]
    (when (or (str/blank? p) (str/starts-with? p "/") (re-find #"(^|/)\.\.(/|$)" p) (re-find #"^[A-Za-z]:[\\/]" p))
      (bad at (str "the path of `at` must be a file inside the project, relative to its directory: " (pr-str path)) {:path (str path)}))
    p))

(def ^:private generic-unsupported
  "The reason of an `:unsupported` anchor when no language gives one."
  "no language reads this inner locator for this file; it can only be anchored whole: (at \"path\")")

(defn- translate-flat
  "The translation of a locator with no `{:in}` step (see `translate`)."
  [at p locator languages]
  (let [own (language/accepting languages p)
        base {:path p :language (:id own)}]
    (if (empty? locator)
      (assoc base :kind :file :locator nil)
      (if-let [r (when own ((:locator own) at p locator))]
        (merge base (select-keys r [:kind :locator]))
        (let [ru (language/unaccepted-reader languages)
              [reader r] (when (and ru (not (identical? ru own)))
                           (when-let [r ((:locator ru) at p locator)] [ru r]))]
          (assoc base
                 :kind (if r (:kind r) :inner)
                 :locator (if r (:locator r) locator)
                 :unsupported (or (:unsupported (or own reader)) generic-unsupported)))))))

(defn- in-step?
  "True when `x` is a `{:in id}` step of a locator."
  [x]
  (and (map? x) (= #{:in} (set (keys x)))))

(defn- split-in
  "`locator` cut at its `{:in id}` steps: `[{:locator outer} {:in id :locator l} …]`."
  [locator]
  (reduce (fn [acc x]
            (if (in-step? x)
              (conj acc {:in (:in x) :locator []})
              (update-in acc [(dec (count acc)) :locator] conj x)))
          [{:locator []}]
          locator))

(defn- translate-nested
  "The translation of a recursive locator: `outer` the steps before the first
   `{:in}`, `inner` the `[{:in id :locator l} …]` after it (see the namespace
   docstring). Adds `:steps [{:language :kind :locator} …]` (outermost first) and
   `:in [id …]`; `:kind` is the innermost kind."
  [at p locator languages outer inner]
  (when (empty? outer)
    (language/malformed at p locator "a {:in language} step follows a part of the file, never the whole file"))
  (let [by-id (into {} (map (juxt :id identity)) languages)
        base (translate-flat at p outer languages)]
    (if (:unsupported base)
      (assoc base :in (mapv :in inner))
      (loop [steps [{:language (:language base) :kind (:kind base) :locator (:locator base)}]
             [{id :in l :locator} & more] inner]
        (let [prev (by-id (:language (peek steps)))
              lang (by-id id)]
          (when-not (keyword? id)
            (language/malformed at p locator "the language of a {:in language} step is a keyword, e.g. {:in :python}"))
          (when-not lang
            (language/malformed at p locator (str "no language has the id " id " (known: " (pr-str (vec (sort (keys by-id)))) ")")))
          (when-not (:content prev)
            (language/malformed at p locator (str "the parts of " (:id prev) " have no inner text to read with " id)))
          (when (empty? l)
            (language/malformed at p locator (str "a {:in " id "} step is followed by a locator of " id)))
          (if-let [r ((:locator lang) at p l)]
            (let [steps (conj steps {:language id :kind (:kind r) :locator (:locator r)})]
              (if (seq more)
                (recur steps more)
                (assoc base :kind (:kind r) :steps steps :in (mapv :language (rest steps)))))
            (assoc base :kind :inner :in (mapv :in inner)
                   :unsupported (or (:unsupported lang) generic-unsupported))))))))

(defn translate
  "The anchor `{:path :locator}` of a declaration (`at` = its `{:file :line}`) as
   `{:path p :language id :kind k :locator l}` read with `(:languages opts)`: `id` is
   that of the language that accepts the path (nil when none does), `k` is `:file`
   (with `l` nil) or the kind the language reads, `l` the locator the language
   understands; plus `:unsupported` (the reason) when the anchor cannot be placed
   (see the namespace docstring). Raises `:declare/bad-locator` when the form is not
   one of the documented ones, `trees/bad-language` when `:languages` is not a vector
   of language maps."
  [at {:keys [path locator]} {:keys [languages]}]
  (language/check-all languages)
  (let [p (clean-path at path)]
    (when-not (vector? locator)
      (language/malformed at p locator "the locator must be a sequence"))
    (let [[outer & inner] (split-in locator)]
      (if (empty? inner)
        (translate-flat at p locator languages)
        (translate-nested at p locator languages (:locator outer) inner)))))

(defn- first-found
  "`{:hash :lines}` (plus `:text` when present, e.g. Markdown `:span`) of the
   one part `found` holds, or `{:why s}` (the reason the language attached to an
   empty answer) when it holds none."
  [found]
  (if-let [r (first found)]
    (cond-> {:hash (:hash r) :lines (:lines r)}
      (string? (:text r)) (assoc :text (:text r)))
    {:why (:why (meta found))}))

(defn- found-candidate
  "A part offered as a candidate, with its range and hash so duplicates can be told
   apart even though their locator is the same."
  [d]
  {:locator (:locator d) :reason :locator :lines (:lines d) :hash (:hash d)})

(defn- find-state
  "The state of `t` in a language with no `:states`, from `:find` alone, against
   the parts read now and, with a comparison, at `:since` (both readers memoized
   per path). Every matching part is a candidate; more than one is always
   `:ambiguous` and none is chosen, so an ambiguous row has no top-level `:hash` or
   `:lines` that would highlight an arbitrary one."
  [{:keys [compare? now then now-parts then-parts]} lang t]
  (let [path (:path t)
        find (:find lang)
        before-text (when compare? (then path))
        now-text (now path)
        before (when before-text (then-parts path))
        now-ps (when now-text (now-parts path))
        found-before (when before (find before (:locator t)))
        found-now (when now-ps (find now-ps (:locator t)))
        candidates (mapv found-candidate found-now)
        before-hash (:hash (first found-before))]
    (cond
      (and compare? (nil? before-text))
      {:status :unknown :reason :file-not-at-since :candidates [] :opened true}

      (and compare? (empty? found-before))
      {:status :unknown :reason :unresolved-at-since :candidates [] :opened true}

      (and compare? (> (count found-before) 1))
      {:status :unknown :reason :ambiguous-at-since :candidates [] :opened true}

      (nil? now-text)
      {:status (if compare? :missing :file-missing) :candidates [] :opened true}

      (empty? found-now)
      (cond-> {:status (if compare? :missing :unresolved) :candidates [] :opened true}
        compare? (assoc :before before-hash)
        (and (not compare?) (:why (meta found-now))) (assoc :why (:why (meta found-now))))

      (> (count found-now) 1)
      (cond-> {:status :ambiguous :candidates candidates :opened true}
        compare? (assoc :before before-hash))

      :else
      (let [b (first found-before)
            n (first found-now)]
        (if compare?
          (cond-> {:status (if (= (:hash b) (:hash n)) :anchored :mutated)
                   :hash (:hash n) :before (:hash b) :lines (:lines n) :candidates [] :opened true}
            (string? (:text n)) (assoc :text (:text n)))
          (cond-> {:status :resolved :hash (:hash n) :lines (:lines n) :candidates [] :opened true}
            (string? (:text n)) (assoc :text (:text n))))))))

(defn- states-state
  "The state of `t` in a language with `:states` (its own candidates, by hash): the
   status and candidates come from `:states`, the hash and lines now from `:find`."
  [{:keys [compare? now then now-parts then-parts]} lang t]
  (let [path (:path t)
        find (:find lang)
        resolve-in (fn [parts] (first-found (find parts (:locator t))))]
    (if-not compare?
      (let [text (now path)]
        (if (nil? text)
          {:status :file-missing :candidates [] :opened true}
          (let [r (resolve-in (now-parts path))]
            (if (:hash r)
              (cond-> {:status :resolved :hash (:hash r) :candidates [] :opened true}
                (:lines r) (assoc :lines (:lines r))
                (string? (:text r)) (assoc :text (:text r)))
              (cond-> {:status :unresolved :candidates [] :opened true}
                (:why r) (assoc :why (:why r)))))))
      (let [before-text (then path)
            now-text (now path)
            before (when before-text (resolve-in (then-parts path)))]
        (cond
          (nil? before-text) {:status :unknown :reason :file-not-at-since :candidates [] :opened true}
          (nil? (:hash before)) {:status :unknown :reason :unresolved-at-since :candidates [] :opened true}
          (nil? now-text) {:status :missing :before (:hash before) :candidates [] :opened true}
          :else
          (let [now-ps (now-parts path)
                s ((:states lang) (then-parts path) now-ps
                   {:kind (:kind t) :locator (:locator t) :hash (:hash before)})
                now-a (resolve-in now-ps)]
            (cond-> {:status (:status s) :before (:hash before)
                     :candidates (vec (:candidates s)) :opened true}
              (:hash now-a) (assoc :hash (:hash now-a))
              (:lines now-a) (assoc :lines (:lines now-a))
              (string? (:text now-a)) (assoc :text (:text now-a)))))))))

(defn- file-state
  "The state of a whole-file anchor `t`: the hash of its text, now and at `:since`."
  [host {:keys [compare? now then]} t]
  (let [path (:path t)]
    (if-not compare?
      (let [text (now path)]
        (if (nil? text)
          {:status :file-missing :candidates [] :opened true}
          {:status :resolved :hash (canon/digest host text) :candidates [] :opened true}))
      (let [before-text (then path)
            now-text (now path)]
        (cond
          (nil? before-text) {:status :unknown :reason :file-not-at-since :candidates [] :opened true}
          (nil? now-text) {:status :missing :before (canon/digest host before-text) :candidates [] :opened true}
          :else
          (let [b (canon/digest host before-text)
                h (canon/digest host now-text)]
            {:status (if (= h b) :anchored :mutated) :hash h :before b :candidates [] :opened true}))))))

(defn- offset-lines
  "`part` with its `:lines` moved down by `n` lines of the file (its `:bytes`, which
   count from the inner text, dropped)."
  [part n]
  (cond-> (dissoc part :bytes)
    (:lines part) (update :lines (fn [[s e]] [(+ s n) (+ e n)]))))

(defn- nested-find
  "The parts the chain `steps` of a recursive anchor selects, starting with the
   `parts` of the outer language, their `:lines` offset to lines of the file; an
   empty answer carries `{:why s}` when it is known. `inner-parts` is
   `(fn [[id text]] parts-or-nil)` (memoized)."
  [by-id inner-parts steps parts]
  (loop [[step & more] steps, parts parts, offset 0]
    (let [lang (by-id (:language step))
          found ((:find lang) parts (:locator step))
          moved (mapv #(offset-lines % offset) found)]
      (cond
        (empty? found) found
        (or (empty? more) (> (count found) 1)) moved
        :else
        (let [nxt (:language (first more))
              c ((:content lang) parts (first found))
              ps (when c (inner-parts [nxt (:text c)]))]
          (cond
            (nil? c) (with-meta [] {:why (str "the " (name (:kind step)) " has no inner text to read as " (name nxt))})
            (nil? ps) (with-meta [] {:why (str "the inner text cannot be read as " (name nxt))})
            :else (recur more ps (+ offset (:line c)))))))))

(defn- state
  "The state of the declared anchor `t`. `ctx` holds the memoized readers (`:now`/`:then`
   return the text or nil; `:now-parts`/`:then-parts` the parts of a path in its
   language, or nil), `:languages` by id, `:compare?` and `:changed` (set of paths)."
  [host {:keys [compare? changed by-id] :as ctx} t]
  (cond
    (:unsupported t)
    {:status :unsupported :reason (:unsupported t) :candidates [] :opened false}

    (and compare? (not (contains? changed (:path t))))
    {:status :anchored :candidates [] :opened false}

    (:steps t)
    (find-state ctx {:find (fn [parts _] (nested-find by-id (:inner-parts ctx) (:steps t) parts))} t)

    (= :file (:kind t))
    (file-state host ctx t)

    :else
    (let [lang (by-id (:language t))]
      (if (:states lang)
        (states-state ctx lang t)
        (find-state ctx lang t)))))

(defn- nodes-of
  "`[[role node other-node] …]` for the `{:anchor …}` arguments of proposition `p`."
  [p]
  (concat (when (and (map? (:a p)) (:anchor (:a p))) [[:a (:a p) (:b p)]])
          (when (and (map? (:b p)) (:anchor (:b p))) [[:b (:b p) (:a p)]])))

(defn states
  "The state of every anchor written in `propositions` (as `kimun.lib.declare.declare`
   returns them), one row per `{:anchor …}` node used as `:a` or `:b`, in order:
   `{:proposition id :role :a|:b :r :other node :anchor {:path :locator} (as declared)
   :kind :declared-at {:file :line} :status :candidates :opened :ref :other-ref …}` plus `:hash`
   (now), `:before`, `:reason` or `:why` when they apply. `:ref` is the canonical reference of
   the anchor and `:other-ref` that of the other endpoint (nil for a literal), both as
   `kimun.kernel.base.ref/endpoint-ref`. `:how` and `:by` are those of the proposition, when it has them; `:in [id …]` the languages of a recursive anchor's `{:in}` steps. The shape of every locator is validated first (any bad one
   raises before a file is read).

   `opts`: `:read-now` and `:read-then` `(fn [path] text-or-nil)`; `:changed` the set of
   paths git reports as changed, or nil for no comparison; `:languages` the vector of
   `kimun.kernel.trees.language` maps the paths are read with (required; the default
   registry is `kimun.lib.languages/default`). Without comparison the status is
   `:resolved`, `:unresolved` (with `:why` when the language says why) or `:file-missing`
   (`:candidates` is then empty but for an ambiguous locator, whose matches are all
   listed). With it, `:anchored :mutated :ambiguous :missing` (the
   `kimun.kernel.anchoring.marks/mark-states` table when the language has `:states`, else
   read from `:find`; candidates listed and none chosen) or `:unknown` with `:reason`
   `:file-not-at-since` / `:unresolved-at-since` / `:ambiguous-at-since` (the locator
   already matched more than one part at the commit, so no single baseline is chosen). A
   path git does not report as changed is not opened: `:anchored`, `:opened false`. An
   inner locator that no language can place is `:unsupported` with `:reason`."
  [host propositions {:keys [read-now read-then changed languages] :as opts}]
  (let [items (vec (for [p propositions
                         [role node other] (nodes-of p)]
                     {:p p :role role :other other :anchor (:anchor node) :t (translate (:at p) (:anchor node) opts)}))
        memo (fn [f] (let [m (atom {})]
                       (fn [k] (if (contains? @m k) (get @m k) (let [v (f k)] (swap! m assoc k v) v)))))
        now (memo read-now)
        then (memo (or read-then (constantly nil)))
        parts-of (fn [read]
                   (memo (fn [path]
                           (when-let [t (read path)]
                             (when-let [lang (language/accepting languages path)]
                               ((:parts lang) host t))))))
        by-id (into {} (map (juxt :id identity)) languages)
        ctx {:compare? (some? changed) :changed (set changed) :now now :then then
             :by-id by-id
             :inner-parts (memo (fn [[id text]] ((:parts (by-id id)) host text)))
             :now-parts (parts-of now) :then-parts (parts-of then)}]
    (mapv (fn [{:keys [p role other t anchor]}]
            (merge (cond-> {:proposition (:id p) :role role :r (:r p) :other other
                            :anchor anchor :kind (:kind t)
                            :ref (ref/endpoint-ref {:anchor anchor}) :other-ref (ref/endpoint-ref other)
                            :declared-at (:at p)}
                     (:how p) (assoc :how (:how p) :by (:by p))
                     (:in t) (assoc :in (:in t)))
                   (state host ctx t)))
          items)))
