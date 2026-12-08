# 01 · Vision and scope

## What it aims to achieve

The starting point was a simple question: if the car's tablet already has Android and internet access, can it send the vehicle's location and data to a self-hosted server on its own? The answer is yes, and from there the project settled on five goals.

| Goal | What it is for day to day |
| --- | --- |
| Know where the car is | Find it where it was parked, or know whether it has moved |
| Trip history | See routes, distances and durations |
| Car health | Learn early about fault codes, a weak battery or alternator and abnormal temperatures |
| Alerts on the phone | Get warnings without opening anything |
| Everything at home | Own data, with no paid services and no third parties beyond the unavoidable |

## The original "three projects" idea and what became of it

At first there were three pieces: the tablet app, a backend with a frontend to browse the data, and a mobile app to find where the car was left parked. During the conversation the third was dropped: a Telegram bot covers that need, works without a VPN and can also deliver alerts. That leaves the tablet app and the server, which the bot is part of.

## Which data matters

The data is grouped by what it is for, to avoid collecting things nobody will ever look at.

| Group | Data | Comment |
| --- | --- | --- |
| Trips and parking | GPS position (latitude, longitude, accuracy, speed, heading), start and end of a trip | The basics; enables the map, the history and "where is the car" |
| Car health | Fault codes, battery voltage, coolant temperature, turbo pressure | Fault codes are the most useful; the voltage is measured by the adapter itself, without depending on the ECU |
| Driving and consumption | RPM, speed, engine load, throttle; fuel flow if the ECU provides it | In a diesel, estimating consumption any other way is unreliable |
| Maintenance | Calculated kilometres (there is no sensor) | The odometer reading is entered once and the GPS distance is added to it; used for oil-change and ITV inspection reminders, and so on |

The initial proposal is to start with the whole first group plus fault codes, voltage, temperature and RPM, and to add the rest without changing the architecture. As a guide, the idea was to send position and data every few seconds, the voltage every minute and the fault codes on start-up. At that pace, mobile data use is around 150 KB per hour of driving.

## Out of scope (for now)

Tracking with the car switched off is out, because the tablet powers down or suspends when the ignition is turned off. Reading the car's comfort CAN bus is not planned either; it remains an optional future improvement. There will be no mobile app of its own, since the bot covers it. And the app will only read: clearing fault codes from it is not included.

## What would be a failure even if it worked

The project would fail if the app got in the way of the tablet's normal use (navigation, music, calls), if it had to be opened by hand to collect data, if the panel or the locations ended up exposed to the internet, or if data were lost for lack of coverage.
