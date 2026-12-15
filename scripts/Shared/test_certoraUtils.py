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
import json
import os
import time
import unittest
from contextlib import contextmanager
from typing import Any, Dict, Iterator, NamedTuple, Tuple, Union
from unittest.mock import MagicMock, patch

import requests
from urllib3.exceptions import ReadTimeoutError
from urllib3.response import HTTPResponse

from CertoraProver import certoraContextValidator as Cv
from CertoraProver import certoraJobList
from Shared import certoraUtils as Util

API_DOMAIN = "https://data-api.certora.com"
AUDIENCE = f"{API_DOMAIN}/ci/github"
GITHUB_ENV = {
    Util.GITHUB_OIDC_ENV_VAR: "1",
    "ACTIONS_ID_TOKEN_REQUEST_URL": "https://github.example.com/token?api-version=2.0",
    "ACTIONS_ID_TOKEN_REQUEST_TOKEN": "request-token",
}


def make_jwt(exp: float) -> str:
    """Returns an unsigned JWT with the given `exp` claim and no base64 padding, as GitHub sends it."""
    payload = base64.urlsafe_b64encode(json.dumps({"exp": int(exp)}).encode()).decode().rstrip("=")
    return f"header.{payload}.signature"


def github_response(token: str) -> MagicMock:
    response = MagicMock()
    response.json.return_value = {"value": token}
    return response


class Reply(NamedTuple):
    status: int
    headers: Dict[str, str] = {}
    body: bytes = b"{}"


@contextmanager
def fake_server(*outcomes: Union[Reply, Exception]) -> Iterator[Tuple[MagicMock, MagicMock]]:
    """
    Replaces the socket layer of urllib3. Each request that the HTTP session sends gets the next outcome: a Reply, or an
    exception to raise. The real HTTPAdapter and Retry objects of the session run. The context manager gives the mock
    of the send and the mock of the sleep.
    """
    remaining = iter(outcomes)

    def send(_conn: Any, _method: str, _url: str, **_kwargs: Any) -> HTTPResponse:
        outcome = next(remaining)
        if isinstance(outcome, Exception):
            raise outcome
        return HTTPResponse(body=io.BytesIO(outcome.body), status=outcome.status, headers=outcome.headers,
                            preload_content=False)

    no_proxy = {k: v for k, v in os.environ.items() if not k.lower().endswith("_proxy")}
    with patch.dict(os.environ, no_proxy, clear=True), \
            patch("urllib3.connectionpool.HTTPConnectionPool._make_request", side_effect=send) as make_request, \
            patch("urllib3.util.retry.time.sleep") as sleep:
        yield make_request, sleep


def env_without_opt_in() -> Dict[str, str]:
    return {k: v for k, v in os.environ.items() if k != Util.GITHUB_OIDC_ENV_VAR}


class TestGithubOidcToken(unittest.TestCase):
    def setUp(self) -> None:
        Util._github_oidc_tokens.clear()

    def test_requests_token_with_audience_and_caches_it(self) -> None:
        token = make_jwt(time.time() + 300)
        with patch.dict(os.environ, GITHUB_ENV), \
                patch.object(requests.Session, "get", return_value=github_response(token)) as get:
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), token)
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), token)
        get.assert_called_once_with(
            "https://github.example.com/token?api-version=2.0"
            "&audience=https%3A%2F%2Fdata-api.certora.com%2Fci%2Fgithub",
            headers={"Authorization": "bearer request-token"}, timeout=30)

    def test_gets_new_token_when_less_than_200_seconds_remain(self) -> None:
        old_token = make_jwt(time.time() + 199)
        new_token = make_jwt(time.time() + 300)
        with patch.dict(os.environ, GITHUB_ENV), \
                patch.object(requests.Session, "get",
                             side_effect=[github_response(old_token), github_response(new_token)]) as get:
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), old_token)
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), new_token)
        self.assertEqual(get.call_count, 2)


class TestApiHeaders(unittest.TestCase):
    def test_key_without_opt_in(self) -> None:
        with patch.dict(os.environ, env_without_opt_in(), clear=True), patch.object(requests.Session, "get") as get:
            headers = Util.api_headers("key1", API_DOMAIN)
        self.assertEqual(headers["Authorization"], "Bearer key1")
        self.assertIn("User-Agent", headers)
        get.assert_not_called()


class TestJobListDownload(unittest.TestCase):
    def setUp(self) -> None:
        Util._github_oidc_tokens.clear()

    def test_download_sends_oidc_token_for_the_data_api_host(self) -> None:
        token = make_jwt(time.time() + 300)
        download = MagicMock(status_code=404)
        url = f"{API_DOMAIN}/v1/domain/jobs/job-1/f/output.json"
        with patch.dict(os.environ, GITHUB_ENV), \
                patch.object(requests.Session, "get", side_effect=[github_response(token), download]) as get:
            certoraJobList.download_asset(url, "output.json")
        self.assertIn("audience=https%3A%2F%2Fdata-api.certora.com%2Fci%2Fgithub", get.call_args_list[0].args[0])
        self.assertEqual(get.call_args_list[1].args[0], url)
        self.assertEqual(get.call_args_list[1].kwargs["headers"]["Authorization"], f"Bearer {token}")


