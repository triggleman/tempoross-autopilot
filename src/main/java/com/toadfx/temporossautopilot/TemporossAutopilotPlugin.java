package com.toadfx.temporossautopilot;

import com.google.inject.Provides;
import com.toadfx.temporossautopilot.coach.GameRecord;
import com.toadfx.temporossautopilot.coach.Grader;
import com.toadfx.temporossautopilot.coach.PersonalBests;
import com.toadfx.temporossautopilot.coach.Session;
import com.toadfx.temporossautopilot.logic.Instruction;
import com.toadfx.temporossautopilot.logic.Lookahead;
import com.toadfx.temporossautopilot.logic.Permits;
import com.toadfx.temporossautopilot.logic.Phase;
import com.toadfx.temporossautopilot.logic.Planner;
import com.toadfx.temporossautopilot.logic.PlannerSettings;
import com.toadfx.temporossautopilot.logic.Snapshot;
import com.toadfx.temporossautopilot.logic.Target;
import com.toadfx.temporossautopilot.model.GameMode;
import com.toadfx.temporossautopilot.model.PlayStyle;
import com.toadfx.temporossautopilot.overlay.MinimapPathOverlay;
import com.toadfx.temporossautopilot.overlay.PathOverlay;
import com.toadfx.temporossautopilot.overlay.Pathfinder;
import com.toadfx.temporossautopilot.overlay.PermitOverlay;
import com.toadfx.temporossautopilot.overlay.SceneOverlay;
import com.toadfx.temporossautopilot.overlay.StepOverlay;
import com.toadfx.temporossautopilot.overlay.TopOverlay;
import com.toadfx.temporossautopilot.state.GameTracker;
import com.toadfx.temporossautopilot.state.GearMemory;
import com.toadfx.temporossautopilot.state.Ids;
import com.toadfx.temporossautopilot.ui.TemporossAutopilotPanel;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Player;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameObjectDespawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.ItemDespawned;
import net.runelite.api.events.ItemSpawned;
import net.runelite.api.events.NpcChanged;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.Notifier;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.ImageUtil;

@PluginDescriptor(
	name = "Tempoross Autopilot",
	description = "Tempoross: next-step guidance for mass, solo and duo, play styles (max permits, points or XP), a live permit tracker, storm timer and a grade after every game",
	tags = {"tempoross", "fishing", "cooking", "minigame", "boss", "skilling", "autopilot", "guide", "permits", "mass"}
)
public class TemporossAutopilotPlugin extends Plugin
{
	private static final String KEY_HISTORY = "history";
	private static final String KEY_BESTS = "bests";
	private static final String KEY_GEAR = "ownedGear";
	private static final String KEY_DOUBLE_LIFE = "doubleLife";
	private static final int HISTORY_MAX = 50;

	@Inject
	private Client client;

	@Inject
	private TemporossAutopilotConfig config;

	@Inject
	private ClientThread clientThread;

	@Inject
	private ConfigManager configManager;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private Notifier notifier;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private StepOverlay stepOverlay;

	@Inject
	private PermitOverlay permitOverlay;

	@Inject
	private TopOverlay topOverlay;

	@Inject
	private SceneOverlay sceneOverlay;

	@Inject
	private PathOverlay pathOverlay;

	@Inject
	private MinimapPathOverlay minimapPathOverlay;

	private final Pathfinder pathfinder = new Pathfinder();
	private volatile List<WorldPoint> path = Collections.emptyList();
	private volatile List<WorldPoint> pathTiles = Collections.emptyList();

	private GameTracker tracker;
	private final GearMemory gear = new GearMemory();
	private boolean inLobby;
	private TemporossAutopilotPanel panel;
	private NavigationButton navButton;

	private volatile Snapshot snapshot = new Snapshot();
	private volatile Instruction instruction = Instruction.NONE;
	private volatile NPC targetNpc;
	private volatile GameObject targetObject;
	private volatile NPC targetCrate;
	private volatile int loadTarget = -1;
	private volatile int loadDone;
	private int lastLeg = -1;
	private volatile List<Instruction> upcoming = Collections.emptyList();
	private volatile List<com.toadfx.temporossautopilot.overlay.ComingUp.Row> comingUp = Collections.emptyList();
	/** Compact or side-panel layout in use (fixed game window on Auto). */
	private volatile boolean compact;

