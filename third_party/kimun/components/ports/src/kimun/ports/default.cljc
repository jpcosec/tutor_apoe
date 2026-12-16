(ns kimun.ports.default
  "The standard host for Babashka/JVM (and, once host parity lands, Node):
   composes the port implementations of `kimun.kernel.ports.*` into the `host` value
   the kernel receives (docs/v2/03 §1)."
  (:require [kimun.ports.hash :as hash]
            [kimun.ports.lazy :as lazy]
            [kimun.ports.text :as text]
            [kimun.ports.ulid :as ulid]))

(def host
  "`{:hasher :text :ids :segmenter :lazy-maps}` — SHA-256, NFC and graphemes via
   the platform, ULIDs, and the optional lazy-map port (absent where the
   platform has none: the kernel then keeps eager maps)."
  {:hasher    hash/sha-256
   :text      text/normalizer
   :ids       ulid/minter
   :segmenter text/segmenter
   :lazy-maps lazy/maps})