URL = "https://api.example.com/v1/domain/jobs/run1"


class TestHttpSession(unittest.TestCase):
    def test_permanent_status_is_not_retried(self) -> None:
        for status in (400, 401, 403, 404, 409, 426):
            with self.subTest(status=status), fake_server(Reply(status)) as (make_request, sleep):
                self.assertEqual(Util.http_session().get(URL, timeout=10).status_code, status)
                self.assertEqual(make_request.call_count, 1)
                sleep.assert_not_called()

    def test_strict_session_retries_only_429_and_503(self) -> None:
        for status in (429, 503):
            with self.subTest(status=status), fake_server(Reply(status), Reply(200)) as (make_request, _):
                self.assertEqual(Util.http_session(idempotent=False).put(URL, timeout=10).status_code, 200)
                self.assertEqual(make_request.call_count, 2)
        for status in (500, 502, 504, 522):
            with self.subTest(status=status), fake_server(Reply(status)) as (make_request, _):
                self.assertEqual(Util.http_session(idempotent=False).put(URL, timeout=10).status_code, status)
                self.assertEqual(make_request.call_count, 1)

    def test_strict_session_does_not_retry_a_read_timeout(self) -> None:
        with fake_server(ReadTimeoutError(MagicMock(), URL, "read timed out"), Reply(200)) as (make_request, _):
            with self.assertRaises(requests.exceptions.ReadTimeout):
                Util.http_session(idempotent=False).put(URL, timeout=10)
        self.assertEqual(make_request.call_count, 1)

    def test_default_session_retries_a_read_timeout(self) -> None:
        with fake_server(ReadTimeoutError(MagicMock(), URL, "read timed out"), Reply(200)) as (make_request, _):
            self.assertEqual(Util.http_session().get(URL, timeout=10).status_code, 200)
        self.assertEqual(make_request.call_count, 2)


class TestCredentialHostGuard(unittest.TestCase):
    AUTH = {"Authorization": "Bearer secret-token"}

    def test_redirect_to_another_host_carries_no_credential(self) -> None:
        redirect = Reply(302, {"Location": "https://other.example.org/file"})
        with fake_server(redirect, Reply(200)) as (make_request, _):
            response = Util.http_session().get(API_DOMAIN + "/v1/file", headers=self.AUTH, timeout=10)
        self.assertEqual(response.status_code, 200)
        first, second = [c.kwargs["headers"] for c in make_request.call_args_list]
        self.assertIn("Authorization", first)
        self.assertNotIn("Authorization", second)

    def test_credential_to_another_host_is_refused_and_not_sent(self) -> None:
        for url in ("https://api.example.com/x", "https://evilcertora.com/x", "https://certora.com.example.com/x"):
            with self.subTest(url=url), fake_server(Reply(200)) as (make_request, _):
                with self.assertRaises(Util.CertoraUserInputError) as ctx:
                    Util.http_session().get(url, headers=self.AUTH, timeout=10)
                self.assertNotIn("secret-token", str(ctx.exception))
                make_request.assert_not_called()

    def test_credential_to_a_certora_host_is_sent(self) -> None:
        for session in (Util.http_session(), Util.http_session(idempotent=False)):
            for url in ("https://certora.com/x", "https://data-api.certora.com/x"):
                with self.subTest(url=url), fake_server(Reply(200)) as (make_request, _):
                    self.assertEqual(session.get(url, headers=self.AUTH, timeout=10).status_code, 200)
                    self.assertEqual(make_request.call_count, 1)


class TestGithubOidcTokenRetry(unittest.TestCase):
    def setUp(self) -> None:
        Util._github_oidc_tokens.clear()
        self.addCleanup(Util._github_oidc_tokens.clear)

    def test_persistent_failure_raises_with_the_status_code(self) -> None:
        with patch.dict(os.environ, GITHUB_ENV), patch.object(requests.Session, "get",
                                                              return_value=MagicMock(ok=False, status_code=503)):
            with self.assertRaises(Util.CertoraUserInputError) as ctx:
                Util.get_github_oidc_token(AUDIENCE)
        self.assertIn("503", str(ctx.exception))
        self.assertNotIn("request-token", str(ctx.exception))

    def test_4xx_is_not_retried(self) -> None:
        with patch.dict(os.environ, GITHUB_ENV), fake_server(Reply(403), Reply(200)) as (make_request, _):
            with self.assertRaises(Util.CertoraUserInputError):
                Util.get_github_oidc_token(AUDIENCE)
        self.assertEqual(make_request.call_count, 1)


class TestValidateCertoraKey(unittest.TestCase):
    def test_skips_key_check_with_opt_in(self) -> None:
        env = {k: v for k, v in os.environ.items() if k != Cv.KEY_ENV_VAR}
        with patch.dict(os.environ, {**env, Util.GITHUB_OIDC_ENV_VAR: "1"}, clear=True):
            self.assertEqual(Cv.validate_certora_key(), "")


if __name__ == "__main__":
    unittest.main()
