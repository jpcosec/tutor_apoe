"""Entry point: ``python -m kimun_semantic`` runs the line protocol on stdio."""

import sys

from .server import serve

if __name__ == "__main__":
    sys.exit(serve(sys.stdin, sys.stdout))
