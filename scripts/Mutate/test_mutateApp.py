#     The Certora Prover
#     Copyright (C) 2025  Certora Ltd.
#
#     This program is free software: you can redistribute it and/or modify
#     it under the terms of the GNU General Public License as published by
#     the Free Software Foundation, version 3 of the License.
#
#     This program is distributed in the hope that it will be useful,
#     but WITHOUT ANY WARRANTY; without even the implied warranty of
#     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
#     GNU General Public License for more details.
#
#     You should have received a copy of the GNU General Public License
#     along with this program.  If not, see <https://www.gnu.org/licenses/>.

import io
import os
import unittest
from collections import UserDict
from contextlib import redirect_stdout
from types import SimpleNamespace
from typing import Any, Dict, List
from unittest.mock import MagicMock, patch


from CertoraProver.certoraContextClass import CertoraContext
from Mutate import mutateApp
from Mutate import mutateConstants as MConstants
from Shared import certoraUtils as Util
from Shared import certoraValidateFuncs as Vf
from Shared.test_certoraUtils import Reply, fake_server

APP_MUTATION = "https://app.example.com/mutations/m1"
JOB_UUID = "0f6e2b1c-3a4d-4e5f-8a9b-0c1d2e3f4a5b"


def notification_after_initiate(resp_obj: Dict[str, Any]) -> str:
    """Runs the initiate request with the given response body, then returns the notification message."""
    app = object.__new__(mutateApp.MutateApp)
    app.mutation_url = ''
    app.orig_run = app.msg = None
    app.server = MConstants.PRODUCTION
    web_utils = MagicMock()
    web_utils.mutation_test_id_url = "https://data-api.certora.com/v1/domain/mutation-tests/initiate/"
    web_utils.put_json_request_with_timeout.return_value.status_code = 200
    web_utils.put_json_request_with_timeout.return_value.json.return_value = {
        MConstants.ID: "id1", MConstants.COLLECT_SIGNED_URL: "https://upload.example.com", **resp_obj}
    assert app.get_mutation_test_id_request(web_utils, 3) == ("id1", "https://upload.example.com")
    out = io.StringIO()
    with redirect_stdout(out):
        app.print_notification_msg()
    return out.getvalue()


class TestMutationAppLink(unittest.TestCase):
    def test_prints_mutation_url(self) -> None:
        output = notification_after_initiate({"mutationUrl": APP_MUTATION})
        self.assertIn(f"progress at {APP_MUTATION}\n", output)
        self.assertNotIn(MConstants.MUTATION_DASHBOARD_PRODUCTION, output)

    def test_prints_dashboard_when_mutation_url_null_or_absent(self) -> None:
        cases: List[Dict[str, Any]] = [{"mutationUrl": None}, {}]
        for resp_obj in cases:
            with self.subTest(resp_obj=resp_obj):
                output = notification_after_initiate(resp_obj)
                self.assertIn(f"progress at {MConstants.MUTATION_DASHBOARD_PRODUCTION}\n", output)

    def test_legacy_host_in_mutation_url_moves_to_app(self) -> None:
        output = notification_after_initiate({"mutationUrl": "https://prover.certora.com/orgs/acme/mutations/m1"})
        self.assertIn("progress at https://app.certora.com/orgs/acme/mutations/m1\n", output)


def app_with_orig_run(orig_run: str, server: Any = None) -> mutateApp.MutateApp:
    """Runs MutateApp.__init__ with the given --orig_run link and --server, and no conf file."""
    def set_args(app: mutateApp.MutateApp, _args_list: List[str]) -> None:
        app.orig_run = orig_run
        app.server = server

    with patch.object(mutateApp.MutateApp, "get_args", set_args), \
            patch.object(mutateApp.MutateApp, "read_conf_file"):
        return mutateApp.MutateApp(["--orig_run", orig_run])


