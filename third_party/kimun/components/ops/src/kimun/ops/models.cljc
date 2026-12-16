(ns kimun.ops.models
  "Document models for the faces (CLI `fields` and the direct `extract`/`render`/
   `validate` commands, HTTP routes and views): the projection linked to a project
   file, its fields read raw or through the projection's descriptor, rendering,
   validation, the text's heading blocks and its digest. One place for the flow
   find-linked-projection → extract → render/validate that each face repeated."
  (:require [kimun.ports.interface.core :as ports]
            [kimun.ports.interface.default :as host]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.markdown.interface.blocks :as blocks]
            [kimun.models.interface.descriptor :as descriptor]
            [kimun.models.interface.edit :as edit]
            [kimun.models.interface.extract :as extract]
            [kimun.models.interface.projection :as projection]
            [kimun.models.interface.render :as render]
            [kimun.models.interface.validate :as validate]
            [kimun.session.interface.session :as session]
            [kimun.ops.plugins :as plugins]))

(defn normalize-path
  "`p` as a project-relative path with `/` and no leading `./`."
  [p]
  (authoring/normalize-rel-path p))

(defn session-db
  "The live db of `session`."
  [session]
  (:db (session/snapshot session)))

(defn linked-projection
  "The `def-projection` of `db` that reads the project file `rel` under `root`
   (the most specific class wins), or nil."
  [db root rel]
  (projection/find-projection-for-path db (plugins/repo-files root) rel))

(defn assign-files
  "`{projection-name [rel…]}`: the project files under `root` each of `projs` reads."
  [db root projs]
  (projection/assign-projection-files db (plugins/repo-files root) projs))

(defn raw-fields
  "The fields of `text` read with the template of projection `proj`, untyped."
  [proj text]
  (extract/extract-raw (get-in proj [:spec :template]) text))

(defn descriptor
  "The model descriptor of projection `proj` in `db`."
  [db proj]
  (projection/projection-descriptor db proj))

(defn validate-descriptor!
  "Validates a model descriptor map `d`; raises when it is not one."
  [d]
  (descriptor/validate! d))

(defn extract
  "The typed payload of `text` under model descriptor `d`."
  [d text]
  (extract/extract d text))

(defn extract-raw
  "The untyped values (`{field value}`, string keys) that `template` captures from `text`."
  [template text]
  (extract/extract-raw template text))

(defn rev-fields
  "The fields of model descriptor `d` that a revision must fill."
  [d]
  (edit/rev-fields d))

(defn render
  "The Markdown of `payload` under model descriptor `d`."
  [d payload]
  (render/render d payload))

(defn validate
  "Validates `input` against model descriptor `d` in `mode`."
  [d input mode]
  (validate/validate d input mode))

(defn headings
  "The heading blocks of Markdown `text`: `[{:title :level :lines [start end]}]`."
  [text]
  (vec (for [b (blocks/parse text)
             :when (= "heading" (:type b))]
         {:title (blocks/text-of b)
          :level (:level b)
          :lines [(:start b) (:end b)]})))

(defn digest
  "The content digest of `text` with the default host's hasher."
  [text]
  (ports/digest-str (ports/hasher host/host) text))
