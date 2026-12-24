"""One-time operator tool that binds every API key of a deployment to a budget (issue #2438).

The tool runs two commands against Core's admin API: ``plan`` reads the keys, roles and policies
and writes a proposal file, ``apply`` performs the writes the reviewed plan describes. It is
standard-library only, so an operator can run it on a deployment host without ``pip install``
(design D1). See ``docs/key-migration.md`` for the runbook.
"""

# The tool's version, recorded in the run report (design D15). Bump it when the plan or report
# shape changes. 1.1.0 adds the report's unboundKeysStatus field and the rebind/robustness fixes.
__version__ = "1.1.0"