class TestOrigRunAppLinks(unittest.TestCase):
    def test_validator_accepts_app_and_legacy_report_links(self) -> None:
        for url in [f"https://app.certora.com/orgs/acme/jobs/{JOB_UUID}/report",
                    f"https://app.certora.com/orgs/acme/jobs/{JOB_UUID}",
                    f"https://dev-zeus.certora.com/orgs/acme/jobs/{JOB_UUID}/report/",
                    "https://prover.certora.com/output/1/abc123?anonymousKey=k"]:
            with self.subTest(url=url):
                self.assertEqual(Vf.validate_orig_run(url), url)

    def test_validator_rejects_other_hosts_and_paths(self) -> None:
        for url in [f"https://example.com/orgs/acme/jobs/{JOB_UUID}/report",
                    "https://app.certora.com/orgs/acme/jobs/abc123/report",
                    f"https://app.certora.com/orgs/acme/jobs/{JOB_UUID.replace('-', 'x')}/report",
                    f"https://app.certora.com/orgs/a.b/jobs/{JOB_UUID}/report",
                    f"https://app.certora.com/orgs/acme/jobs/{JOB_UUID}/rules"]:
            with self.subTest(url=url), self.assertRaises(Util.CertoraUserInputError):
                Vf.validate_orig_run(url)

    def test_app_link_on_production_reads_the_production_api(self) -> None:
        app = app_with_orig_run(f"https://app.certora.com/orgs/acme/jobs/{JOB_UUID}/report")
        self.assertEqual(app.server, MConstants.PRODUCTION)
        self.assertEqual(mutateApp.WebFetcher.build_job_url(app.orig_run_fetch_url(), "/f/outputs"),
                         f"https://data-api.certora.com/v1/domain/jobs/{JOB_UUID}/f/outputs")

    def test_dev_zeus_link_reads_the_api_of_the_chosen_server(self) -> None:
        cases = [(MConstants.STAGING, "data-api-stg.certora.com"), (MConstants.DEV, "data-api-dev.certora.com")]
        for server, api_host in cases:
            with self.subTest(server=server):
                url = f"https://dev-zeus.certora.com/orgs/acme/jobs/{JOB_UUID}/report"
                app = app_with_orig_run(url, server)
                self.assertEqual(mutateApp.WebFetcher.build_job_url(app.orig_run_fetch_url()),
                                 f"https://{api_host}/v1/domain/jobs/{JOB_UUID}")
                # The CLI shows and stores the link of the user.
                self.assertEqual(app.orig_run, url)

    def test_dev_zeus_link_needs_staging_or_dev_server(self) -> None:
        for server in [None, MConstants.PRODUCTION]:
            with self.subTest(server=server), self.assertRaises(Util.CertoraUserInputError):
                app_with_orig_run(f"https://dev-zeus.certora.com/orgs/acme/jobs/{JOB_UUID}/report", server)

    def test_legacy_link_is_unchanged(self) -> None:
        url = "https://vaas-stg.certora.com/output/1/abc123"
        app = app_with_orig_run(url)
        self.assertEqual((app.server, app.orig_run), (MConstants.STAGING, url))
        self.assertEqual(mutateApp.WebFetcher.build_job_url(url),
                         "https://data-api-stg.certora.com/v1/domain/jobs/abc123")


class TestLinkForKey(unittest.TestCase):
    JOB_HEX = JOB_UUID.replace("-", "")

    def link(self, key: str, link: str) -> str:
        with patch.dict(os.environ, {mutateApp.KEY_ENV_VAR: key}):
            return mutateApp.link_for_key(link)

    def test_api_key_gets_the_app_report_link(self) -> None:
        cases = [(f"https://prover.certora.com/jobStatus/1/{self.JOB_HEX}?anonymousKey=k", "app.certora.com"),
                 (f"https://vaas-stg.certora.com/output/1/{self.JOB_HEX}", "dev-zeus.certora.com"),
                 (f"https://app.certora.com/orgs/acme/jobs/{JOB_UUID}/report", "app.certora.com")]
        for link, app_host in cases:
            with self.subTest(link=link):
                self.assertEqual(self.link("a" * 69, link),
                                 f"https://{app_host}/orgs/default/jobs/{JOB_UUID}/report")

    def test_legacy_key_and_other_links_are_unchanged(self) -> None:
        cases = [("0" * 32, f"https://prover.certora.com/output/1/{self.JOB_HEX}"),
                 ("a" * 69, f"https://custom.certora.com/output/1/{self.JOB_HEX}"),
                 ("a" * 69, "https://prover.certora.com/unknown")]
        for key, link in cases:
            with self.subTest(key=key, link=link):
                self.assertEqual(self.link(key, link), link)


