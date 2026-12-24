package com.toadfx.temporossautopilot.overlay;

import com.toadfx.temporossautopilot.TemporossAutopilotConfig;
import com.toadfx.temporossautopilot.TemporossAutopilotPlugin;
import com.toadfx.temporossautopilot.logic.Instruction;
import com.toadfx.temporossautopilot.logic.Phase;
import com.toadfx.temporossautopilot.logic.Snapshot;
import com.toadfx.temporossautopilot.logic.Urgency;
import com.toadfx.temporossautopilot.state.GameTracker;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/**
 * The box at the top of the screen: what to do now, the game clock,
 * timers for what's coming (wave, fire, storm) and the next steps after this one.
 */
public class TopOverlay extends Overlay
{
	private static final int WIDTH = 300;
	/** Widest the fixed-screen one-line bar gets. */
	private static final int SLIM_MAX = 260;
	private static final int PAD = 8;
	private static final Color BG = new Color(12, 14, 16, 215);
	private static final Color MUTED = new Color(190, 190, 190);
	private static final Color SOON = new Color(255, 210, 0);

	private final TemporossAutopilotPlugin plugin;
	private final TemporossAutopilotConfig config;

	@Inject
	public TopOverlay(TemporossAutopilotPlugin plugin, TemporossAutopilotConfig config)
	{
		super(plugin);
		this.plugin = plugin;
		this.config = config;
		setPosition(OverlayPosition.TOP_CENTER);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
	}

	@Override
	public Dimension render(Graphics2D g)
	{
		Snapshot s = plugin.getSnapshot();
		Instruction step = plugin.getInstruction();
		GameTracker tracker = plugin.getTracker();
		if (!config.showTopBox() || tracker == null || step.isEmpty() || s.phase == Phase.IDLE
			|| config.screenLayout() == TemporossAutopilotConfig.ScreenLayout.SIDE_PANEL)
		{
			return null;
		}
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		Font small = FontManager.getRunescapeSmallFont();
		Font bold = FontManager.getRunescapeBoldFont();
		long now = System.currentTimeMillis();
		if (plugin.isCompact())
		{
			return slim(g, s, tracker, step, small, bold, now);
		}

		// Work out every line first so the box can be sized.
		g.setFont(small);
		FontMetrics fs = g.getFontMetrics();
		g.setFont(bold);
		FontMetrics fb = g.getFontMetrics();
		int inner = WIDTH - PAD * 2;

		List<String> detail = wrap(step.getDetail(), fs, inner);
		List<ComingUp.Row> coming = config.showUpcoming() ? ComingUp.rows(s, tracker, config, now) : new ArrayList<>();
		List<String> then = new ArrayList<>();
		if (config.showUpcoming() && !plugin.getUpcoming().isEmpty())
		{
			StringBuilder sb = new StringBuilder("Then: ");
			for (int i = 0; i < plugin.getUpcoming().size(); i++)
			{
				sb.append(i == 0 ? "" : "  >  ").append(plugin.getUpcoming().get(i).getTitle());
			}
			then = wrap(sb.toString(), fs, inner);
		}

		int ls = fs.getHeight();
		int h = PAD + ls + 2 + fb.getHeight() + detail.size() * ls;
		if (!coming.isEmpty())
		{
			h += 6 + coming.size() * ls;
		}
		if (!then.isEmpty())
		{
			h += 6 + then.size() * ls;
		}
		h += PAD;

		g.setColor(BG);
		g.fillRoundRect(0, 0, WIDTH, h, 10, 10);
		Color stepColor = step.getUrgency() == Urgency.NOW ? config.urgentColor()
			: step.getUrgency() == Urgency.SOON ? SOON : config.targetColor();
		g.setColor(stepColor);
		g.fillRoundRect(0, 0, 4, h, 4, 4);

		// Header: name and clock.
		int y = PAD + fs.getAscent();
		g.setFont(small);
		g.setColor(config.targetColor());
		g.drawString("NOW", PAD, y);
		String clock = clock(s, tracker, now);
		if (!clock.isEmpty())
		{
			g.setColor(Color.WHITE);
			g.drawString(clock, WIDTH - PAD - fs.stringWidth(clock), y);
		}
		y += 2;

		// The step.
		g.setFont(bold);
		y += fb.getAscent();
		g.setColor(stepColor);
		g.drawString(step.getTitle(), PAD, y);
		y += fb.getDescent();
		g.setFont(small);
		g.setColor(MUTED);
		for (String line : detail)
		{
			y += ls;
			g.drawString(line, PAD, y - fs.getDescent());
		}

		// Coming up: timers.
		if (!coming.isEmpty())
		{
			y += 6;
			for (ComingUp.Row r : coming)
			{
				y += ls;
				g.setColor(MUTED);
				g.drawString(r.left, PAD, y - fs.getDescent());
				g.setColor(r.color);
				g.drawString(r.right, WIDTH - PAD - fs.stringWidth(r.right), y - fs.getDescent());
			}
		}

		// Next steps.
		if (!then.isEmpty())
		{
			y += 6;
			g.setColor(Color.WHITE);
			for (String line : then)
			{
				y += ls;
				g.drawString(line, PAD, y - fs.getDescent());
			}
		}
		return new Dimension(WIDTH, h);
	}

