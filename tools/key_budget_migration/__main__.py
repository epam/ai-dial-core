"""Entry point for ``python -m tools.key_budget_migration``."""

import sys

from tools.key_budget_migration.cli import main

if __name__ == "__main__":
    sys.exit(main())
