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
import json
import os
import time
import unittest
from typing import Dict
from unittest.mock import MagicMock, patch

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


def env_without_opt_in() -> Dict[str, str]:
    return {k: v for k, v in os.environ.items() if k != Util.GITHUB_OIDC_ENV_VAR}


class TestGithubOidcToken(unittest.TestCase):
    def setUp(self) -> None:
        Util._github_oidc_tokens.clear()

    def test_requests_token_with_audience_and_caches_it(self) -> None:
        token = make_jwt(time.time() + 300)
        with patch.dict(os.environ, GITHUB_ENV), \
                patch.object(Util.requests, "get", return_value=github_response(token)) as get:
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), token)
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), token)
        get.assert_called_once_with(
            "https://github.example.com/token?api-version=2.0"
            "&audience=https%3A%2F%2Fdata-api.certora.com%2Fci%2Fgithub",
            headers={"Authorization": "bearer request-token"}, timeout=30)

    def test_gets_new_token_when_less_than_60_seconds_remain(self) -> None:
        old_token = make_jwt(time.time() + 59)
        new_token = make_jwt(time.time() + 300)
        with patch.dict(os.environ, GITHUB_ENV), \
                patch.object(Util.requests, "get",
                             side_effect=[github_response(old_token), github_response(new_token)]) as get:
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), old_token)
            self.assertEqual(Util.get_github_oidc_token(AUDIENCE), new_token)
        self.assertEqual(get.call_count, 2)


class TestApiHeaders(unittest.TestCase):
    def test_key_without_opt_in(self) -> None:
        with patch.dict(os.environ, env_without_opt_in(), clear=True), patch.object(Util.requests, "get") as get:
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
                patch.object(Util.requests, "get", side_effect=[github_response(token), download]) as get:
            certoraJobList.download_asset(url, "output.json")
        self.assertIn("audience=https%3A%2F%2Fdata-api.certora.com%2Fci%2Fgithub", get.call_args_list[0].args[0])
        self.assertEqual(get.call_args_list[1].args[0], url)
        self.assertEqual(get.call_args_list[1].kwargs["headers"]["Authorization"], f"Bearer {token}")


class TestValidateCertoraKey(unittest.TestCase):
    def test_skips_key_check_with_opt_in(self) -> None:
        env = {k: v for k, v in os.environ.items() if k != Cv.KEY_ENV_VAR}
        with patch.dict(os.environ, {**env, Util.GITHUB_OIDC_ENV_VAR: "1"}, clear=True):
            self.assertEqual(Cv.validate_certora_key(), "")


if __name__ == "__main__":
    unittest.main()
