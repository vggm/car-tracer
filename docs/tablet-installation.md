# Installing on the tablet (Junsun) and testing in simulated mode

A guide to installing Telemetría 307 on the car's head unit and validating it: the app starts by itself, sends simulated data and `/donde` reflects it. Neither the ELM327 nor driving is needed.

The app's interface is in Spanish, so the labels quoted below are the ones you will see on screen.

## Updating an existing installation to 0.1.15

Install the signed APK over the previous version and open it once. The side rail has four screens: **En marcha** (gauges or charts, and the figures of the current trip), **Averías** (read and clear fault codes, grouped, with hints), **Estado** and **Ajustes**. The app opens on **Estado** and moves to **En marcha** by itself once GPS, OBD and Servidor are all green. Speed and rpm are read as fast as the adapter allows. Keep the existing server, token and ELM327 settings. For the real car, leave simulated mode **off**. Check the bottom line of **Estado**: **Inicio automático: permisos concedidos**. This confirms the permissions only.

1. With Bluetooth on, confirm that GPS, OBD and uploads work. Leave the usual music or navigation app visible.
2. Switch off for at least three minutes. Repeat after an overnight stop. Record the time you switch on again. Leave Telemetría and its recent tasks untouched for at least two minutes.
3. When parked, check the header of **Estado** (**Desde las HH:MM · …**). Note the time and source of the session, and when you opened the screen. A start from **Pantalla principal** at the moment you opened the app needs investigation. The best evidence is a GPS fix or an engine reading measured before you opened it, even if it reached the server later.

When Android reconnects the notification listener with Bluetooth off, the app waits for Bluetooth or a screen wake. After 30 seconds of elapsed time it can start GPS even without Bluetooth. Suspended devices only run the check when the CPU wakes. A one-time check after 90 seconds retries missing components. Simulated mode skips the Bluetooth wait.

The **Arranques** section in `tools/diag_report.py` shows listener connections, requests, actual foreground starts, process exits, first GPS/OBD readings and the first acknowledged upload per session. `autostart.check` lists components with no recent data. `at_ms` is the original device time for delayed diagnostics. The timestamp in brackets is when the app saved the event to the queue.

## 0. What you need for a fresh installation

