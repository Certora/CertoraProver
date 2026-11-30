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

Finally, this script interacts with the Claude API, and you will need an API key. Before
running the script ensure that `ANTHROPIC_API_KEY` is set in your environment.

## Running the script

The basic usage is via the wrapper script:

`../certoraConcordance.py ./file`

Where `./file` is a file that contains an internal function body that you want rewritten.
By default harness generation uses `claude-sonnet-5-5` and rewriting uses `claude-opus-5-5`;
`--harness-model`/`--rewrite-model` override these. For the other options see
`certoraConcordance.py --help`.

As mentioned above, this script only works if it can run the certora prover locally on your
machine. This restriction is likely to be lifted in the future, but in the meantime, follow
the instructions to get a working local copy of the prover.
