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

import base64
import io
import itertools
import json
import os
import tempfile
import time
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from typing import Any, Optional
from unittest.mock import MagicMock, call, patch

import requests

from CertoraProver import certoraCloudIO
from Shared import certoraUtils as Util
from Shared import proverCommon
from Shared.test_certoraUtils import Reply, fake_server
from CertoraProver.certoraContextClass import CertoraContext


def make_verification() -> certoraCloudIO.CloudVerification:
    cv = object.__new__(certoraCloudIO.CloudVerification)
    cv.context = CertoraContext(test=None, server=None, url_visibility=None, coinbase_mode=False)
    cv.anonymousKey = cv.presigned_url = cv.msg = ""
    cv.reportUrl = cv.app_report_url = cv.app_jobs_url = ""
    cv.runName = "run1"
    cv.userId = -1
    cv.ZipFilePath = cv.logZipFilePath = Path("nonexistent_test_zip_file")
    return cv


def run_send_verification_request(json_response: dict,
                                  cv: Optional[certoraCloudIO.CloudVerification] = None) -> tuple[bool, str]:
    cv = cv or make_verification()
    with patch.object(certoraCloudIO.CloudVerification, "prepare_auth_data", return_value={}), \
            patch.object(certoraCloudIO.CloudVerification, "verification_request", return_value=object()), \
            patch.object(certoraCloudIO, "parse_json", return_value=json_response):
        out = io.StringIO()
        with redirect_stdout(out):
            result: bool = cv._CloudVerification__send_verification_request("cl_args")  # type: ignore[attr-defined]
        return result, out.getvalue()


class TestSendVerificationRequestMessage(unittest.TestCase):
    def test_prints_server_message_when_present(self) -> None:
        json_response: dict[str, Any] = {
            "anonymousKey": "k", "presigned_url": "u", "userId": 1,
            "message": "Starting job as user a@b.com."}
        result, output = run_send_verification_request(json_response)
        self.assertTrue(result)
        self.assertIn("Starting job as user a@b.com.", output)

    def test_no_output_when_message_missing(self) -> None:
        json_response: dict[str, Any] = {"anonymousKey": "k", "presigned_url": "u", "userId": 1}
        result, output = run_send_verification_request(json_response)
        self.assertTrue(result)
        self.assertEqual(output, "")


APP_REPORT = "https://app.example.com/jobs/run1"
APP_JOBS = "https://app.example.com/jobs"
CLI_REPORT = "https://prover.certora.com/output/1/run1?anonymousKey=k"


def verified_cloud(**app_fields: Any) -> certoraCloudIO.CloudVerification:
    """Returns a CloudVerification after a verify response with the given app link fields and the CLI-built URLs."""
    cv = make_verification()
    json_response: dict[str, Any] = {"anonymousKey": "k", "presigned_url": "u", "userId": 1, **app_fields}
    result, _ = run_send_verification_request(json_response, cv)
    assert result
    cv.set_report_url(cv.userId, cv.anonymousKey)
    cv.done = cv.triggered = False
    return cv


def printed(func: Any, *args: Any) -> str:
    out = io.StringIO()
    with redirect_stdout(out), patch.object(certoraCloudIO.CloudVerification, "check_file_exists", return_value=True):
        func(*args)
    return out.getvalue()


