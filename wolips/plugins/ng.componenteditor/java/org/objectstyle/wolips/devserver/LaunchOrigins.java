package org.objectstyle.wolips.devserver;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;

import org.eclipse.debug.core.ILaunch;

/**
 * Who started each launch: the dev server records the launches it makes, so the Running Apps
 * view can tell an app an agent started from one the developer started in Eclipse.
 *
 * <p>Every launch through {@link LaunchHandler} (and so {@code /launch} and {@code /restart}) is
 * recorded as {@link RunningApps.Origin#AGENT}, unless the call runs inside {@link #asDeveloper},
 * which the view uses for its own Restart action. A launch with no record was started some other
 * way, which in practice is the developer, from Eclipse's own launch UI.
 *
 * <p>Keyed weakly by the launch: Eclipse removes terminated launches eventually, and their
 * records go with them.
 */
final class LaunchOrigins {

	private static final Map<ILaunch, RunningApps.Origin> _origins = Collections.synchronizedMap(new WeakHashMap<>());

	/** The origin launches made on this thread get; AGENT unless inside {@link #asDeveloper}. */
	private static final ThreadLocal<RunningApps.Origin> _currentOrigin = ThreadLocal.withInitial(() -> RunningApps.Origin.AGENT);

	private LaunchOrigins() {
	}

	/** Records a launch the dev server just made, with the origin of the current call. */
	static void recordLaunch(ILaunch launch) {
		if (launch != null) {
			_origins.put(launch, _currentOrigin.get());
		}
	}

	/** Who started the launch: AGENT or DEVELOPER as recorded, DEVELOPER when the dev server didn't make it. */
	static RunningApps.Origin of(ILaunch launch) {
		final RunningApps.Origin origin = launch == null ? null : _origins.get(launch);
		return origin == null ? RunningApps.Origin.DEVELOPER : origin;
	}

	/** Runs {@code work} with launches it makes recorded as the developer's. */
	static <T> T asDeveloper(Supplier<T> work) {
		final RunningApps.Origin previous = _currentOrigin.get();
		_currentOrigin.set(RunningApps.Origin.DEVELOPER);
		try {
			return work.get();
		}
		finally {
			_currentOrigin.set(previous);
		}
	}
}
