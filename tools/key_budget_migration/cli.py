"""Command-line entry point: ``python -m tools.key_budget_migration {plan,apply}`` (design D1, D13).

Credentials come from the environment, never the command line (so they stay out of shell history
and process listings): ``--base-url`` names Core (or ``DIAL_MIGRATION_BASE_URL``), the token is read
from ``--token-env`` (default ``DIAL_ADMIN_TOKEN``) and sent as ``Authorization: Bearer``, and
``--api-key-env`` switches to the ``api-key`` header.
"""

import argparse
import os
import sys

from tools.key_budget_migration import api

DEFAULT_BASE_URL_ENV = "DIAL_MIGRATION_BASE_URL"
DEFAULT_TOKEN_ENV = "DIAL_ADMIN_TOKEN"
DEFAULT_PLAN_FILE = "key-migration-plan.json"


def build_parser():
    parser = argparse.ArgumentParser(
        prog="python -m tools.key_budget_migration",
        description="Bind a deployment's API keys to budgets before spendingLimits.mode becomes enforce.",
    )
    parser.add_argument("command", choices=("plan", "apply"),
                        help="plan reads and proposes; apply performs the reviewed plan.")
    parser.add_argument("--base-url", default=os.environ.get(DEFAULT_BASE_URL_ENV),
                        help="Core's base URL (or the %s environment variable)." % DEFAULT_BASE_URL_ENV)
    parser.add_argument("--token-env", default=DEFAULT_TOKEN_ENV,
                        help="environment variable holding the admin token (default %s)." % DEFAULT_TOKEN_ENV)
    parser.add_argument("--api-key-env", default=None,
                        help="environment variable holding an admin API key; switches to the api-key header.")
    parser.add_argument("--file-config", default=None,
                        help="the deployment's aidial.config.json, when it declares file keys.")
    parser.add_argument("--out", default=None,
                        help="the plan file to write (plan) or read (apply); default %s." % DEFAULT_PLAN_FILE)
    parser.add_argument("--force", action="store_true",
                        help="plan: overwrite an existing plan file (refused by default, so a "
                             "reviewed plan's hand edits are not silently lost).")
    parser.add_argument("--dry-run", action="store_true",
                        help="apply: check preconditions and report, write nothing.")
    parser.add_argument("--allow-base-url-mismatch", action="store_true",
                        help="apply: proceed when the plan's baseUrl differs from --base-url "
                             "(a plan made against staging applied to production); refused by default.")
    parser.add_argument("--report-out", default=None,
                        help="apply: the run report path (default <plan filename>-report.json beside the plan).")
    return parser


def _client(args):
    if not args.base_url:
        raise api.NetworkError(
            "--base-url is required (or set %s)" % DEFAULT_BASE_URL_ENV)
    header_name, header_value = api.resolve_credential(
        token_env=args.token_env, api_key_env=args.api_key_env)
    return api.CoreClient(args.base_url, header_name, header_value)


def main(argv=None):
    parser = build_parser()
    args = parser.parse_args(argv)
    # Import here so `--help` and argument errors never import the plan/apply machinery.
    from tools.key_budget_migration import apply as apply_command
    from tools.key_budget_migration import plan as plan_command

    try:
        client = _client(args)
    except api.NetworkError as error:
        print("error: %s" % error, file=sys.stderr)
        return 1

    # a plain-http base URL is a warning, not a refusal: the credential is sent either way, and the
    # operator should know it travels unencrypted (D13 review nit)
    warning = api.warn_on_plain_http(client.base_url)
    if warning:
        print(warning, file=sys.stderr)

    if args.command == "plan":
        return plan_command.run(client, args)
    return apply_command.run(client, args)
