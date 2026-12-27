# The app and the server agree on every field

The backend records the exact JSON of its `/sync` endpoints in `sync.json`. The app keeps a copy in
`shared/src/desktopTest/resources/contracts/`, and `SyncFieldsTest` compares every synced model with it:
names, types, enum values, null, and what the server assumes for a field the app leaves out.

```bash
./gradlew :shared:desktopTest --tests '*SyncFieldsTest'
```

Without this, a wrong name loses data silently: the app ignores unknown fields and so does the server.

## When it fails

- **"The app and the server disagree on":** fix the model, or the backend. These lines matter most:
  - *the server ignores it* or *the app never sends it*: something the user entered is lost.
  - *so reading fails*: one such row stops the whole pull.
  - *is not sent, so the server assumes …*: values equal to the model's default are left out of requests.
    Pass `sendDefaults = true` to `httpClient(...)` if the server then keeps an old value.
- **"Fixed, so remove":** good. Refresh the list with the command below.
- **A new endpoint:** add its models to `APP_MODELS`.

`known-differences.txt` lists the differences that are accepted, for example `created_at`, which the
server sets itself. If a new one is harmless, record it, and say why in the pull request:

```bash
./gradlew :shared:desktopTest --tests '*SyncFieldsTest' -PupdateSyncDifferences
```

## When the backend changes

Copy `ampairs_service/src/test/resources/contracts/sync.json` from the backend's `main` and run the test. PR CI
warns when the copy is out of date.
