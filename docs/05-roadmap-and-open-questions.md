# 05 · Roadmap and open questions

## Proposed phases

The order starts with the most uncertain part, that the app reads the ELM327 reliably on the Junsun, and each phase is validated in the car before moving on to the next.

| Phase | What is achieved | How to know it works |
| --- | --- | --- |
| 1. Minimal app | The app starts by itself and reads RPM and speed from the ELM327 | 30 minutes of driving without dropouts |
| 2. GPS and local queue | Position recorded and stored even without coverage | A complete trip is stored on the tablet |
| 3. Ingestion on the server | The data reaches the homelab through Funnel | A complete trip appears on the server, even with coverage gaps |
| 4. Telegram bot | `/donde` and `/estado`; parking detection | First real day-to-day use |
| 5. Web panel | Map, trips and charts | Look up a trip from the browser |
| 6. Alerts and maintenance | Warnings for fault codes, voltage, temperature and maintenance | Receive a real or simulated alert on Telegram |
| 7. Optional | Reading the comfort CAN bus | Trip-computer data in the panel |

The tablet app, the server and the panel can progress in parallel if the format of the data they exchange is fixed first.

## Real tests worth doing in the car

Drive for half an hour and check that the reading does not drop and that the RPM matches the rev counter. Turn the ignition off, wait a few minutes and start without touching the tablet, to see that the app starts by itself. Go into and out of an underground car park and check that the data arrives on the way out. Park and ask `/donde` after a few minutes. Compare the fault codes the system shows with the ones Car Scanner reads. And a week of normal use to confirm that navigation, music and calls are not affected.

## Open questions

| Question | Status |
| --- | --- |
| The car's current kilometres, for maintenance | Pending; can be entered later |
| Exact Android version of the tablet (13 or 14) | Not blocking: an app built for Android 14 works on both |
| Is there any data you want to add to or remove from the initial proposal? | The proposal in [01 · Vision and scope](01-vision-and-scope.md) was never confirmed |
| Is it accepted that Telegram sees the locations the bot sends? | Accepted; can be revisited if privacy becomes a priority |
| Is the comfort CAN bus worth it? | For later, depending on how useful OBD2 turns out to be |

## Assumptions

The homelab is always on; if it is not, the tablet accumulates data and sends it later. The tablet keeps its SIM with data. The ELM327 stays plugged into the OBD2 port permanently.