class TestGithubOidcHeaders(unittest.TestCase):
    def test_token_audience_is_the_data_api_host_of_the_url(self) -> None:
        with patch.dict(os.environ, {Util.GITHUB_OIDC_ENV_VAR: "1"}), \
                patch.object(Util, "get_github_oidc_token", return_value="oidc") as get_token:
            headers = mutateApp.auth_headers("https://app.certora.com/output/1/abc?anonymousKey=k")
        self.assertEqual(headers["Authorization"], "Bearer oidc")
        get_token.assert_called_once_with("https://data-api.certora.com/ci/github")

    def test_orig_run_download_uses_chosen_server_for_oidc(self) -> None:
        for server, host in [(MConstants.STAGING, "data-api-stg.certora.com"),
                             (MConstants.DEV, "data-api-dev.certora.com")]:
            with self.subTest(server=server):
                app = app_with_orig_run(f"https://dev-zeus.certora.com/orgs/acme/jobs/{JOB_UUID}/report", server)
                app.max_timeout_attempts_count = 1
                app.request_timeout = 1
                url = f"https://{host}/v1/domain/jobs/{JOB_UUID}/f/outputs"
                with patch.dict(os.environ, {Util.GITHUB_OIDC_ENV_VAR: "1", mutateApp.KEY_ENV_VAR: ""}), \
                        patch.object(Util, "get_github_oidc_token", return_value="oidc") as get_token, \
                        patch.object(mutateApp.WebUtils, "get_response_with_timeout", return_value=None) as get:
                    with self.assertRaises(RuntimeError):
                        app.fetch_and_extract_inputs_dir_from_orig_run()
                get_token.assert_called_once_with(f"https://{host}/ci/github")
                self.assertEqual(get.call_args.args[0], url)
                self.assertIn("Authorization", get.call_args.kwargs["headers"])


def app_with_conf(conf: Dict[str, Any]) -> mutateApp.MutateApp:
    app = object.__new__(mutateApp.MutateApp)
    app.prover_context = CertoraContext(**conf)
    return app


class TestSorobanDetection(unittest.TestCase):
    def test_conf_with_only_solidity_mutations_is_evm(self) -> None:
        for mutations in [{"gambit": {"filename": "C.sol", "num_mutants": 2},
                           "manual_mutants": [{"file_to_mutate": "C.sol", "mutants_location": "mutations"}]},
                          {"gambit": [{"filename": "C.sol"}]},
                          {"manual_mutants": [{"file_to_mutate": "C.sol", "mutants_location": "mutations"}]}]:
            with self.subTest(mutations=mutations):
                self.assertFalse(app_with_conf({"mutations": mutations}).is_soroban_run())

    def test_conf_with_only_rust_mutations_is_soroban(self) -> None:
        for key in ["manual_mutants", "universal_mutator"]:
            with self.subTest(key=key):
                mutations = {key: [{"file_to_mutate": "src/lib.rs", "mutants_location": "mutants"}]}
                self.assertTrue(app_with_conf({"mutations": mutations}).is_soroban_run())

    def test_build_script_wins_over_mutated_files(self) -> None:
        app = app_with_conf({"build_script": "build.sh", "mutations": {"gambit": {"filename": "C.sol"}}})
        self.assertTrue(app.is_soroban_run())

    def test_evm_conf_is_evm(self) -> None:
        self.assertFalse(app_with_conf({"files": ["C.sol"], "verify": "C:c.spec"}).is_soroban_run())


class TestInitiateRetries(unittest.TestCase):
    """The initiate request creates a mutation test, so the session repeats it only when the server did not run it."""

    def initiate(self) -> Any:
        web_utils = mutateApp.WebUtils(SimpleNamespace(request_timeout=5, server=MConstants.PRODUCTION))
        return web_utils.put_json_request_with_timeout(web_utils.mutation_test_id_url, {"mutants_number": 3},
                                                       headers=UserDict())

    def test_500_is_not_retried(self) -> None:
        with fake_server(Reply(500), Reply(200)) as (make_request, _):
            self.assertEqual(self.initiate().status_code, 500)
        self.assertEqual(make_request.call_count, 1)


if __name__ == "__main__":
    unittest.main()
