# 02 · Hardware and vehicle

## The car: a 2007 Peugeot 307 1.6 HDi

It is a turbocharged diesel. Two separate networks inside the car matter for this project.

**The engine ECU**, which is the one read through the OBD2 port. In Peugeots of that period it uses the connector's K-line (pin 7), an old and slow protocol. This limits how many values can be read per second: a sensible loop polls about five or six.

**The comfort bus**, which carries data such as the trip computer, the doors or the outside temperature. PSA used the VAN bus until 2005 and replaced it with CAN from 2006 onwards, so this car (2007) uses **CAN**, within the architecture PSA calls AEE2004. It is easier to read than VAN and there is community documentation (for example, the PSA-RE project), although it is not official and may contain errors.

## The adapter: ELM327 Mini Bluetooth

It is the classic blue adapter, a Chinese clone that uses **classic Bluetooth** (serial profile, SPP), not Bluetooth Low Energy. It is paired once from Android's settings with PIN 1234 or 0000.

It has been tested with the **Car Scanner** app installed on the tablet itself: it connects without trouble and reads every value the app offers. This confirms that the adapter, the tablet and the car are compatible, and that an app of our own can do the same.

Two warnings came out of the research. ELM327 clones sometimes have firmware bugs with K-line protocols, and there are documented cases of 307 cars where the adapter dropped the connection after a few seconds with other apps. It has not happened so far, but if it did, the first thing to try would be a better-quality adapter. Also, the OBD2 port usually has power with the car switched off, so the adapter can drain a little battery; some go to sleep by themselves and others are best unplugged if the car is going to sit for a long time.

## What generic OBD2 offers and what it does not

Generic OBD2 gives RPM, speed, engine temperature, load, intake pressure (turbo), active and pending fault codes and, sometimes, fuel flow. The voltage comes from the adapter itself. By contrast, the **fuel level and the odometer** are normally **not** available. For maintenance, the mileage will be calculated by adding the GPS distance to a value entered by hand.

## The tablet: Junsun with Android

It is an Android head unit made by Junsun, with **Android 13 or 14** and a **SIM with mobile data**. Its Bluetooth is usable by apps, as Car Scanner shows. There is no guarantee that it has Google Play services, so the prudent choice is not to depend on them.

It has a **CANBUS box** (decoder) that reads the car's comfort bus to show data on the head unit, but Junsun **gives third-party apps no access to that data**. There are projects that reverse-engineer the protocol between these head units and the CAN box in PSA cars, but using them means extra electronics.

Like many units of this kind, it powers down or suspends when the ignition is turned off, and its firmware tends to kill background apps. See [04 · Limitations](04-limitations-and-solutions.md).

## The server: homelab

A machine at home, always on, with no public IP and with **Tailscale** installed. The server, the database, the panel and the bot will run there.

## Optional future path: reading the comfort CAN bus

If data from the trip computer that OBD2 does not give is ever wanted, there are two possible routes, always connecting in parallel to the CAN wires the Junsun's box already uses and in listen-only mode. One is a USB-CAN adapter plugged into the tablet; the other, an ESP32 with a CAN transceiver that sends the data to the tablet over Bluetooth. Both depend on which messages have been decoded in the community documentation.
