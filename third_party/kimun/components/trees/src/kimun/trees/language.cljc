(ns kimun.trees.language
  "The generic contract of a LANGUAGE: how a source of one kind is read into parts
   that have an address (a locator) and a fingerprint (a hash). Trees keeps only this
   contract; each language (Markdown, Clojure, …) lives in a library and is handed to
   the kernel as data, so adding a language never touches the kernel
   (docs/v2/drafts/diseno-kernel-en-modulos.md §3).

   A language is a map of functions:
   - `:id`        a keyword naming it (`:markdown`, `:clojure`);
   - `:accepts?`  `(fn [path] bool)`: whether a file of that path is of this language;
   - `:locator`   `(fn [at path locator] {:kind k :locator l})`: reads the inner locator
                  (the non-empty vector after the path in `(at path & locator)`) of a
                  declaration at `at` (`{:file :line}`) into its kind and the locator
                  the language understands; nil when this language does not read that
                  form; raises `declare/bad-locator` (`bad-locator`, `malformed`) when
                  the form is its own but badly written;
   - `:parts`     `(fn [host text] parts)`: the parts of a text, or nil when they cannot
                  be read (the kernel hands this value back to `:find` and `:states`
                  only); each part `:find` returns has `:locator`, `:kind`, `:lines`
                  (half-open, 0-based, or nil) and `:hash`;
   - `:find`      `(fn [parts locator] [part …])`: the parts the locator selects, in
                  order; more than one is an ambiguity, none is unresolved (an empty
                  answer may carry `{:why s}` as metadata, the reason it resolves to
                  nothing);
   - `:states`    optional, `(fn [parts-before parts-now target] {:status :candidates})`
                  for `target` `{:kind :locator :hash}` (the hash read before): the row
                  `kimun.kernel.anchoring.marks/mark-states` gives, when the language
                  proposes candidates of its own (by hash); without it the state comes
                  from `:find` alone;
   - `:content`   optional, `(fn [parts part] {:text s :line l} | nil)`: the INNER text
                  of `part` (one of the parts `:find` returned from `parts`) and the
                  0-based line of the outer text where that inner text starts, or nil
                  when the part has none. It is what a `{:in id}` step of a locator
                  re-reads with the language `id` (`kimun.kernel.anchoring.declared`):
                  the body of a fenced code block, the YAML of a frontmatter, the text
                  of a docstring. The inner text is read on its own, so its lines are
                  counted from 0 and the kernel adds `l` to place them in the file;
   - `:unsupported` optional, a string: the reason, in this language's words, why an
                  inner locator is `:unsupported` when this language is the one that
                  cannot place it (it accepts the path but does not read the locator,
                  or it reads the locator of a path no language accepts);
   - `:reads-unaccepted` optional, `true`: this language reads the inner locator of
                  a path no language accepts, or one the accepting language does not
                  place (only to name its kind; the anchor stays `:unsupported`). At
                  most one language of a registry carries it (`check-all`), so the
                  answer never depends on the order of the registry.

   Pure: nothing here reads a file or requires a library."
  (:require [kimun.base.interface.err :as err]))

(def required-keys
  "The keys every language map has, each a function but `:id` (a keyword)."
  #{:id :accepts? :locator :parts :find})

(defn problems
  "What is wrong with `lang` as a language map, as a vector of strings (empty when it
   is one)."
  [lang]
  (if-not (map? lang)
    [(str "a language is a map, got " (pr-str lang))]
    (vec (concat
          (for [k (sort required-keys) :when (not (contains? lang k))]
            (str "missing key " k))
          (when (and (contains? lang :id) (not (keyword? (:id lang))))
            [(str ":id must be a keyword, got " (pr-str (:id lang)))])
          (for [k [:accepts? :locator :parts :find :states :content]
                :when (and (contains? lang k) (not (fn? (get lang k))))]
            (str k " must be a function"))
          (when (and (contains? lang :unsupported) (not (string? (:unsupported lang))))
            [":unsupported must be a string"])
          (when (and (contains? lang :reads-unaccepted) (not (boolean? (:reads-unaccepted lang))))
            [":reads-unaccepted must be a boolean"])))))

(defn check
  "`lang` when it is a language map; else raises `trees/bad-language` listing the
   problems."
  [lang]
  (let [ps (problems lang)]
    (when (seq ps)
      (err/raise :trees/bad-language (str "not a language: " (first ps))
                 {:id (when (map? lang) (:id lang)) :problems ps}))
    lang))

(defn check-all
  "`languages` when it is a sequential collection of language maps with distinct ids
   and at most one `:reads-unaccepted` language; else raises `trees/bad-language`."
  [languages]
  (when-not (sequential? languages)
    (err/raise :trees/bad-language
               (str "the languages are a vector of language maps, got " (pr-str languages))
               {:problems ["not a vector"]}))
  (run! check languages)
  (let [ids (map :id languages)]
    (when-not (apply distinct? nil ids)
      (err/raise :trees/bad-language (str "two languages share an id: " (pr-str (vec ids)))
                 {:problems ["duplicate id"]})))
  (let [readers (filter :reads-unaccepted languages)]
    (when (> (count readers) 1)
      (err/raise :trees/bad-language
                 (str "more than one language reads unaccepted locators: " (pr-str (mapv :id readers)))
                 {:problems ["more than one :reads-unaccepted"] :ids (mapv :id readers)})))
  languages)

(defn unaccepted-reader
  "The language of `languages` with `:reads-unaccepted` true, or nil (`check-all`
   allows at most one)."
  [languages]
  (first (filter :reads-unaccepted languages)))

(defn accepting
  "The first language of `languages` that accepts `path`, or nil."
  [languages path]
  (some #(when ((:accepts? %) path) %) languages))

(defn bad-locator
  "Raises `declare/bad-locator` for the declaration at `at` (`{:file :line}`), with
   message `msg` prefixed by `file:line` and `data` merged into `{:file :line}`."
  [{:keys [file line]} msg data]
  (err/raise :declare/bad-locator (str file ":" line ": " msg) (merge {:file file :line line} data)))

(defn malformed
  "Raises the `declare/bad-locator` of a malformed `locator` of `path` at `at`, saying
   `why`."
  [at path locator why]
  (bad-locator at (str "malformed locator of `at` " (pr-str path) ": " why " (got " (pr-str locator) ")")
               {:path path}))