	private final Session session = new Session();
	private final List<GameRecord> history = Collections.synchronizedList(new ArrayList<>());
	private PersonalBests bests = new PersonalBests();
	private GameRecord lastGame;
	private boolean historyLoaded;

	// Alert bookkeeping.
	private boolean stormWarned;
	private int lastPermits;
	private int panelTick;

	@Provides
	TemporossAutopilotConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(TemporossAutopilotConfig.class);
	}

	@Override
	protected void startUp()
	{
		tracker = new GameTracker(client, gear);
		tracker.setListeners(this::onGameEnd, this::onDoubleSpot, this::onWave);
		// Walking time decides which double spot, fishing spot and pool is "yours".
		tracker.setWalkTicks(n ->
		{
			if (!pathfinder.isReady())
			{
				return GameTracker.WALK_UNKNOWN;
			}
			WorldPoint p = n.getWorldLocation();
			return p == null ? -1 : pathfinder.ticksToArea(p, npcSize(n));
		});
		overlayManager.add(stepOverlay);
		overlayManager.add(permitOverlay);
		overlayManager.add(topOverlay);
		overlayManager.add(sceneOverlay);
		overlayManager.add(pathOverlay);
		overlayManager.add(minimapPathOverlay);

		BufferedImage logo = ImageUtil.loadImageResource(TemporossAutopilotPlugin.class, "panel_logo.png");
		BufferedImage icon = ImageUtil.loadImageResource(TemporossAutopilotPlugin.class, "panel_icon.png");
		panel = new TemporossAutopilotPanel(this, config, configManager, logo);
		navButton = NavigationButton.builder()
			.tooltip("Tempoross Autopilot")
			.icon(icon)
			.priority(7)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);
		historyLoaded = false;
	}

	@Override
	protected void shutDown()
	{
		overlayManager.remove(stepOverlay);
		overlayManager.remove(permitOverlay);
		overlayManager.remove(topOverlay);
		overlayManager.remove(sceneOverlay);
		overlayManager.remove(pathOverlay);
		overlayManager.remove(minimapPathOverlay);
		path = Collections.emptyList();
		pathTiles = Collections.emptyList();
		clientToolbar.removeNavigation(navButton);
		tracker = null;
		snapshot = new Snapshot();
		instruction = Instruction.NONE;
		targetNpc = null;
		targetObject = null;
		targetCrate = null;
		upcoming = Collections.emptyList();
		comingUp = Collections.emptyList();
		compact = false;
		loadTarget = -1;
		loadDone = 0;
		lastLeg = -1;
		inLobby = false;
		stormWarned = false;
		lastPermits = 0;
		panelTick = 0;
		pathfinder.reset();
		panel = null;
		navButton = null;
	}

	// ------------------------------------------------------------------ events

	@Subscribe
	public void onGameStateChanged(GameStateChanged e)
	{
		if (tracker == null)
		{
			return;
		}
		if (e.getGameState() == GameState.LOADING || e.getGameState() == GameState.LOGIN_SCREEN || e.getGameState() == GameState.HOPPING)
		{
			tracker.clearScene();
			targetNpc = null;
			targetObject = null;
			targetCrate = null;
		}
		if (e.getGameState() == GameState.LOGGED_IN && !historyLoaded)
		{
			loadHistory();
		}
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged e)
	{
		int id = e.getContainerId();
		if (id == InventoryID.INV || id == InventoryID.WORN)
		{
			gear.sawCarried(ids(client.getItemContainer(InventoryID.INV)), ids(client.getItemContainer(InventoryID.WORN)));
		}
		else if (id == InventoryID.BANK)
		{
			gear.sawBank(ids(e.getItemContainer()));
		}
		if (gear.takeChanged() && historyLoaded)
		{
			configManager.setRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_GEAR, gear.serialize());
		}
	}

	private static int[] ids(ItemContainer c)
	{
		if (c == null)
		{
			return new int[0];
		}
		Item[] items = c.getItems();
		int[] out = new int[items.length];
		for (int i = 0; i < items.length; i++)
		{
			out[i] = items[i].getId();
		}
		return out;
	}

	@Subscribe
	public void onNpcSpawned(NpcSpawned e)
	{
		if (tracker != null)
		{
			tracker.npcSpawned(e.getNpc());
		}
	}

	@Subscribe
	public void onNpcChanged(NpcChanged e)
	{
		if (tracker != null)
		{
			tracker.npcChanged(e.getNpc());
		}
	}

	@Subscribe
	public void onNpcDespawned(NpcDespawned e)
	{
		NPC npc = e.getNpc();
		if (targetNpc == npc)
		{
			targetNpc = null;
		}
		if (targetCrate == npc)
		{
			targetCrate = null;
		}
		if (tracker != null)
		{
			tracker.npcDespawned(npc);
		}
	}

	@Subscribe
	public void onGameObjectSpawned(GameObjectSpawned e)
	{
		if (tracker != null)
		{
			tracker.objectSpawned(e.getGameObject());
		}
	}

	@Subscribe
	public void onGameObjectDespawned(GameObjectDespawned e)
	{
		GameObject object = e.getGameObject();
		if (targetObject == object)
		{
			targetObject = null;
		}
		if (tracker != null)
		{
			tracker.objectDespawned(object);
		}
	}

	@Subscribe
	public void onItemSpawned(ItemSpawned e)
	{
		if (tracker != null)
		{
			tracker.itemSpawned(e.getTile(), e.getItem());
		}
	}

	@Subscribe
	public void onItemDespawned(ItemDespawned e)
	{
		if (tracker != null)
		{
			tracker.itemDespawned(e.getItem());
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage e)
	{
		if (tracker != null && (e.getType() == ChatMessageType.GAMEMESSAGE || e.getType() == ChatMessageType.SPAM))
		{
			tracker.chat(e.getMessage());
		}
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged e)
	{
		if (!TemporossAutopilotConfig.GROUP.equals(e.getGroup()))
		{
			return;
		}
		if ("coachReset".equals(e.getKey()) && config.coachReset())
		{
			// ConfigChanged can arrive on the Swing thread; history is written on the client thread.
			clientThread.invokeLater(() ->
			{
				history.clear();
				bests = new PersonalBests();
				lastGame = null;
				session.reset();
				configManager.unsetRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_HISTORY);
				configManager.unsetRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_BESTS);
				configManager.setConfiguration(TemporossAutopilotConfig.GROUP, "coachReset", false);
				refreshPanel();
			});
		}
		TemporossAutopilotPanel p = panel;
		if (p != null)
		{
			SwingUtilities.invokeLater(() ->
			{
				p.syncSettings(config);
				p.refresh();
			});
		}
	}

	@Subscribe
	public void onGameTick(GameTick e)
	{
		if (tracker == null)
		{
			return;
		}
		tracker.tick();
		Snapshot s = tracker.getSnapshot();
		PlannerSettings settings = settings();
		Instruction step = Planner.plan(s, settings);
		if (settings.mode == GameMode.SOLO && settings.soloMethod.hasTargets() && s.inGame())
		{
			int leg = settings.soloMethod.legIndex(s.loadedTotal);
			boolean more = leg < settings.soloMethod.legCount();
			loadTarget = more ? settings.soloMethod.leg(leg).fish : -1;
			loadDone = more ? s.loadedTotal - settings.soloMethod.start(leg) : 0;
			if (lastLeg >= 0 && leg > lastLeg && config.notifyLoadTarget())
			{
				notifier.notify("Tempoross Autopilot: that load is done. Stop loading.");
			}
			lastLeg = leg;
		}
		else
		{
			loadTarget = -1;
			loadDone = 0;
			lastLeg = -1;
		}

		updatePathfinder(s);
		resolveTargets(step);
		updatePath(s);
		alerts(s);
		lobbyReminder(s, settings);

		snapshot = s;
		instruction = step;
		upcoming = Lookahead.next(s, settings, 2);
		comingUp = com.toadfx.temporossautopilot.overlay.ComingUp.rows(s, tracker, config, System.currentTimeMillis());
		TemporossAutopilotConfig.ScreenLayout layout = config.screenLayout();
		compact = layout == TemporossAutopilotConfig.ScreenLayout.COMPACT
			|| layout == TemporossAutopilotConfig.ScreenLayout.SIDE_PANEL
			|| layout == TemporossAutopilotConfig.ScreenLayout.AUTO && !client.isResized();

		// The panel only needs a few updates a second.
		if (++panelTick % 2 == 0 || s.phase != Phase.IDLE)
		{
			refreshPanel();
		}
	}

	/** The planner settings from the current config. */
	public PlannerSettings settings()
	{
		PlannerSettings p = new PlannerSettings();
		p.mode = config.gameMode();
		p.style = PlayStyle.effective(config.playStyle(), p.mode);
		p.soloMethod = p.style.getSoloMethod();
		p.customCook = config.customCook();
		p.pointsTarget = config.pointsTarget();
		p.stormDanger = config.stormDanger();
		p.barehanded = config.barehanded();
		p.bucketsWanted = config.bucketsWanted();
		p.gearReminders = config.gearReminders();
		return p;
	}

	/** Once per visit to the Ruins of Unkah: a chat line naming gear you own but didn't bring. */
	private void lobbyReminder(Snapshot s, PlannerSettings settings)
	{
		int region = tracker.getRegion();
		boolean lobby = region == Ids.LOBBY_REGION || region == Ids.BOAT_REGION;
		if (lobby && !inLobby && settings.gearReminders)
		{
			List<String> missing = Planner.gearReminders(s, settings);
			if (!missing.isEmpty())
			{
				client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
					"<col=4fc3cf>Tempoross Autopilot</col>: you didn't bring " + String.join(" or ", missing) + ".", null);
			}
		}
		if (region != Ids.COVE_REGION)
		{
			inLobby = lobby;
		}
	}

	/** Finds what the step points at, for the scene overlay. */
	private void resolveTargets(Instruction step)
	{
		NPC npc = null;
		GameObject obj = null;
		Target t = step.getTarget();
		switch (t)
		{
			case DOUBLE_SPOT:
				npc = tracker.getDoubleSpot();
				break;
			case FISHING_SPOT:
				npc = tracker.getDoubleSpot() != null ? tracker.getDoubleSpot() : tracker.getFishingSpot();
				break;
			case CRATE:
				npc = tracker.nearestNpc(tracker.getCrates());
				break;
			case OTHER_CRATE:
				npc = tracker.getOtherCrate();
				break;
			case DROP_CRATE:
				npc = tracker.getDropCrate() != null ? tracker.getDropCrate() : tracker.nearestNpc(tracker.getCrates());
				break;
			case SPIRIT_POOL:
				npc = poolOnYourSide();
				break;
			case FIRE:
				npc = tracker.nearestNpc(tracker.getFires());
				break;
			case SHRINE:
				obj = tracker.nearestObject(tracker.getShrines());
				break;
			case TETHER:
				obj = tracker.nearestObject(tracker.getTethers());
				break;
			case DAMAGED_TETHER:
				obj = tracker.nearestObject(tracker.getDamagedTethers());
				break;
			case WATER_PUMP:
				obj = tracker.nearestObject(tracker.getPumps());
				break;
			default:
				break;
		}
		targetNpc = npc;
		targetObject = obj;
		targetCrate = tracker.nearestNpc(tracker.getCrates());
	}

	/** Floods the walking distances out from the player once per tick. */
	private void updatePathfinder(Snapshot s)
	{
		if (s.phase == Phase.IDLE)
		{
			return;
		}
		Player me = client.getLocalPlayer();
		WorldPoint here = me == null ? null : me.getWorldLocation();
		pathfinder.update(client.getTopLevelWorldView(), here, null, null);
	}

	/**
	 * The spirit pool to use: the one you can walk to soonest (there's one each side, and the
	 * straight-line nearest can be across the water), picked once and kept for the round.
	 */
	private NPC poolOnYourSide()
	{
		NPC chosen = tracker.getChosenPool();
		if (chosen != null)
		{
			return chosen;
		}
		NPC best = null;
		int bestTicks = Integer.MAX_VALUE;
		for (NPC pool : tracker.getPools())
		{
			WorldPoint p = pool.getWorldLocation();
			int ticks = p == null || !pathfinder.isReady() ? -1 : pathfinder.ticksToArea(p, npcSize(pool));
			if (ticks >= 0 && ticks < bestTicks)
			{
				bestTicks = ticks;
				best = pool;
			}
		}
		if (best == null)
		{
			return tracker.getAnySpiritPool();
		}
		tracker.setChosenPool(best);
		return best;
	}

	/** Works out the walking route to the target, like GOTR Coach's path line. */
	private void updatePath(Snapshot s)
	{
		if (config.pathStyle() == TemporossAutopilotConfig.PathStyle.OFF && !config.minimapPath() || s.phase == Phase.IDLE)
		{
			path = Collections.emptyList();
			pathTiles = Collections.emptyList();
			return;
		}
		List<WorldPoint> tiles;
		if (targetObject != null)
		{
			tiles = pathfinder.pathTo(targetObject);
		}
		else if (targetNpc != null)
		{
			tiles = pathfinder.pathToArea(targetNpc.getWorldLocation(), npcSize(targetNpc));
		}
		else
		{
			tiles = Collections.emptyList();
		}
		pathTiles = tiles;
		path = tiles.isEmpty() ? tiles : pathfinder.simplify(tiles, config.pathDetail());
	}

	private static int npcSize(NPC npc)
	{
		NPCComposition comp = npc.getTransformedComposition();
		if (comp == null)
		{
			comp = npc.getComposition();
		}
		return comp == null ? 1 : Math.max(1, comp.getSize());
	}

	private void alerts(Snapshot s)
	{
		if (s.phase != Phase.ENERGY)
		{
			stormWarned = false;
		}
		else if (config.notifyStorm() && s.storm >= config.stormWarnAt() && !stormWarned)
		{
			stormWarned = true;
			notifier.notify("Tempoross Autopilot: storm at " + s.storm + "%. Load your fish!");
		}
		else if (s.storm >= 0 && s.storm < config.stormWarnAt() - 10)
		{
			stormWarned = false;
		}

		int permits = s.inGame() ? Permits.earned(s.points) : 0;
		if (permits > lastPermits && config.notifyPermit())
		{
			notifier.notify("Tempoross Autopilot: permit " + permits + " earned (" + String.format("%,d", s.points) + " points).");
		}
		lastPermits = permits;
	}

	private void onDoubleSpot()
	{
		if (config.notifyDouble())
		{
			notifier.notify("Tempoross Autopilot: a double harpoonfish spot appeared.");
		}
	}

	private void onWave()
	{
		if (config.notifyWave() && client.getVarbitValue(net.runelite.api.gameval.VarbitID.TEMPOROSS_TETHERED) == 0)
		{
			notifier.notify("Tempoross Autopilot: wave incoming! Tether to a mast or totem.");
		}
	}

	// ------------------------------------------------------------------ game end

	private void onGameEnd(GameRecord r)
	{
		// A game with no points is a false start (joined as it ended, or a loading blip): don't record it.
		if (r.points <= 0)
		{
			return;
		}
		r.style = PlayStyle.effective(config.playStyle(), config.gameMode());
		r.mode = config.gameMode();
		Grader.grade(r, config.pointsTarget());
		lastGame = r;
		session.add(r);
		List<String> beaten = bests.update(r);
		history.add(r);
		while (history.size() > HISTORY_MAX)
		{
			history.remove(0);
		}
		if (config.saveHistory())
		{
			saveHistory();
		}
		if (config.chatSummary())
		{
			String msg = "<col=4fc3cf>Tempoross Autopilot</col>: " + r.grade + " (" + r.score + ") · "
				+ String.format("%,d", r.points) + " points · " + r.permits() + " permit" + (r.permits() == 1 ? "" : "s")
				+ (r.bonusChance() > 0 ? " + " + r.bonusChance() + "%" : "")
				+ (r.tips.isEmpty() ? "" : " · " + r.tips.get(0));
			client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", msg, null);
			if (!beaten.isEmpty())
			{
				client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "<col=f0b44c>New personal best</col>: " + String.join(", ", beaten), null);
			}
		}
		refreshPanel();
	}

	private void saveHistory()
	{
		StringBuilder sb = new StringBuilder();
		for (GameRecord r : getHistory())
		{
			if (sb.length() > 0)
			{
				sb.append(';');
			}
			sb.append(r.serialize());
		}
		configManager.setRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_HISTORY, sb.toString());
		configManager.setRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_BESTS, bests.serialize());
		if (tracker != null)
		{
			configManager.setRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_DOUBLE_LIFE, tracker.serializeDoubleLife());
		}
	}

	private void loadHistory()
	{
		historyLoaded = true;
		history.clear();
		String saved = configManager.getRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_HISTORY);
		if (saved != null && !saved.isEmpty())
		{
			for (String line : saved.split(";"))
			{
				GameRecord r = GameRecord.parse(line);
				if (r != null)
				{
					Grader.grade(r, config.pointsTarget());
					history.add(r);
				}
			}
		}
		bests = PersonalBests.parse(configManager.getRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_BESTS));
		gear.load(configManager.getRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_GEAR));
		String life = configManager.getRSProfileConfiguration(TemporossAutopilotConfig.GROUP, KEY_DOUBLE_LIFE);
		if (life != null && tracker != null)
		{
			tracker.loadDoubleLife(life);
		}
		gear.sawCarried(ids(client.getItemContainer(InventoryID.INV)), ids(client.getItemContainer(InventoryID.WORN)));
		if (!history.isEmpty())
		{
			lastGame = history.get(history.size() - 1);
		}
		refreshPanel();
	}

	/** Repaints the side panel on the Swing thread (safe to call from any thread). */
	private void refreshPanel()
	{
		TemporossAutopilotPanel p = panel;
		if (p != null)
		{
			SwingUtilities.invokeLater(p::refresh);
		}
	}

	// ------------------------------------------------------------------ getters

	public GameTracker getTracker()
	{
		return tracker;
	}

	public Snapshot getSnapshot()
	{
		return snapshot;
	}

	public Instruction getInstruction()
	{
		return instruction;
	}

	public NPC getTargetNpc()
	{
		NPC npc = targetNpc;
		return npc != null && npc.getComposition() != null ? npc : null;
	}

	public GameObject getTargetObject()
	{
		return targetObject;
	}

	public List<WorldPoint> getPath()
	{
		return path;
	}

	public List<WorldPoint> getPathTiles()
	{
		return pathTiles;
	}

	public NPC getTargetCrate()
	{
		NPC crate = targetCrate;
		return crate != null && crate.getComposition() != null ? crate : null;
	}

	public List<Instruction> getUpcoming()
	{
		return upcoming;
	}

	/** Coming-up timers as of the last game tick (for the side panel). */
	public List<com.toadfx.temporossautopilot.overlay.ComingUp.Row> getComingUp()
	{
		return comingUp;
	}

	/** True when the overlays should stay small: the fixed game window on Auto, or Compact / Side panel only. */
	public boolean isCompact()
	{
		return compact;
	}

	/** Fish loaded so far in this solo leg. */
	public int getLoadDone()
	{
		return loadDone;
	}

	public int getLoadTarget()
	{
		return loadTarget;
	}

	public Session getSession()
	{
		return session;
	}

	public PersonalBests getBests()
	{
		return bests;
	}

	public GameRecord getLastGame()
	{
		return lastGame;
	}

	public List<GameRecord> getHistory()
	{
		synchronized (history)
		{
			return Collections.unmodifiableList(new ArrayList<>(history));
		}
	}
}
