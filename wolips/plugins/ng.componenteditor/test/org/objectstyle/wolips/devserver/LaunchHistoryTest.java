package org.objectstyle.wolips.devserver;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.Test;

/**
 * The launch history: one run per configuration, the latest first, kept to a bound, saved and
 * read back; and which of its runs the Running Apps view shows.
 */
public class LaunchHistoryTest {

	private static LaunchHistory.Run run(String config, long endedMillis) {
		return new LaunchHistory.Run(config, "MyApp", "MyApp", "ng", 1200, "debug", endedMillis - 60_000, endedMillis, 143, RunningApps.Origin.AGENT);
	}

	@Test
	public void aConfigurationKeepsOnlyItsLatestRunAtTheTop() {
		final List<LaunchHistory.Run> runs = new ArrayList<>();
		LaunchHistory.addTo(runs, run("A", 1));
		LaunchHistory.addTo(runs, run("B", 2));
		LaunchHistory.addTo(runs, run("A", 3));
		assertEquals(2, runs.size());
		assertEquals("A", runs.get(0).configName());
		assertEquals(3, runs.get(0).endedMillis());
		assertEquals("B", runs.get(1).configName());
	}

	@Test
	public void theHistoryIsBounded() {
		final List<LaunchHistory.Run> runs = new ArrayList<>();
		for (int i = 0; i < LaunchHistory.MAX_RUNS + 5; i++) {
			LaunchHistory.addTo(runs, run("Config " + i, i));
		}
		assertEquals(LaunchHistory.MAX_RUNS, runs.size());
		assertEquals("the newest stays", "Config " + (LaunchHistory.MAX_RUNS + 4), runs.get(0).configName());
	}

	@Test
	public void runsSurviveSavingAndReading() {
		final List<LaunchHistory.Run> runs = List.of(
				run("MyApp - Local", 1_800_000_000_000L),
				new LaunchHistory.Run("Bare", null, null, null, null, "run", null, 5L, null, RunningApps.Origin.DEVELOPER));
		assertEquals(runs, LaunchHistory.decode(LaunchHistory.encode(runs)));
	}

	@Test
	public void aDamagedLineIsSkipped() {
		final String good = LaunchHistory.encode(List.of(run("Good", 10)));
		final List<LaunchHistory.Run> read = LaunchHistory.decode("garbage\nA\tB\n" + good + "X\t\t\t\t\t\t\tnot a number\t\tAGENT\n\n");
		assertEquals(1, read.size());
		assertEquals("Good", read.get(0).configName());
	}

	@Test
	public void theViewShowsRunsOfConfigurationsThatExistAndAreNotRunning() {
		final List<RunningApps.App> apps = RunningApps.history(
				List.of(run("Stopped", 3), run("Running", 2), run("Deleted", 1)),
				Set.of("Running"),
				Set.of("Stopped", "Running"));
		assertEquals(1, apps.size());
		final RunningApps.App app = apps.get(0);
		assertEquals("Stopped", app.configName());
		assertFalse(app.running());
		assertEquals(Long.valueOf(3), app.endedMillis());
		assertEquals("debug", app.mode());
		assertEquals(RunningApps.Origin.AGENT, app.origin());
	}
}
