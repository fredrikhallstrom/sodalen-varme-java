"""The immersion heater standing in for a burner that has stopped.

Fredrik (2026-11-30): the oil burner locked out at ten in the morning, a
degree and a half below freezing. The household's immersion heater held the
boiler at its ceiling of 50 degrees, as it is set to - and the cold boiler's
guard, which counts from the burner's alarm limit (65 for oil), held the
valve at its floor. The heater ran a minute in eight (4.5 kW, measured on
the mains), the supply stood at 24 degrees against a setpoint of 40, and the
house cooled with four kilowatts unused in the boiler room.

So while the burner is out the heater is the heat source, and what counts
from the burner counts from the heater instead:

* **Its ceiling is raised** to the stand-in temperature and its own
  automatics are switched on. Both are the household's - a number and a
  switch their automation reads - and the automation keeps to the fuses, so
  it is asked rather than the heater switched. Both are put back afterwards.
* **The cold boiler's guard takes its limit from the heater's ceiling**
  (guard_limit): the valve free from GUARD_SLACK under the ceiling, at its
  floor a band further down. A valve that draws more than the heater gives
  cools the boiler into the band and is held back there, so the house gets
  what the heater makes, no more, and the boiler stays warm enough for the
  hot water. The ceiling is read, not assumed: a hand that moves it moves
  the guard with it. Never a stricter limit than the burner's own.
* **The boiler watch does not take the heater's warming for the burner's**
  (reach): under what the heater can lift the boiler to, a boiler getting
  warmer is no recovery, and the alarm stays as it is.

It begins when the watch turns red (MODE_AUTO) and ends when the boiler has
been over the heater's reach for BURNER_SECONDS and the watch is no longer
red: only the burner lifts it there. Not when the watch stops watching - a burner switched off by hand to
be mended is the very day the heater is needed. MODE_ON holds it on by hand,
MODE_OFF ends it at once.

So the stand-in temperature has to leave the burner room over it: a burner
whose own thermostat never takes the boiler BURNER_MARGIN past the heater's
ceiling is never seen to be back, and the stand-in then lasts until it is
switched off by hand. Sodalen's oil burner runs 74-85, so 65 is well under;
its pellet burner ran 58-66 in November 2026, and wants 55 or less.

No Home Assistant imports: see model.py.
"""

from __future__ import annotations

from dataclasses import dataclass

from .boilerwatch import BOILER_FAULT

MODE_OFF = "off"
MODE_AUTO = "auto"
MODE_ON = "on"
MODES = (MODE_OFF, MODE_AUTO, MODE_ON)

# What the heater holds the boiler at while it stands in, until set.
TEMPERATURE = 65.0
TEMPERATURE_MIN = 40.0
TEMPERATURE_MAX = 80.0
# Over the heater's ceiling by this much is the burner's doing: the heater's
# own overshoot was a degree on 2026-11-30 (51.1 against a ceiling of 50).
BURNER_MARGIN = 4.0
# And for this long, so one reading does not end it.
BURNER_SECONDS = 300.0
# The valve is free from this far under the heater's ceiling: the heater is
# switched on below the ceiling, so the boiler rests a little under it.
GUARD_SLACK = 2.0


