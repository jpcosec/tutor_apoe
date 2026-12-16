"""kimun's long-lived semantic adapter.

One process speaks one JSON request per line on stdin and answers one JSON line
per request on stdout, in order (stderr only carries logs). It wraps existing
engines instead of reimplementing them (owner, 2026-12-01): rdflib, owlrl,
pySHACL and pyoxigraph. The Clojure side is kimun.lib.rdf.process.
"""

__all__ = ["ops", "server"]
