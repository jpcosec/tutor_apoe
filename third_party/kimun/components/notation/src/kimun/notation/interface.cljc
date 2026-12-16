(ns kimun.notation.interface
  "Public interface of the `notation` component: notation definitions, drawing
   views, and SpecIR export/readback. The implementation lives in
   `kimun.notation.{notation,spec-export,spec-read}`; callers require only this
   namespace."
  (:require [kimun.notation.notation :as n]
            [kimun.notation.spec-export :as se]
            [kimun.notation.spec-read :as sr]))

(def builtin-ids
  "Ids of the builtin notations, in catalog order."
  n/builtin-ids)

(def any-relation
  "The `relation` of a wildcard link, which draws any relation."
  n/any-relation)

(def fragment-kinds
  "UML fragment operators; a `group` that starts with one declares its kind."
  n/fragment-kinds)

(defn read-notation
  "Parses notation EDN `text` named `id`, checking its shape; raises `:notation/invalid`."
  [id text where]
  (n/read-notation id text where))

(defn builtin
  "The builtin notation `id`, or nil when there is none."
  [id]
  (n/builtin id))

(defn palette
  "The builtin palette `pname`, or nil."
  [pname]
  (n/palette pname))

(defn notation
  "The notation `id`: the project one in `project` or the builtin; raises `:notation/unknown`."
  [project id]
  (n/notation project id))

(defn catalog
  "Every notation available with `project`, sorted by id."
  [project]
  (n/catalog project))

(defn default-id
  "The notation a view spec is drawn with when none is asked."
  [spec]
  (n/default-id spec))

(defn where-matches?
  "True when `expr` holds on flattened map `m`."
  [expr m]
  (n/where-matches? expr m))

(defn render-template
  "Template `tpl` with each `{field}` replaced by its value in `flat`/`raw`."
  ([tpl flat] (n/render-template tpl flat))
  ([tpl flat raw] (n/render-template tpl flat raw)))

(defn fragments
  "One fragment per run of consecutive links with the same group."
  [links]
  (n/fragments links))

(defn projection
  "The projection declaration of drawing with notation `n`."
  [n skipped]
  (n/projection n skipped))

(defn resolve-view
  "Draws view data `vd` with notation `n` as the contract's JSON map."
  [vd n]
  (n/resolve-view vd n))

(def spec-types
  "Notation id -> specIR spec type, for the notations that export."
  se/spec-types)

(def spec-version
  "The `version` of every exported spec."
  se/spec-version)

(defn spec-type
  "The specIR type notation `nid` exports to; raises `:export/unsupported`."
  [nid]
  (se/spec-type nid))

(defn spec-id
  "The spec id of view name `view-name`."
  [view-name]
  (se/spec-id view-name))

(defn node-ids
  "`{ref spec-id}` for `refs` in order."
  [refs]
  (se/node-ids refs))

(defn ->yaml
  "The YAML text of spec map `m`, ending in a newline."
  [m]
  (se/->yaml m))

(defn view->spec
  "The specIR spec of drawn view `r`."
  ([r] (se/view->spec r))
  ([r opts] (se/view->spec r opts)))

(defn view->yaml
  "The specIR spec YAML of drawn view `r`."
  ([r] (se/view->yaml r))
  ([r opts] (se/view->yaml r opts)))

(defn lost
  "What drawn view `r` has that spec read back as `back` does not."
  [r back]
  (se/lost r back))

(defn export-check
  "Exports drawn view `r`, reads the YAML back with `read-spec`, reports lost items."
  [r opts read-spec]
  (se/export-check r opts read-spec))

(defn project-spec
  "Uniform Ring 3 SpecIR projection of drawn view `r`."
  [r opts read-spec]
  (se/project-spec r opts read-spec))

(def projection-descriptor
  "Ring 3 executable projection descriptor for `kimun.notation.spec-export`."
  se/projection-descriptor)

(defn read-spec
  "`{:id :type :nodes :edges}` of specIR spec YAML `text`."
  [text]
  (sr/read-spec text))
