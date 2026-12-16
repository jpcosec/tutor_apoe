"""The line protocol: one JSON request per line in, one JSON answer per line out.

Request  {"id": n, "op": s, "args": {...}}
Answer   {"id": n, "ok": true, "result": {...}}
      or {"id": n, "ok": false, "error": {"type": s, "message": s, "line": n|null}}

Error types: "parse-error" (the text does not read in its format), "bad-request"
(the request is not what the op expects) and "unknown-op". Anything else that
breaks inside an op is answered as "internal" so the process keeps serving.
"""

import json
import logging
import os
import sys

from . import ops

log = logging.getLogger("kimun_semantic")


def _error(req_id, kind, message, line=None):
    return {"id": req_id, "ok": False,
            "error": {"type": kind, "message": message, "line": line}}


def handle(raw):
    """The answer (a dict) to one request line ``raw``."""
    try:
        req = json.loads(raw)
    except ValueError as e:
        return _error(None, "bad-request", f"request is not JSON: {e}")
    if not isinstance(req, dict):
        return _error(None, "bad-request", "request must be a JSON object")
    req_id = req.get("id")
    op = req.get("op")
    args = req.get("args", {})
    if args is None:
        args = {}
    if not isinstance(op, str):
        return _error(req_id, "bad-request", "request needs a string \"op\"")
    if not isinstance(args, dict):
        return _error(req_id, "bad-request", "\"args\" must be a JSON object")
    fn = ops.OPS.get(op)
    if fn is None:
        return _error(req_id, "unknown-op",
                      f"unknown op {op!r}; known: {', '.join(sorted(ops.OPS))}")
    try:
        return {"id": req_id, "ok": True, "result": fn(args)}
    except ops.OpError as e:
        return _error(req_id, e.kind, str(e), e.line)
    except Exception as e:  # noqa: BLE001 - the process must keep serving
        log.exception("op %s failed", op)
        return _error(req_id, "internal", f"{type(e).__name__}: {e}")


def serve(inp, out):
    """Serves requests from ``inp`` until EOF, answering on ``out``; returns 0.
    Logs go to stderr at ``$KIMUN_SEMANTIC_LOG`` (WARNING by default)."""
    level = os.environ.get("KIMUN_SEMANTIC_LOG", "WARNING").upper()
    logging.basicConfig(stream=sys.stderr, level=getattr(logging, level, logging.WARNING),
                        format="kimun_semantic %(levelname)s %(message)s")
    log.info("ready")
    for raw in iter(inp.readline, ""):
        if not raw.strip():
            continue
        answer = handle(raw)
        out.write(json.dumps(answer, ensure_ascii=False, sort_keys=True) + "\n")
        out.flush()
    log.info("stdin closed, exiting")
    return 0
