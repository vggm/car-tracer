# Ingest contract v1

The single interface between the Android app (the tablet in the car) and the FastAPI server. The shared examples are in `docs/contract/examples/` and are used by the tests on both sides.

## 4.1 Request

`POST /api/v1/ingest`, headers `Authorization: Bearer <CAR_TRACE_INGEST_TOKEN>` and `Content-Type: application/json`. Body of at most 256 KB and 500 records.

```json
{
  "device_id": "junsun-307",
  "app_version": "0.1.0",
  "records": [
    {"id": "1f0c…", "session_id": "9a2b…", "seq": 41, "ts": 1763481600123, "type": "gps",
     "lat": 40.4702, "lon": -3.7722, "acc_m": 6.0, "speed_mps": 13.2, "bearing": 270.0, "alt_m": 410.0},
    {"id": "1f0d…", "session_id": "9a2b…", "seq": 42, "ts": 1763481600500, "type": "obd",
     "values": {"rpm": 1850, "speed_kmh": 47, "coolant_c": 88, "intake_kpa": 140, "load_pct": 42}},
    {"id": "1f0e…", "session_id": "9a2b…", "seq": 1, "ts": 1763481500000, "type": "dtc",
     "active": ["P0401"], "pending": []},
    {"id": "1f0f…", "session_id": "9a2b…", "seq": 0, "ts": 1763481499000, "type": "event",
     "event": "session_start"}
  ]
}
```

## 4.2 Fields

Fields common to every record:

| Field | Rule |
| --- | --- |
| `id` | UUID (text) generated on the tablet. Idempotency key |
| `session_id` | UUID. New on every service start and on every resume from suspend |
| `seq` | Integer ≥ 0, increasing within the session |
| `ts` | UTC milliseconds. Valid between 2024-01-01 and now + 5 min |
| `type` | `gps`, `obd`, `dtc`, `event` or `health` |

Fields by type:

| Type | Fields |
| --- | --- |
| `gps` | `lat` [-90, 90], `lon` [-180, 180], `acc_m` ≥ 0 required; `speed_mps` ≥ 0, `bearing` [0, 360), `alt_m` optional |
| `obd` | `values`: non-empty object, keys `^[a-z0-9_]{1,32}$`, numeric values. Known keys: `rpm`, `speed_kmh`, `coolant_c`, `intake_kpa`, `load_pct`, `throttle_pct`, `voltage_v`, `fuel_rate_lph`. Unknown ones are accepted and stored (forward compatibility) |
| `dtc` | `active` and `pending`: lists of codes `^[PCBU][0-9A-F]{4}$` (they may be empty) |
| `event` | `event` ∈ {`session_start`, `resumed`, `obd_connected`, `obd_lost`, `obd_error`, `obd_attempt_failed`, `dtc_scan`, `dtc_scan_failed`, `dtc_clear`, `dtc_clear_failed`, `obd_trace`, `diag`}; `detail` optional, ≤ 200 characters (≤ 4000 for `obd_trace`, ≤ 500 for `diag`). `obd_trace`: raw trace of the OBD connection (header `attempt n=<n> variant=<Vx> result=<ok\|fail> session_age=<s>s` or `lost`, followed by lines `+<ms> > <cmd> \| <response> \| <ms>[ \| ERR <reason>]`). `diag`: general diagnostics, `detail = "<component>.<code> [xN] <text>"`. None of them carries a MAC, coordinates, URLs with a token or user paths. `obd_connected`: `detail` may carry ` n=<attempt> t=<s>s` after the protocol. `obd_attempt_failed` (one failed OBD connection attempt): `detail = "n=<attempt> t=<s>s v=<voltage> | <part> | ..."`, with one part per phase or protocol tried (`open: <message>` or `<protocol>: <reason>`), each ≤ 60 characters, and `v=?` if it could not be read. `dtc_scan`: `detail = "<id>"` of the request served (a read or clear started on the tablet itself carries a local id the server never issued: it is stored like any event and nothing answers it); `dtc_scan_failed`: `detail = "<id> <reason>"`, with `reason` ∈ {`obd_not_connected` (no OBD connected), `obd_error` (the adapter answered with an error or the link was lost during the read)}. `dtc_clear`: `detail = "<id>"` of the clear request served; `dtc_clear_failed`: `detail = "<id> <reason>"`, with `reason` ∈ {`obd_not_connected` (no OBD connected), `engine_running` (engine running), `rejected` (the ECU did not accept the clear), `obd_error` (the link was lost during the clear)} |
| `health` | `values`: non-empty object, keys `^[a-z0-9_]{1,32}$`, numeric values (the app's health heartbeat). Trips and `/donde` ignore `health`, `obd_trace` and `diag` (they do not count for start/end/segmentation, nor for the last record or the engine state); the «sin datos» warning does count `health` (a heartbeat shows the app is alive) |

`device_id` follows `^[a-z0-9-]{1,64}$`; `app_version` is text of ≤ 32 characters.

## 4.3 Responses and what the app does

| Response | Meaning | The app |
| --- | --- | --- |
| `200` `{"accepted": n, "duplicates": n, "rejected": [{"index": i, "id": "…", "error": "…"}], "commands": [{"type": "read_dtc" or "clear_dtc", "id": "<uuid>"}]}` | Batch processed; each record is validated separately. `commands` is always present (it may be `[]`) and lists the open requests (`read_dtc`: read fault codes; `clear_dtc`: clear the ECU's fault codes, only with the engine off) less than 90 s old, which are resent in every response until the result arrives or they expire | Deletes the whole batch from the queue and serves the new `commands` (ignores ids already served) |
| `400` | The batch itself is invalid (broken JSON, `device_id` or `records` missing, more than 500 records) | Discards it and notes it in the error log: it will never succeed |
| `401` | Token missing or wrong | Keeps the batch and shows the error on the status screen and in the notification |
| `413` | More than 256 KB | Splits the batch in half and retries |
| `5xx` or no network | Temporary failure | Retries with increasing waits (30 s → 10 min) |

The `obd_trace` and `diag` events and the `health` type (app 0.1.7) require the new server: an earlier one would reject them as unknown, so the server is deployed first. Apps on 0.1.6 keep working with the new server.

Compatibility: an old app ignores the `commands` field and the command types it does not know. The server must be deployed before an app that sends the `dtc_scan` / `dtc_scan_failed` / `dtc_clear` / `dtc_clear_failed` events, because an earlier server would reject them as an unknown event.

A duplicate (same `id` already stored) counts in `duplicates` and does not modify what is stored.

## Versioning

Any incompatible change creates `/api/v2/ingest`; `/api/v1/ingest` stays as it is. Compatible changes (e.g. new unknown `obd` keys) do not need a new version.
