(ns kimun.links.interface
  "Public interface of the `links` component: parsing, recovery, transclusion
   composition and resolution of wiki links in Markdown. The implementation
   lives in `kimun.links.{core,parser,recovery,resolver,composer}`; callers
   require only this namespace."
  (:require [kimun.links.core :as core]
            [kimun.links.parser :as parser]
            [kimun.links.recovery :as recovery]
            [kimun.links.resolver :as resolver]))

(def link-pattern
  "A plain link or transclusion: group 1 optional `!`, group 2 target text."
  parser/link-pattern)

(def inline-predicate-pattern
  "A predicate link `[pred:: [[t]]]` (or with `!`): groups predicate, bang, target."
  parser/inline-predicate-pattern)

(defn matches
  "Non-overlapping matches of regex `re` in `text`, left to right."
  [re text]
  (parser/matches re text))

(defn parse-links
  "Every link of `markdown`, as maps `{:raw :target :kind :start :end :predicate :w5h1-type}`."
  ([markdown] (core/parse-links markdown))
  ([markdown predicate-types] (core/parse-links markdown predicate-types)))

(defn stem
  "The file name of `path` without directory nor last extension."
  [path]
  (recovery/stem path))

(def source-order
  "Candidate sources by precedence: `:store`, `:path`."
  resolver/source-order)

(defn resolve-target
  "Resolves `target` seen from document `from` using `lookup`."
  [lookup target from]
  (resolver/resolve-target lookup target from))

(defn resolve-link
  "The parsed `link` with its resolution merged in, seen from `from`."
  [lookup link from]
  (resolver/resolve-link lookup link from))

(defn recover-links
  "The recovery report of the document at `path` (options `:lookup`, `:content`, `:depth`)."
  [path opts]
  (core/recover-links path opts))

(defn compose-document
  "Composes the document at `path` (options `:lookup`, `:content`)."
  [path opts]
  (core/compose-document path opts))
