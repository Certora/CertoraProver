# Force summary test

A summary marked `#[force]` in the summaries file applies even to a function that the prover would otherwise inline,
including one marked `#[inline]` in the inlining file. A summary without `#[force]` of a function that the prover
inlines does not apply. The summaries here only say that the result is a number, so a rule whose callee is summarized
fails, and a rule whose callee is inlined passes.

The executable `./force_summary.so` is pre-built and the build script `./certora_build.sh` only reports where it is.
After changing the code under `src`, rebuild it with `just build-sbf` and commit the new executable.
