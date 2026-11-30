# Put analytics/ on sys.path so tests can `import scrape` and `import detect`
# when pytest is run from the repo root: pytest analytics/tests
import os
import sys

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))
