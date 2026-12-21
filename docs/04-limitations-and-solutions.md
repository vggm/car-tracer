# 04 · Limitations and possible solutions

Known or foreseeable problems, why they matter and how they could be tackled. The solutions are indicative: they point the way, not how to implement it.

## Car and adapter

| Limitation | Why it matters | Possible solutions |
| --- | --- | --- |
| The ECU uses the K-line, a slow protocol | Few readings per second | Poll only 5–6 values in a loop; fault codes only on start-up; voltage every minute |
| The ELM327 is a cheap clone | Some fail with the K-line or drop the connection after a few seconds | Already tested with Car Scanner without trouble. If it failed, try a quality adapter (Vgate, OBDLink) before looking for the bug in the app |
| Generic OBD2 gives neither fuel level nor odometer | Data that would be useful is missing | Mileage: initial value by hand + sum of the GPS distance. More data: comfort CAN bus in the future |
| Consumption in a diesel | The estimate from the air flow (MAF) is useless in a diesel | Use the fuel flow only if the ECU offers it; otherwise, show no consumption |
| The ELM327 has power with the car switched off | It can drain the battery a little | Check whether the model goes to sleep by itself; if not, unplug it for long stops |
| The Junsun's CANBUS box does not share its data | It cannot be used | Read the comfort CAN bus directly (USB-CAN or ESP32 in listen-only mode), as an optional phase |

## Junsun tablet

| Limitation | Why it matters | Possible solutions |
| --- | --- | --- |
| It powers down with the ignition | No data with the car switched off | Accepted. The last point received marks the parking spot. Permanent power only if tracking with the car off is ever wanted |
| The firmware kills background apps | The app would stop collecting data | Foreground service with a persistent notification and exclusion from battery optimisation. The firmware still force-stops the app about 48 s after the ignition goes off; notification access brings it back, because Android rebinds the app's notification listener, which restarts the service (needs "display over other apps" to start it from the background) |
| It must start without intervention | If it has to be opened by hand, the project fails | Start the app when the system boots; Android 13/14 requires granting location in "Allow all the time" mode. The unit sleeps rather than reboots, so boot alone is not enough: the notification listener (see the row above) restarts it before the unit sleeps, and the service resumes on wake |
| It may suspend instead of powering down (found while planning) | On resume, the app is still open but the Bluetooth connection is dead and the trip would be mixed with the previous one | Detect the resume from suspend, start a new session and reconnect the adapter |
| It may boot with the wrong system time (found while planning) | Data with absurd dates (year 2000) | Store an internal clock with each record and set the real time once there is GPS or network, before sending |
| It may not have Google Play Services | Some location libraries depend on them | Use Android's GPS directly |
| The ECU may not answer (ignition on without starting, or tablet on before the engine) | The OBD reading would fail at first | Carry on with the GPS and retry the OBD at increasing intervals |

## Network and server

| Limitation | Why it matters | Possible solutions |
| --- | --- | --- |
| Patchy coverage: tunnels, underground car parks | Data would be lost | Local queue on the tablet that empties when the connection returns, even if that is on the next start |
| Without coverage there is no real-time knowledge of where the car is | `/donde` would say "parked" while it is being driven | If the last record was at 5 km/h or more, say "Sin señal desde las HH:MM · iba en marcha" instead of "Aparcado". Send every 10 s while moving (30 s when stopped) so that the last record received is as close to reality as possible |
| No GPS in underground car parks | The parking position would be imprecise | Keep and send the last valid point before the signal was lost |
| The homelab may be down or without internet | The tablet could not send | The same local queue; it is sent later in parts, oldest first |
| Data ingestion is public (Funnel) | Anyone with the URL can try to send data | Mandatory token, expose only that service, limit the size of uploads and validate every record |
| A malformed record could block the queue (found while planning) | The tablet would retry forever | Have the server accept the valid records and reject only the bad ones, and have the tablet discard the rejected ones |
| Resends after outages | Duplicates in trips and alerts | Identify each record uniquely so that resending duplicates nothing |
| Late data arriving days afterwards | Old alerts would arrive as if they were new | Store those alerts but do not send them to Telegram if the record is old |
| Telegram does not end-to-end encrypt chats with bots | Telegram can see the locations | Knowingly accepted. For maximum privacy, check only the panel over Tailscale |
| The panel with locations must not be public | Privacy risk | Panel over Tailscale only. If it were wanted without a VPN, add a robust login before exposing it |

## GPS data

| Limitation | Why it matters | Possible solutions |
| --- | --- | --- |
| Bad points: position 0,0, low accuracy, impossible jumps | They would move the parking spot or inflate the distances | Ignore points without enough accuracy, at 0,0 or with impossible speed jumps |
| Parking manoeuvres | They would create trips of a few metres | A trip only counts if the engine was running and the car covered more than about 300 m |
| Stops at traffic lights or in traffic jams | They would split one trip into several | It does not happen: a trip runs from ignition on to ignition off. It is detected by a gap in the **measurement** time of the records (the tablet only measures with the ignition on), not in the reception time, so neither traffic lights nor lack of coverage cut it |
| Short stops with the engine off (refuelling) | A long journey is split into several trips | Every time the engine is switched off the trip is closed. To see it as one, trips are grouped into a **journey** without modifying them: by hand, or by suggestion when the pauses are short (less than 1 h) and the total distance long (more than 100 km). It will arrive with the web panel |
| Ignition on with the engine off | It is not a trip even though there is data | The engine is running if the OBD RPM is greater than 0; without RPM, if the voltage is 13.2 V or more (the alternator is charging) |