class TestAppLinks(unittest.TestCase):
    def test_app_links_are_printed(self) -> None:
        cv = verified_cloud(reportUrl=APP_REPORT, jobsUrl=APP_JOBS)
        output = printed(cv.print_output_links)
        self.assertIn(f"Manage your jobs at {APP_JOBS}\n", output)
        self.assertIn(f"see verification results at {APP_REPORT}\n", output)
        self.assertIn(f"View the results at {APP_REPORT}\n", printed(cv.print_verification_summary))
        output += printed(cv.print_error_and_status_url, "err")
        self.assertIn(f"For further details visit {APP_REPORT}\n", output)
        self.assertNotIn("anonymousKey", output)

    def test_report_links_when_fields_null_or_absent(self) -> None:
        cases: list[dict[str, Any]] = [{"reportUrl": None, "jobsUrl": None}, {}, {"reportUrl": "", "jobsUrl": 5}]
        for fields in cases:
            with self.subTest(fields=fields):
                cv = verified_cloud(**fields)
                output = printed(cv.print_output_links)
                self.assertIn("Manage your jobs at https://app.certora.com\n", output)
                self.assertIn(f"see verification results at {CLI_REPORT}\n", output)
                self.assertIn(f"View the results at {CLI_REPORT}\n", printed(cv.print_verification_summary))
                self.assertIn(f"For further details visit {CLI_REPORT}\n",
                              printed(cv.print_error_and_status_url, "err"))

    def test_cli_verify_keeps_report_url_internally(self) -> None:
        cv = make_verification()
        cv.vscode_extension_info_writer = MagicMock()
        json_response = {"anonymousKey": "k", "presigned_url": "u", "userId": 1,
                         "reportUrl": APP_REPORT, "jobsUrl": APP_JOBS}
        with patch.object(certoraCloudIO.CloudVerification, "prepare_auth_data", return_value={}), \
                patch.object(certoraCloudIO.CloudVerification, "verification_request", return_value=object()), \
                patch.object(certoraCloudIO, "parse_json", return_value=json_response), \
                patch.object(certoraCloudIO.CloudVerification, "_CloudVerification__compress_zip_files",
                             return_value=True), \
                patch.object(certoraCloudIO.CloudVerification, "_CloudVerification__upload_zip_files",
                             return_value=True), \
                patch.object(certoraCloudIO, "JobList") as job_list_cls, redirect_stdout(io.StringIO()):
            self.assertIsNotNone(cv.cli_verify("cl_args"))
        self.assertEqual(cv.reportUrl, CLI_REPORT)
        self.assertEqual(cv.app_report_url, APP_REPORT)
        self.assertEqual(job_list_cls.return_value.add_job.call_args.args[1], CLI_REPORT)
        cv.vscode_extension_info_writer.add_field.assert_called_once_with("verification_report_url", CLI_REPORT)

    def test_check_zip_stops_before_verification_request(self) -> None:
        cv = make_verification()
        cv.context.test = str(Util.TestValue.CHECK_ZIP)
        with patch.object(certoraCloudIO.CloudVerification, "_CloudVerification__compress_zip_files",
                          return_value=True) as compress, \
                patch.object(certoraCloudIO.CloudVerification, "_CloudVerification__send_verification_request") \
                as send, \
                patch.object(certoraCloudIO.CloudVerification, "_CloudVerification__upload_zip_files") as upload:
            with self.assertRaises(Util.TestResultsReady) as raised:
                cv.cli_verify("cl_args")
        self.assertEqual(raised.exception.data, cv.ZipFilePath)
        compress.assert_called_once()
        send.assert_not_called()
        upload.assert_not_called()

    def test_check_zip_keeps_the_zip_when_the_object_is_freed(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cv = make_verification()
            cv.context.test = str(Util.TestValue.CHECK_ZIP)
            cv.ZipFilePath = Path(tmp) / "run.zip"
            cv.logZipFilePath = Path(tmp) / "run_cli_debug_log.zip"
            cv.ZipFilePath.write_bytes(b"zip")
            cv.logZipFilePath.write_bytes(b"log")
            cv.__del__()
            self.assertTrue(cv.ZipFilePath.exists())
            self.assertFalse(cv.logZipFilePath.exists())

    def test_poll_log_error_prints_app_report_url(self) -> None:
        cv = verified_cloud(reportUrl=APP_REPORT)
        cv.context.key = "key"
        cv.logUrl = "https://api.example.com/logs"
        with patch.object(certoraCloudIO, "send_get_request"), \
                patch.object(certoraCloudIO, "is_success_response", return_value=False) as is_success:
            cv.poll_log()
        self.assertEqual(is_success.call_args.args[1], APP_REPORT)

    def test_missing_output_json_refers_to_app_report_url(self) -> None:
        cv = verified_cloud(reportUrl=APP_REPORT)
        cv.context.key = "key"
        cv.context.no_compare = False
        cv.logUrl = "https://api.example.com/logs"
        cv.expected_filename = "expected.json"
        cv.zipOutputUrl = cv.jsonOutputUrl = ""
        cv.max_attempts_to_fetch_output = cv.delay_fetch_output_seconds = 1
        with patch.object(certoraCloudIO.Ctx, "is_minimal_cli_output", return_value=False), \
                patch.object(certoraCloudIO.CloudVerification, "poll_log"), \
                patch.object(certoraCloudIO.CloudVerification, "print_verification_summary"), \
                patch.object(certoraCloudIO.Util, "get_zip_output_url_file", return_value=MagicMock()), \
                patch.object(certoraCloudIO, "check_results_from_web", return_value=False) as check_results, \
                redirect_stdout(io.StringIO()):
            self.assertFalse(cv.cli_report(MagicMock(), "all"))
        self.assertEqual(check_results.call_args.args[4], APP_REPORT)

    def test_staging_links_stay_on_staging_host(self) -> None:
        cv = make_verification()
        cv.context.server = "staging"
        cv.anonymousKey, cv.userId = "k", 1
        cv.set_report_url(cv.userId, cv.anonymousKey)
        cv.done = cv.triggered = False
        output = printed(cv.print_output_links)
        self.assertIn("Manage your jobs at https://vaas-stg.certora.com\n", output)
        self.assertIn("see verification results at https://vaas-stg.certora.com/output/1/run1?anonymousKey=k\n",
                      output)

    def test_api_calls_stay_on_api_host(self) -> None:
        cv = make_verification()
        cv.set_json_output_url(cv.userId, cv.anonymousKey)
        self.assertEqual(cv.jsonOutputUrl, "https://data-api.certora.com/v1/domain/jobs/run1/f/output.json")
        self.assertEqual(certoraCloudIO.Util.get_api_domain("https://app.certora.com"),
                         "https://data-api.certora.com")

    def test_server_domain(self) -> None:
        get_server_domain = certoraCloudIO.Util.get_server_domain
        self.assertEqual(get_server_domain(None), "https://prover.certora.com")
        self.assertEqual(get_server_domain("production"), "https://prover.certora.com")
        self.assertEqual(get_server_domain("staging"), "https://vaas-stg.certora.com")
        self.assertEqual(get_server_domain("vaas-dev"), "https://vaas-dev.certora.com")

    def test_group_id_url(self) -> None:
        get_group_id_url = certoraCloudIO.Util.get_group_id_url
        self.assertEqual(get_group_id_url("https://prover.certora.com", "g1", api_key=False),
                         "https://prover.certora.com/?groupIds=g1")
        self.assertEqual(get_group_id_url("https://prover.certora.com", "g1", api_key=True),
                         "https://app.certora.com/orgs/default/jobs?group=g1&scope=everyone&range=all")
        self.assertEqual(get_group_id_url("https://custom.certora.com", "g1", api_key=True),
                         "https://custom.certora.com/?groupIds=g1")


API_KEY = "a" * 69
LEGACY_KEY = "0" * 32


def group_link(key: str, server: Optional[str] = None) -> str:
    cv = make_verification()
    cv.context.server = server
    cv.context.group_id = "g1"
    with patch.dict(certoraCloudIO.os.environ, {"CERTORAKEY": key}):
        return cv.get_group_id_url()


class TestGroupLink(unittest.TestCase):
    def test_api_key_gets_app_jobs_list(self) -> None:
        cases = [(None, "https://app.certora.com"), ("staging", "https://dev-zeus.certora.com"),
                 ("vaas-dev", "https://dev-zeus.certora.com")]
        for server, app_domain in cases:
            with self.subTest(server=server):
                self.assertEqual(group_link(API_KEY, server),
                                 f"{app_domain}/orgs/default/jobs?group=g1&scope=everyone&range=all")

    def test_legacy_key_gets_legacy_dashboard(self) -> None:
        cases = [(None, "https://prover.certora.com"), ("staging", "https://vaas-stg.certora.com"),
                 ("vaas-dev", "https://vaas-dev.certora.com")]
        for server, domain in cases:
            with self.subTest(server=server):
                self.assertEqual(group_link(LEGACY_KEY, server), f"{domain}/?groupIds=g1")

    def test_unset_key_gets_legacy_dashboard(self) -> None:
        cv = make_verification()
        cv.context.server = None
        cv.context.group_id = "g1"
        with patch.dict(certoraCloudIO.os.environ):
            certoraCloudIO.os.environ.pop("CERTORAKEY", None)
            self.assertEqual(cv.get_group_id_url(), "https://prover.certora.com/?groupIds=g1")

    def test_api_key_on_server_without_app_gets_legacy_dashboard(self) -> None:
        self.assertEqual(group_link(API_KEY, "custom"), "https://custom.certora.com/?groupIds=g1")


class TestGithubOidcHeaders(unittest.TestCase):
    """With the GitHub OIDC opt-in, each Data API request gets a current token for the selected server."""

    def test_session_auth_sets_token_for_selected_server(self) -> None:
        cv = make_verification()
        cv.context.key = ""
        session = requests.Session()
        session.auth = cv.set_auth_headers
        with patch.dict(os.environ, {Util.GITHUB_OIDC_ENV_VAR: "1"}), \
                patch.object(Util, "get_github_oidc_token", side_effect=["t1", "t2"]) as get_token:
            first = session.prepare_request(requests.Request("GET", "https://data-api.certora.com/v1/domain/jobs/x"))
            second = session.prepare_request(requests.Request("GET", "https://data-api.certora.com/v1/domain/jobs/x"))
        self.assertEqual(first.headers["Authorization"], "Bearer t1")
        self.assertEqual(second.headers["Authorization"], "Bearer t2")
        get_token.assert_called_with("https://data-api.certora.com/ci/github")


def make_jwt(exp: int) -> str:
    def part(data: dict) -> str:
        return base64.urlsafe_b64encode(json.dumps(data).encode()).decode().rstrip("=")
    return f"{part({'alg': 'none'})}.{part({'exp': exp})}.sig"


def fake_response(status_code: int, body: Optional[dict] = None) -> requests.Response:
    response = requests.Response()
    response.status_code = status_code
    response._content = json.dumps(body or {}).encode()
    return response


class TestGithubOidcTokenRetry(unittest.TestCase):
    """The HTTP session retries a failed GitHub OIDC token request, so a poll continues after one 503 status from it."""

    ENV = {Util.GITHUB_OIDC_ENV_VAR: "1", "ACTIONS_ID_TOKEN_REQUEST_URL": "https://token.test/?api=1",
           "ACTIONS_ID_TOKEN_REQUEST_TOKEN": "request-secret"}

    def setUp(self) -> None:
        Util._github_oidc_tokens.clear()
        self.addCleanup(Util._github_oidc_tokens.clear)

    def test_poll_survives_one_503_from_token_endpoint(self) -> None:
        cv = polling_verification()
        cv.context.key = ""
        token = make_jwt(int(time.time()) + 3600)
        with patch.dict(os.environ, self.ENV), \
                fake_server(Reply(503), Reply(200, body=json.dumps({"value": token}).encode()),
                            Reply(200, body=b'{"job_status": "SUCCEEDED"}')) as (make_request, _):
            cv.poll_job_status()
        self.assertEqual(make_request.call_count, 3)
        self.assertEqual(make_request.call_args.kwargs["headers"]["Authorization"], f"Bearer {token}")


def polling_verification() -> certoraCloudIO.CloudVerification:
    cv = make_verification()
    cv.context.key = "key"
    cv.jobDataUrl = "https://data-api.certora.com/v1/domain/jobs/run1"
    cv.log_query_frequency_seconds = cv.sleep_seconds = 0
    cv.queue_wait_minutes = certoraCloudIO.NO_OUTPUT_LIMIT_MINUTES
    cv.max_poll_minutes = certoraCloudIO.MAX_POLLING_TIME_MINUTES
    cv.max_poll_error_msg = cv.max_no_output_error_msg = "limit"
    cv.done = cv.triggered = False
    return cv


class TestPollingRetries(unittest.TestCase):
    def test_poll_get_survives_two_503_and_obeys_retry_after(self) -> None:
        cv = polling_verification()
        busy = Reply(503, {"Retry-After": "5"})
        with fake_server(busy, busy, Reply(200, body=b'{"job_status": "RUNNING"}')) as (make_request, sleep):
            result = certoraCloudIO.send_get_request(cv.jobDataUrl, {}, cv.set_auth_headers)
        self.assertEqual(result, {"job_status": "RUNNING"})
        self.assertEqual(make_request.call_count, 3)
        self.assertEqual(sleep.call_args_list, [call(5), call(5)])

    def test_poll_continues_after_the_session_gives_up(self) -> None:
        cv = polling_verification()
        outcomes = [Reply(503)] * (Util.HTTP_RETRIES + 1) + [Reply(200, body=b'{"job_status": "SUCCEEDED"}')]
        with fake_server(*outcomes) as (make_request, _):
            cv.poll_job_status()
        self.assertEqual(make_request.call_count, Util.HTTP_RETRIES + 2)

    def test_permanent_status_ends_the_poll_without_a_retry(self) -> None:
        for status in (401, 404):
            with self.subTest(status=status):
                cv = polling_verification()
                with fake_server(Reply(status, body=b'{"detail": "no"}')) as (make_request, _), \
                        redirect_stdout(io.StringIO()):
                    with self.assertRaises(requests.exceptions.RequestException):
                        cv.poll_job_status()
                self.assertEqual(make_request.call_count, 1)

    def test_lasting_connection_error_ends_the_wait_after_the_no_output_limit(self) -> None:
        cv = polling_verification()
        clock = itertools.count(0, 400)  # every reading of the clock is 400 seconds later
        with patch.object(requests.Session, "get", side_effect=requests.exceptions.ConnectionError), \
                patch.object(certoraCloudIO.time, "perf_counter", side_effect=lambda: next(clock)), \
                patch.object(certoraCloudIO.time, "sleep"), redirect_stdout(io.StringIO()):
            with self.assertRaises(certoraCloudIO.TimeError):
                cv.poll_job_status()


class TestUpload(unittest.TestCase):
    def test_retry_sends_the_whole_body_again(self) -> None:
        content = b"zip content" * 1000
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "a.zip"
            path.write_bytes(content)
            with fake_server(Reply(503), Reply(200)) as (make_request, _):
                response = certoraCloudIO.CloudVerification.upload("https://upload.example.com/x?sig=1", path)
        assert response is not None
        self.assertEqual(response.status_code, 200)
        self.assertEqual([c.kwargs["body"] for c in make_request.call_args_list], [content, content])


class TestPollingFailureExit(unittest.TestCase):
    def report_after_polling_fails(self, error: BaseException) -> str:
        cv = verified_cloud(reportUrl=APP_REPORT)
        cv.context.key = "key"
        cv.logUrl = "https://api.example.com/logs"
        out = io.StringIO()
        with patch.object(certoraCloudIO.Ctx, "is_minimal_cli_output", return_value=False), \
                patch.object(certoraCloudIO.CloudVerification, "poll_log", side_effect=error), \
                redirect_stdout(out):
            with self.assertRaises(certoraCloudIO.PollingError):
                cv.cli_report(MagicMock(), "all")
        return out.getvalue()

    def test_polling_error_names_the_job_link_and_is_not_a_violation(self) -> None:
        errors = [requests.exceptions.RequestException(), certoraCloudIO.TimeError(), KeyboardInterrupt(),
                  ValueError("bad")]
        for error in errors:
            with self.subTest(error=type(error).__name__):
                output = self.report_after_polling_fails(error)
                self.assertIn(APP_REPORT, output)
                self.assertIn("The job can continue to run on the server.", output)

    def test_missing_output_json_after_a_finished_job_is_a_cloud_error(self) -> None:
        with patch.object(certoraCloudIO, "fetch_results_from_web", return_value=None), \
                self.assertLogs("cloud", "ERROR"):
            with self.assertRaises(certoraCloudIO.PollingError):
                certoraCloudIO.check_results_from_web("https://api.example.com/o.json", 1, 0, "expected.json",
                                                      APP_REPORT)

    def test_empty_log_url_is_a_cloud_error(self) -> None:
        cv = verified_cloud(reportUrl=APP_REPORT)
        cv.logUrl = ""
        with redirect_stdout(io.StringIO()), self.assertRaises(certoraCloudIO.PollingError):
            cv.cli_report(MagicMock(), "all")

    def test_run_remote_maps_a_polling_error_to_the_cloud_error_exit_code(self) -> None:
        context = CertoraContext(compilation_steps_only=False, wait_for_results="all")
        with patch.object(proverCommon.Cv, "validate_certora_key", return_value="key"), \
                patch.object(proverCommon, "CloudVerification") as cloud_cls:
            cloud_cls.return_value.cli_report.side_effect = certoraCloudIO.PollingError
            cloud_cls.return_value.reportUrl = ""
            exit_code, _ = proverCommon.run_remote(context, [], {})
        self.assertEqual(exit_code, proverCommon.CLOUD_ERROR_EXIT_CODE)
        with self.assertRaises(Util.CertoraUserInputError):  # not CertoraFoundViolations
            proverCommon.handle_exit(exit_code, None)


class TestVersionCheck(unittest.TestCase):
    """A failure to read the latest version only gives a warning. It never fails the run."""

    def check_with_response(self, response: requests.Response) -> None:
        context = CertoraContext(test=None, server=None, url_visibility=None, coinbase_mode=False)
        with patch.object(Util, "get_package_and_version", return_value=(True, "certora-cli", "1.2.3")), \
                patch.object(certoraCloudIO.requests, "get", return_value=response), \
                self.assertLogs("cloud", "WARNING") as logs:
            certoraCloudIO.validate_version_and_branch(context)
        self.assertIn("Failed to find the latest package version", logs.output[0])

    def test_error_status_gives_a_warning(self) -> None:
        self.check_with_response(fake_response(503))

    def test_body_without_version_gives_a_warning(self) -> None:
        bodies: list[dict] = [{}, {"info": None}]
        for body in bodies:
            with self.subTest(body=body):
                self.check_with_response(fake_response(200, body))


if __name__ == "__main__":
    unittest.main()
