# Architecture rules as tests

`shared/src/desktopTest/kotlin/com/ampairs/architecture/ArchitectureRulesTest.kt` checks the source of
every module against `.claude/rules.md`: no `java.*` in `commonMain`, no hardcoded text, currency or URL,
no `@Database` in a feature, no destructive migration, no API in a repository, no feature depending on
another feature's implementation, and so on. The rules and what to do instead are listed at `RULES`.

```bash
./gradlew :shared:desktopTest --tests '*ArchitectureRulesTest'
```

## Tolerated violations

`shared/src/desktopTest/resources/architecture/known-violations.txt` counts, per rule and file, the
violations that existed when the rule was introduced. A file may not get more. The counts should only shrink.

- **The test reports a violation:** change the code. Do not raise the count. If the code is right and the
  rule is wrong, that is a decision for the repository owner.
- **You fixed a violation:** the list is out of date and the test says so. Refresh it and commit the result:

  ```bash
  ./gradlew :shared:desktopTest --tests '*ArchitectureRulesTest' -PupdateArchRules
  ```

  This lowers counts but never raises them. After moving a file, move its line by hand.
- **You added a rule:** add an example to the test, then run the same command once to record what exists.

## Coverage

PR CI also requires tests for 60% of the code lines a PR adds or edits in `commonMain` and `desktopMain`.
Composables do not count, and PRs with fewer than 10 such lines always pass.
