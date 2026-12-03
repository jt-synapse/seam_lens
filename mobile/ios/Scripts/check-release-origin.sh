#!/bin/sh
set -eu
if [ "${CONFIGURATION:-}" = Release ]; then
    /usr/bin/python3 - <<'PY'
import os
import sys
from urllib.parse import urlsplit

value = os.environ.get("SEAMLENS_ORIGIN", "")
try:
    origin = urlsplit(value)
    valid = (origin.scheme == "https" and origin.hostname and origin.username is None
             and origin.password is None and origin.path in ("", "/") and "?" not in value
             and "#" not in value and not any(c.isspace() for c in value))
    if origin.port is not None:
        valid = valid and origin.port > 0
except ValueError:
    valid = False
if not valid:
    sys.exit("error: Set SEAMLENS_ORIGIN to an HTTPS origin such as https://catalog.example before building Release.")
PY
fi
