# Concordance

Concordance is a script that rewrites complex internal function using an LLM
and Concord to verify the rewrites.

> [!IMPORTANT]
> Unlike the rest of the Prover ecosystem: **Concordance requires Python 3.12 or newer.**

## Requirements

- **Python >= 3.12** (see above).
- The packages listed in `requirements.txt` (`pip install -r requirements.txt`). graphcore is
  installed from its GitHub URL, which requires `git`.
- A local installation of the Certora prover (cloud runs are not yet supported).
- A Claude API key: before running the script ensure that `ANTHROPIC_API_KEY` is set in your
  environment.

### Note for contributors

CI lints this directory with Python 3.11 and without graphcore installed (`scripts/python_lint/mypy.ini`
ignores graphcore imports). Code here must therefore parse under Python 3.11, and its uses of
graphcore are not type checked.

## Running the script

The basic usage is via the wrapper script:

`../certoraConcordance.py ./file`

Where `./file` is a file that contains an internal function body that you want rewritten.
By default harness generation uses `claude-sonnet-5-5` and rewriting uses `claude-opus-5-5`;
`--harness-model`/`--rewrite-model` override these. For the other options see
`certoraConcordance.py --help`.

This script needs a local copy of the Certora Prover on your machine. To install one, follow
the [installation instructions](https://github.com/Certora/CertoraProver?tab=readme-ov-file#installation).
A later version can remove this restriction.
