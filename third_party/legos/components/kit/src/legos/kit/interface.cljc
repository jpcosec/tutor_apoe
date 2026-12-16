(ns legos.kit.interface
  "Public interface of the `kit` component: helpers shared by the legos."
  (:require [legos.kit.core :as core]))

(defn fail!
  "Throws an ex-info of `type` (a keyword) with `msg` and `data`."
  [type msg data]
  (core/fail! type msg data))

(defn getk
  "Value of `k` (string) in `m`, also under the keyword key."
  [m k]
  (core/getk m k))

(defn session?
  "True when `ctx :world` is a live Kimun session."
  [ctx]
  (core/session? ctx))

(defn sha256
  "Hex sha256 of a byte array."
  [bs]
  (core/sha256 bs))

(defn file-hash
  "Hex sha256 of the bytes of the file `abs`."
  [abs]
  (core/file-hash abs))

(defn num-input
  "Integer input `k` of `inputs` (number or digit string), else `default`."
  [inputs k default]
  (core/num-input inputs k default))

(defn overflow
  "Applies the output budget to `text`; see `legos.output.interface/overflow!`."
  [ctx text opts]
  (core/overflow ctx text opts))

(defn require-read!
  "Fails unless the existing file of resolved path `rp` was read this turn and is unchanged."
  [ctx rp]
  (core/require-read! ctx rp))

(defn remember!
  "Records the current hash of `abs` as the last read one (or forgets it when gone)."
  [ctx abs]
  (core/remember! ctx abs))

(defn tool-piece
  "Wraps `f` (`inputs -> outputs map`) as a registry entry with optional port metadata."
  ([id capability f] (core/tool-piece id capability f))
  ([id capability f opts] (core/tool-piece id capability f opts)))

(defn with-tmp-project
  "Test support: runs `(f dir ctx)` over a temp git project with the given `files` (relative path -> content) and an open Kimun world."
  [files f]
  (core/with-tmp-project files f))

(defn with-file-lock
  "Runs `(f)` holding the per-file mutation queue of path `abs`."
  [abs f]
  (core/with-file-lock abs f))

(defn note-activity!
  "Annotates a Kimun `:activity` in the turn's `:activity-sink` of `ctx`."
  [ctx activity]
  (core/note-activity! ctx activity))

(defn write-file!
  "Writes `content` at `path` through Kimun's activity funnel (`:group` = execution id, `:actor` = `piece`); returns `{:path :abs :bytes :activity :content-hash}`."
  [ctx piece reason path content]
  (core/write-file! ctx piece reason path content))

(defn delete-file!
  "Deletes the file at `path` through Kimun's activity funnel; returns `{:path :abs :activity}`."
  [ctx piece reason path]
  (core/delete-file! ctx piece reason path))

(defn edit-file!
  "Edits `path` through Kimun's `edit-file!` (K3, activity funnel) against the content with hash `expected-hash`; returns `{:path :abs :matchers :replacements :diff :activity :content-hash}`."
  [ctx piece reason path edits expected-hash]
  (core/edit-file! ctx piece reason path edits expected-hash))

(defn assert-knowledge!
  "Persists the proposition `{:r :a :b}` in `context` through Kimun's `assert!` (K5, activity funnel); returns the Kimun answer with its `:activity`."
  [ctx piece reason prop context]
  (core/assert-knowledge! ctx piece reason prop context))
