# Regenerating the baseline profile

The profile (`app/src/main/baseline-prof.txt`) must come from the RELEASE code: the minified release classes are what the
profile is installed for. The `benchmark` build type is the release build signed with the debug key (so an emulator can
install it) plus the debug-only seed receiver; it is never shipped.

1. GitHub Actions, workflow "Perf", Run workflow with "Also capture the baseline profile" on. It runs
   `./gradlew assembleBenchmark` and `scripts/ci/emulator_perf.sh` with `BUILD=benchmark`.
2. Download the `jubudu-perf` artifact and copy `baseline-prof.txt` over `app/src/main/baseline-prof.txt`.
3. Commit it only after the numbers in `numbers.txt` show a start-up that is not slower than before.
