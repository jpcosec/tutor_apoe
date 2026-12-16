(ns kimun.graph.literal
  "Typed literals and language-tagged texts of the Grafo module
   (docs/v2/drafts/diseno-modelo-semantico-del-grafo.md §4.1).

   A typed literal is the map `{:literal \"<lexical form>\" :datatype \"xsd:<type>\"}`
   and a text with a language is `{:literal \"<text>\" :lang \"<BCP 47 tag>\"}`. Both are
   plain EDN of strings and keywords, so `kimun.kernel.base.canon` prints and hashes
   them like any node. The scalars a declaration writes without a tag (string,
   number, keyword, boolean) are still untyped literals and are not touched here.

   The lexical form is checked against the regular expression of XSD 1.1 for its
   datatype (`datatypes`), without parsing the calendar: `2026-02-30` has a valid
   form and passes. Two literals are equal when their form and datatype (or
   language) are equal; nothing compares by value. A bad form, an unknown datatype
   or a malformed language tag raise `:graph/bad-literal` with `:datatype` and
   `:lexical` (and `:lang` when the tag is the problem).

   In the Clojure of a declaration they are written with tags, read by
   `tag-reader`: `#xsd/date \"2026-11-30\"`, `#xsd/decimal \"37.5\"`,
   `#lang/es \"creador\"`, and `#inst \"2026-11-30T10:00:00Z\"`, which is an
   `xsd:dateTime` keeping the text as written."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]))

(def ^:private tz
  "XSD 1.1 timezone fragment."
  "(Z|(\\+|-)((0[0-9]|1[0-3]):[0-5][0-9]|14:00))")

(def ^:private year
  "XSD 1.1 year fragment."
  "-?([1-9][0-9]{3,}|0[0-9]{3})")

(def ^:private month-day
  "XSD 1.1 `-MM-DD` fragment."
  "-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])")

(def ^:private clock
  "XSD 1.1 time-of-day fragment (24:00:00 admitted)."
  "(([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](\\.[0-9]+)?|(24:00:00(\\.0+)?))")

(def ^:private duration-time
  "XSD 1.1 duration time fragment, after the `T`."
  "(([0-9]+H)([0-9]+M)?([0-9]+(\\.[0-9]+)?S)?|([0-9]+M)([0-9]+(\\.[0-9]+)?S)?|([0-9]+(\\.[0-9]+)?S))")

(def datatypes
  "Admitted datatype name → regular expression of its lexical space (XSD 1.1
   Part 2, §3.3 and §3.4). `xsd:string` admits any text; `xsd:anyURI`, whose XSD
   1.1 lexical space is any string, asks here for a non-empty one without
   whitespace."
  {"xsd:string"             #"(?s).*"
   "xsd:boolean"            #"true|false|1|0"
   "xsd:integer"            #"[\-+]?[0-9]+"
   "xsd:nonNegativeInteger" #"\+?[0-9]+|-0+"
   "xsd:decimal"            #"(\+|-)?([0-9]+(\.[0-9]*)?|\.[0-9]+)"
   "xsd:double"             #"(\+|-)?([0-9]+(\.[0-9]*)?|\.[0-9]+)([Ee](\+|-)?[0-9]+)?|(\+|-)?INF|NaN"
   "xsd:date"               (re-pattern (str year month-day tz "?"))
   "xsd:dateTime"           (re-pattern (str year month-day "T" clock tz "?"))
   "xsd:dateTimeStamp"      (re-pattern (str year month-day "T" clock tz))
   "xsd:time"               (re-pattern (str clock tz "?"))
   "xsd:duration"           (re-pattern (str "-?P((([0-9]+Y([0-9]+M)?([0-9]+D)?|([0-9]+M)([0-9]+D)?|([0-9]+D))(T"
                                             duration-time ")?)|(T" duration-time "))"))
   "xsd:gYear"              (re-pattern (str year tz "?"))
   "xsd:gYearMonth"         (re-pattern (str year "-(0[1-9]|1[0-2])" tz "?"))
   "xsd:anyURI"             #"[^\s]+"})

(def ^:private lang-tag
  "A well-formed language tag (BCP 47, the shape RDF 1.1 asks of `LANGTAG`):
   letters, then `-`-separated subtags of letters and digits, each 1 to 8 long."
  #"[a-zA-Z]{1,8}(-[a-zA-Z0-9]{1,8})*")

(defn typed?
  "True when `x` is a map with `:literal`: a typed literal or a text with a
   language (well formed or not; `check` says whether it is)."
  [x]
  (and (map? x) (contains? x :literal)))

(defn- bad
  "Raises `:graph/bad-literal` with message `msg` and data `data`."
  [msg data]
  (err/raise :graph/bad-literal msg data))

(defn- iri-str?
  "True when `s` is a non-blank absolute IRI without whitespace and not an `xsd:` curie."
  [s]
  (and (string? s)
       (not (str/starts-with? s "xsd:"))
       (boolean (re-matches #"^[A-Za-z][A-Za-z0-9+.-]*:[^\s]+$" s))))

(defn check-iri
  "Returns `{:term iri :iri true}` when `iri` is a valid absolute IRI string;
   else raises `:graph/bad-iri`."
  [iri]
  (if (and (string? iri) (boolean (re-matches #"^[A-Za-z][A-Za-z0-9+.-]*:[^\s]+$" iri)))
    {:term iri :iri true}
    (err/raise :graph/bad-iri
               (str "#iri requires an absolute IRI string without whitespace, got " (pr-str iri))
               {:iri iri})))

(defn check
  "Returns `lit` when it is a valid typed literal or text with a language, else
   raises `:graph/bad-literal`. Valid: exactly the keys `:literal` and one of
   `:datatype` (a name of `datatypes` or an external absolute IRI) or `:lang` (a
   well-formed BCP 47 tag), every value a string, and the lexical form in the
   lexical space of its `xsd:*` datatype when listed in `datatypes`."
  [lit]
  (let [{:keys [literal datatype lang]} lit
        ks (set (keys lit))]
    (cond
      (not (or (= ks #{:literal :datatype}) (= ks #{:literal :lang})))
      (bad (str "a typed literal is {:literal form :datatype \"xsd:…\"} or {:literal text :lang tag}, got "
                (pr-str lit))
           (cond-> {:datatype (str datatype) :lexical (pr-str literal)}
             (contains? lit :lang) (assoc :lang (str lang))))

      (not (string? literal))
      (bad (str "the lexical form of " (or datatype (str "@" lang)) " must be a string, got " (pr-str literal))
           (cond-> {:datatype (if lang "rdf:langString" (str datatype)) :lexical (pr-str literal)}
             lang (assoc :lang (str lang))))

      (contains? lit :lang)
      (if (and (string? lang) (re-matches lang-tag lang))
        lit
        (bad (str "rdf:langString " (pr-str literal) ": " (pr-str lang) " is not a well-formed BCP 47 language tag")
             {:datatype "rdf:langString" :lexical literal :lang (str lang)}))

      :else
      (if-let [rx (get datatypes datatype)]
        (if (re-matches rx literal)
          lit
          (bad (str datatype ": " (pr-str literal) " is not a valid lexical form of " datatype)
               {:datatype datatype :lexical literal}))
        (if (iri-str? datatype)
          lit
          (bad (str (pr-str datatype) " is not an admitted datatype (" (str/join ", " (sort (keys datatypes)))
                    ") or absolute IRI; lexical form " (pr-str literal))
               {:datatype (str datatype) :lexical literal}))))))

(defn typed
  "The checked typed literal `{:literal lexical :datatype datatype}`."
  [datatype lexical]
  (check {:literal lexical :datatype datatype}))

(defn- read-typed-pair
  "Reader of `#typed [\"lexical\" \"<datatype-iri>\"]`: validates the pair and
   returns `{:literal lexical :datatype iri}`."
  [form]
  (when-not (and (vector? form) (= 2 (count form)) (string? (first form)) (iri-str? (second form)))
    (bad (str "#typed expects [\"lexical\" \"<datatype-iri>\"], got " (pr-str form))
         {:datatype (when (and (vector? form) (= 2 (count form))) (str (second form)))
          :lexical (pr-str form)}))
  (typed (second form) (first form)))

(defn with-lang
  "The checked text with a language `{:literal text :lang tag}`."
  [tag text]
  (check {:literal text :lang tag}))

(defn tag-reader
  "The data reader of the tag symbol `tag`, or nil when it is not one of ours:
   `xsd/<type>` reads a lexical form as `xsd:<type>` (an unknown type is
   `:graph/bad-literal`), `lang/<tag>` reads a text with that language, `inst`
   reads its text as an `xsd:dateTime` kept as written, `typed` reads
   `[\"lexical\" \"<IRI>\"]` without XSD lexical check, and `iri` reads
   `\"<IRI>\"` into `{:term iri :iri true}`."
  [tag]
  (let [ns-part (when (symbol? tag) (namespace tag))]
    (cond
      (= "xsd" ns-part) (fn [form] (typed (str "xsd:" (name tag)) form))
      (= "lang" ns-part) (fn [form] (with-lang (name tag) form))
      (= 'inst tag) (fn [form] (typed "xsd:dateTime" form))
      (= 'typed tag) read-typed-pair
      (= 'iri tag) check-iri
      :else nil)))

(defn lexical
  "The lexical form of the typed literal `lit`."
  [lit]
  (:literal lit))

(defn form
  "The text that writes the typed literal `lit` in a declaration:
   `#xsd/date \"2026-11-30\"`, `#lang/es \"creador\"`, or `#typed [\"…\" \"<IRI>\"]`."
  [lit]
  (if-let [lang (:lang lit)]
    (str "#lang/" lang " " (pr-str (:literal lit)))
    (let [dt (str (:datatype lit))]
      (if (str/starts-with? dt "xsd:")
        (str "#xsd/" (subs dt 4) " " (pr-str (:literal lit)))
        (str "#typed [" (pr-str (:literal lit)) " " (pr-str dt) "]")))))