	private String clock(Snapshot s, GameTracker tracker, long now)
	{
		if (!config.showGameTimer() || tracker.getGameStartMillis() <= 0 || !s.inGame())
		{
			return s.phase == Phase.WAITING ? "Before the game" : "";
		}
		int secs = (int) ((now - tracker.getGameStartMillis()) / 1000);
		String phase = s.phase == Phase.ESSENCE ? "Spirit pool" : "Round " + s.round;
		return phase + "   " + secs / 60 + ":" + String.format("%02d", secs % 60);
	}

	/**
	 * The fixed-screen bar: one line with the step and, if something is about to happen
	 * (wave while untethered, storm nearly full), that timer. The rest is in the side panel.
	 */
	private Dimension slim(Graphics2D g, Snapshot s, GameTracker tracker, Instruction step, Font small, Font bold, long now)
	{
		String alert = "";
		Color alertColor = config.urgentColor();
		for (ComingUp.Row r : ComingUp.rows(s, tracker, config, now))
		{
			if (r.urgent)
			{
				alert = r.left.replace(": TETHER", "") + " " + r.right;
				alertColor = r.color;
				break;
			}
		}
		g.setFont(bold);
		FontMetrics fb = g.getFontMetrics();
		g.setFont(small);
		FontMetrics fs = g.getFontMetrics();
		String title = step.getTitle();
		int gap = alert.isEmpty() ? 0 : 10;
		int w = Math.min(SLIM_MAX, PAD + 4 + fb.stringWidth(title) + gap + fs.stringWidth(alert) + PAD);
		int h = fb.getHeight() + 6;

		g.setColor(BG);
		g.fillRoundRect(0, 0, w, h, 8, 8);
		Color stepColor = step.getUrgency() == Urgency.NOW ? config.urgentColor()
			: step.getUrgency() == Urgency.SOON ? SOON : config.targetColor();
		g.setColor(stepColor);
		g.fillRoundRect(0, 0, 4, h, 4, 4);

		int y = 3 + fb.getAscent();
		g.setFont(bold);
		g.drawString(title, PAD + 2, y);
		if (!alert.isEmpty())
		{
			g.setFont(small);
			g.setColor(alertColor);
			g.drawString(alert, w - PAD - fs.stringWidth(alert), y);
		}
		return new Dimension(w, h);
	}

	/** Splits text into lines that fit the width. */
	static List<String> wrap(String text, FontMetrics fm, int width)
	{
		List<String> lines = new ArrayList<>();
		if (text == null || text.isEmpty())
		{
			return lines;
		}
		StringBuilder line = new StringBuilder();
		for (String word : text.split(" "))
		{
			String next = line.length() == 0 ? word : line + " " + word;
			if (fm.stringWidth(next) > width && line.length() > 0)
			{
				lines.add(line.toString());
				line = new StringBuilder(word);
			}
			else
			{
				line = new StringBuilder(next);
			}
		}
		if (line.length() > 0)
		{
			lines.add(line.toString());
		}
		return lines;
	}
}