@dataclass
class StandIn:
    mode: str = MODE_OFF
    temperature: float = TEMPERATURE
    # Standing in now, and since when (epoch seconds).
    active: bool = False
    since: float | None = None
    # How long the boiler has been over the heater's reach, seconds.
    over_for: float = 0.0
    # Whether the household's settings are in this one's hands, and what
    # they were when it took them: put back when it lets go.
    held: bool = False
    auto_before: bool | None = None
    heater_before: bool | None = None
    ceiling_before: float | None = None

    # --- the settings -----------------------------------------------------

    def set_mode(self, mode: str, now: float) -> None:
        """Off ends it and on begins it at once; auto leaves one under way
        to end as it would have."""
        self.mode = mode if mode in MODES else MODE_OFF
        if self.mode == MODE_OFF:
            self._become(False, now)
        elif self.mode == MODE_ON:
            self._become(True, now)

    def set_temperature(self, temperature: float) -> None:
        self.temperature = min(TEMPERATURE_MAX, max(TEMPERATURE_MIN, float(temperature)))

    # --- one cycle --------------------------------------------------------

    def update(
        self,
        *,
        now: float,
        dt: float,
        boiler_state: str,
        boiler: float | None,
        ceiling: float,
    ) -> bool:
        """Whether the heater stands in, after this cycle. `ceiling` is what
        the heater holds the boiler at now."""
        if self.mode == MODE_OFF:
            return self._become(False, now)
        if self.mode == MODE_ON:
            return self._become(True, now)
        if not self.active:
            return self._become(boiler_state == BOILER_FAULT, now)
        # A missing reading is no proof either way: the clock keeps what it has.
        if boiler is not None:
            over = boiler >= ceiling + BURNER_MARGIN
            self.over_for = self.over_for + max(0.0, dt) if over else 0.0
        # Nor while the watch is red: with a ceiling far under the burner's
        # limit the boiler can be over the heater's reach and the burner
        # still out, and ending then would begin again the next cycle.
        return self._become(
            self.over_for < BURNER_SECONDS or boiler_state == BOILER_FAULT, now)

    def _become(self, active: bool, now: float) -> bool:
        if active != self.active:
            self.active = active
            self.since = now if active else None
            self.over_for = 0.0
        return self.active

    # --- what counts from the heater while it stands in -------------------

    def ceiling_wanted(self) -> float:
        """What to set the heater's ceiling to: the stand-in temperature,
        but a heater already set higher is not turned down."""
        if self.ceiling_before is None:
            return self.temperature
        return max(self.temperature, self.ceiling_before)

    def guard_limit(self, burner_limit: float, ceiling: float, band: float, clearance: float) -> float:
        """The limit the cold boiler's guard counts from (ControlInputs.
        boiler_limit): the burner's, or while the heater stands in the one
        that frees the valve GUARD_SLACK under the heater's ceiling."""
        if not self.active:
            return burner_limit
        return min(burner_limit, ceiling - GUARD_SLACK - max(0.0, band) - clearance)

    def reach(self, ceiling: float) -> float | None:
        """The temperature under which a warming boiler is the heater's
        doing, for the boiler watch; None while the heater does not stand in."""
        return ceiling + BURNER_MARGIN if self.active else None

    # --- kept over a restart ----------------------------------------------

    def as_dict(self) -> dict:
        return {
            "mode": self.mode,
            "temperature": self.temperature,
            "active": self.active,
            "since": self.since,
            "over_for": self.over_for,
            "held": self.held,
            "auto_before": self.auto_before,
            "heater_before": self.heater_before,
            "ceiling_before": self.ceiling_before,
        }

    @classmethod
    def from_dict(cls, data) -> "StandIn":
        made = cls()
        if not isinstance(data, dict):
            return made
        mode = data.get("mode")
        made.mode = mode if mode in MODES else MODE_OFF
        made.set_temperature(_number(data.get("temperature"), TEMPERATURE))
        made.active = made.mode != MODE_OFF and data.get("active") is True
        made.since = _number(data.get("since"), None) if made.active else None
        made.over_for = max(0.0, _number(data.get("over_for"), 0.0)) if made.active else 0.0
        # Kept whatever the mode: settings taken before a restart are still
        # to be put back after it.
        made.held = data.get("held") is True
        if made.held:
            made.auto_before = _flag(data.get("auto_before"))
            made.heater_before = _flag(data.get("heater_before"))
            made.ceiling_before = _number(data.get("ceiling_before"), None)
        return made


def _number(value, default):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return default
    return float(value)


def _flag(value) -> bool | None:
    return value if isinstance(value, bool) else None
