# Examples for ingest contract v1

Shared files consumed by **both the server tests and the Android app tests**. They are not duplicated: any change here affects both suites.

## Format of the `.json` files

```json
{"description": "...", "request": { /* full batch */ },
 "expected_status": 200,
 "expected": {"accepted": 4, "duplicates": 0, "rejected_indexes": []}}
```

- `description`: what the case checks.
- `request`: the body of the `POST /api/v1/ingest`, as is.
- `expected_status`: expected HTTP status code.
- `expected`: for `200`, `accepted`, `duplicates` and `rejected_indexes` (indexes of the rejected `records`, in order). For `400` it is `null`.

## Raw file

`batch-not-json.txt` is a raw body (not valid JSON) that must give `400`.

## Cases

| File | Expected |
| --- | --- |
| `valid-mixed.json` | 200, 6 accepted |
| `partial-reject.json` | 200, 3 accepted, 1 duplicate, rejected `[3, 4, 5]` |
| `batch-missing-device.json` | 400 (`device_id` missing) |
| `batch-not-json.txt` | 400 (broken JSON) |

The `ts` values of the valid records are between 1763481000000 and 1763481600000; the tests use a fixed clock of 1763481600000.