- The signed APK: `telemetria-307-0.1.15.apk` (in the repo's `dist/`).
- A USB stick.
- The ingest token, which is in `~/server-apps/.env` on the server. Do not copy it by hand: in step 1 it travels in a file.
- The server URL: `https://<server>.<tailnet>.ts.net/api/v1/ingest` (the full path, with `/api/v1/ingest`; yours is shown by `tailscale funnel status` on the server).

## 1. Prepare the USB stick

1. Copy the APK to the USB stick.
2. Save the token in a text file on the USB stick. From WSL, replacing `<DRIVE>` with the stick's drive letter in Windows (for example `e`):

   ```bash
   ssh <user>@<TAILSCALE_IP> "grep '^CAR_TRACE_INGEST_TOKEN=' ~/server-apps/.env | cut -d= -f2- | tr -d '\"'" > /mnt/<DRIVE>/token.txt
   ```

3. When the installation is finished, **delete `token.txt` from the USB stick and from the tablet**.

## 2. Install the APK

1. Plug the USB stick into the Junsun and open it with the file manager.
2. Tap the APK. If Android asks, allow installing apps from unknown sources for the file manager.
3. Install and open **Telemetría 307**.

## 3. First time: permissions

The app guides you step by step. Grant them in this order:

| Step | What to choose |
| --- | --- |
| Location | "Mientras se usa la app" |
| Background location | Android opens the settings: choose **"Permitir todo el tiempo"** |
| Bluetooth (nearby devices) | Allow |
| Notifications | Allow (it can be skipped, but it helps to see the status) |
| Battery | Allow the app not to be optimised. If the Junsun does not offer the screen, tap "Omitir" |
| Display over other apps | Tap "Abrir ajustes" and allow **Mostrar sobre otras apps** for Telemetría 307 in the screen that opens. If the Junsun has no such screen, run `adb shell appops set dev.lnk.cartrace SYSTEM_ALERT_WINDOW allow`. It can be skipped with "Omitir", but then the app does not start by itself |
| Notification access | Tap "Abrir ajustes" and allow **Acceso a notificaciones** for Telemetría 307. The app disables all notification categories. If Android reconnects the listener after the unit closes the app, it can start telemetry again. If the Junsun has no such screen, run `adb shell cmd notification allow_listener dev.lnk.cartrace/dev.lnk.cartrace.service.WakeListener`. Skipping it with "Omitir" disables this recovery path. |

If you deny a permission by mistake and it does not appear again, the app offers **"Abrir ajustes de la app"** to grant it by hand. The **"Ajustes"** button is available at all times.

## 4. Settings

1. Open **Ajustes** in the app.
2. **Server URL:** the one from step 0.
3. **Token:** open `token.txt` from the USB stick, copy it and paste it (the eye shows or hides the text so you can check it).
4. Turn on **simulated mode**. The adapter is not needed in this test.
5. **Guardar.** Delete `token.txt` from the USB stick and from the tablet.

## 5. Tests

Before starting, open the car's bot in Telegram and send it `/start` once.

| # | Test | It passes if… |
| --- | --- | --- |
| 1 | With the ignition on, open **Estado** | The header says **Registrando**; the **Servidor** card shows **"Enviados N registros"** in under a minute; the pending count goes down |
| 2 | Send `/donde` to the bot | It answers **"🚗 En marcha · …"** with a pin in the centre of Madrid (that is the simulated route) |
| 3 | Note the **"Arranque nº"** in Estado. Turn the ignition off, wait 2 minutes and turn it back on **without touching the tablet** | The notification "Telemetría 307 · Registrando" appears (no black screen; the app restarts through notification access), and `/donde` says "En marcha" again within a couple of minutes. **"Arranque nº" may stay the same**, because the unit sleeps instead of rebooting |
| 4 | With the ignition off for more than 5 minutes, send `/donde` | It answers **"🅿️ Aparcado desde las HH:MM"** with the last position |
| 5 | If the tablet suspends instead of powering down (it comes back instantly with whatever you had open), leave the ignition off for more than 1 minute and come back | The data keeps arriving (I check it on the server: look for `resumed` if the process survived or `autostart.foreground` if the service restarted) |
| 6 | Use navigation, music and a call as usual | Nothing gets slower or cuts out |

### What to note down and send me

- The "Arranque nº" before and after test 3.
- Whatever the **Servidor** card and **Detalle técnico → Últimos errores** say on the Estado screen if something fails (a photo will do).
- If the app **does not start by itself** in test 3, tell me which message or notification you see and we will investigate with `adb logcat`.

### About the "Arranque nº"

The app identifies each boot with `Settings.Global.BOOT_COUNT`:

- If it **goes up** with every ignition cycle: correct.
- If it stays at **0** ("desconocido (0)", in red): the app keeps the time in memory only; that is acceptable, but let me know.
- If it stays at the **same number greater than 0**: this is expected when the unit sleeps, because timestamps use elapsed time, which keeps counting during sleep. It is only a problem if the unit really rebooted (for example after the battery was disconnected) and the number did not go up; in that case the times of different boots could get mixed, so let me know.
- Alternative with adb: `adb logcat -s CarTrace` (line `BOOT_COUNT=<n>` when the service starts) or `adb shell settings get global boot_count`.

## 6. If something fails

| Symptom in Estado | Likely cause | What to do |
| --- | --- | --- |
| "Token incorrecto" | Token pasted wrongly | Paste it again from the file |
| "Sin conexión a internet" / "No se puede conectar con el servidor" | No data connection or server down | Check mobile data; it resends by itself when the connection returns |
| "Respuesta inesperada del servidor" (detail: http 404) | URL without `/api/v1/ingest` | Fix the URL |
| The service does not start when the ignition is turned on | Firmware that kills apps, or the overlay permission or notification access is missing | Check "Inicio automático" at the bottom of Estado, the "Display over other apps" and "Notification access" steps (step 3), and the `autostart.*` and `app.exit` entries in the diagnostics report from `tools/diag_report.py` |
| "Arranque nº" does not change | Expected when the unit sleeps instead of rebooting (see the previous section) | Only let me know if the unit really rebooted (e.g. battery disconnected) and the number did not go up |

The OBD **"Reconectar"** button and the upload **"Reintentar ahora"** button skip the wait and try again immediately.

## 7. After the test

Do not turn simulated mode off yet. When we do the test in the car with the ELM327, I will delete the simulated data on the server, you will choose the ELM327 in Ajustes and you will turn simulated mode off.
