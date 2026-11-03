Thermal status is Android's report of how hot the phone got during the turn. The word on the result is the hottest status in that turn.

- NONE is no thermal pressure.
- LIGHT, MODERATE, SEVERE, CRITICAL, EMERGENCY, and SHUTDOWN are hotter, in that order.
- Throttled means MODERATE or hotter. The phone is slowing work so it can cool down, and tokens per second from that turn are lower than a cool run of the same model.

Headroom comes from PowerManager.getThermalHeadroom(0). It is not a temperature.

- 0 is no thermal pressure.
- 1.0 is the severe throttling line.
- Above 1 the phone is past that line.

A higher number is hotter. The number on a new result is the hottest reading during the turn.

An older saved result only stored the coolest reading. Those show "(lowest)" beside the number.

To keep a run cooler:

- Leave cooldown on.
- close other apps.
- Do not charge the phone during the run.
- Shorten the longest answer.
- Avoid back-to-back vision or video turns.
- Wait until the status is NONE or LIGHT and headroom is well under 1 before the next model.
- A hot room or a case makes throttling start sooner.
