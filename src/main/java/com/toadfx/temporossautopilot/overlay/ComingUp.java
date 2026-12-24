package com.toadfx.temporossautopilot.overlay;

import com.toadfx.temporossautopilot.TemporossAutopilotConfig;
import com.toadfx.temporossautopilot.logic.Phase;
import com.toadfx.temporossautopilot.logic.Snapshot;
import com.toadfx.temporossautopilot.state.GameTracker;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The "coming up" timers (wave, fire spread, storm, energy, double spot), for the top box and the side panel. */
public final class ComingUp
{
	/** One line: what, how long, and its colour. {@code urgent} lines go in the slim top bar too. */
	public static final class Row
	{
		public final String left;
		public final String right;
		public final Color color;
		public final boolean urgent;

		Row(String left, String right, Color color, boolean urgent)
		{
			this.left = left;
			this.right = right;
			this.color = color;
			this.urgent = urgent;
		}
	}

	private ComingUp()
	{
	}

	/** Call on the client thread (it reads the tracker). */
	public static List<Row> rows(Snapshot s, GameTracker tracker, TemporossAutopilotConfig config, long now)
	{
		if (tracker == null || !s.inGame())
		{
			return Collections.emptyList();
		}
		List<Row> rows = new ArrayList<>();
		long wave = tracker.getWaveHitsAt();
		if (wave > now)
		{
			rows.add(new Row(s.tethered ? "Wave hits (tethered)" : "Wave hits: TETHER", secs(wave - now),
				s.tethered ? config.timerColor() : config.urgentColor(), !s.tethered));
		}
		long spread = Long.MAX_VALUE;
		for (long t : tracker.getFireSpread().values())
		{
			if (t > now && t < spread)
			{
				spread = t;
			}
		}
		if (spread != Long.MAX_VALUE)
		{
			int n = tracker.getFireSpread().size();
			rows.add(new Row(n + " fire" + (n == 1 ? "" : "s") + ", next spread", secs(spread - now), config.timerColor(), false));
		}
		if (s.phase == Phase.ENERGY && s.stormSecondsLeft > 0 && s.stormSecondsLeft <= 120)
		{
			boolean soon = s.stormSecondsLeft < 30;
			rows.add(new Row("Storm fills (" + s.storm + "%)", "~" + s.stormSecondsLeft + "s", soon ? config.urgentColor() : config.timerColor(), soon));
		}
		if (s.phase == Phase.ENERGY && s.energy >= 0)
		{
			rows.add(new Row("Tempoross energy", s.energy + "%", config.targetColor(), false));
		}
		if (s.doubleSpot && s.phase == Phase.ENERGY)
		{
			String t = tracker.doubleTimer(tracker.getDoubleSpot());
			rows.add(new Row(t.startsWith("~") ? "Double spot" : "Double spot open", t.isEmpty() ? "open now" : t, config.doubleColor(), false));
		}
		return rows;
	}

	static String secs(long ms)
	{
		return String.format("%.1fs", ms / 1000.0);
	}
}
