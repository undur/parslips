package org.objectstyle.wolips.devserver;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.objectstyle.wolips.componenteditor.ComponenteditorPlugin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

/**
 * A tiny loopback-only HTTP server that lets a running WebObjects / ng-objects
 * application drive Eclipse — most usefully, letting an exception page in the
 * browser link directly to the offending source line, which opens in Eclipse
 * when clicked.
 *
 * <p>This is a modern reimplementation of the old WOLips "womodeler" server
 * (originally a hand-rolled {@code ServerSocket} loop). It is wire-compatible
 * with existing runtime clients — Wonder's {@code ERXExceptionPage} and the
 * {@code WOLips} framework's {@code WOLipsUtilities} — which generate URLs of
 * the form:
 *
 * <pre>
 *   http://localhost:9485/openJavaFile?app=APP&amp;className=FQCN&amp;lineNumber=N
 *   http://localhost:9485/openComponent?app=APP&amp;component=NAME
 *   http://localhost:9485/refresh?path=PATH
 *   http://localhost:9485/refreshProject?project=NAME[&amp;build=false]
 * </pre>
 *
 * <h2>Security</h2>
 * <b>Loopback-only.</b> The server binds to {@code 127.0.0.1}, never to all
 * interfaces. The original WOLips server bound to every interface, which
 * exposed an "open arbitrary files in my IDE" endpoint to the local network.
 * We never do that — and loopback binding <em>is</em> the security boundary.
 * Anything that can reach a server on the loopback interface is already
 * running code on the machine, at which point an IDE endpoint is the least of
 * one's worries.
 *
 * <p>For that reason there is no password. The original server (and Wonder's
 * exception page) used a {@code pw} query parameter, but on a loopback-only
 * server it was pure friction with no security benefit: both the IDE and the
 * runtime had to agree on a shared secret, and getting it wrong meant links
 * silently 401'd. We simply ignore any {@code pw} parameter that legacy
 * clients still send.
 *
 * <p>Note that query strings from the runtime may use either {@code &amp;} or
 * the HTML-escaped {@code &amp;amp;} as the parameter separator (the two
 * runtime code paths differ), so {@link #parseQuery} tolerates both.
 */
public class DevServer {

	/** Default port — matches the {@code wolips.port} default used by runtime clients. */
	public static final int DEFAULT_PORT = 9485;

	private final int _port;
	private HttpServer _httpServer;

	/**
	 * @param port the TCP port to listen on (loopback only)
	 */
	public DevServer(int port) {
		_port = port;
	}

	public int getPort() {
		return _port;
	}

	/**
	 * Starts the server on the loopback interface. Idempotent-ish: if already
	 * started, this throws from {@link HttpServer#bind} — callers should stop
	 * before restarting.
	 */
	public synchronized void start() throws IOException {
		InetAddress loopback = InetAddress.getLoopbackAddress();
		_httpServer = HttpServer.create(new InetSocketAddress(loopback, _port), 0);
		// The port is bound from here on. Should anything below fail, release it: a bound port
		// that nothing accepts on makes every client hang instead of being refused, and blocks
		// a restart from the preference page with "port already in use".
		try {
			_httpServer.createContext("/openJavaFile", new RequestHandler(new OpenJavaFileHandler()));
			_httpServer.createContext("/openComponent", new RequestHandler(new OpenComponentHandler()));
			_httpServer.createContext("/refresh", new RequestHandler(new RefreshHandler()));
			_httpServer.createContext("/refreshProject", new RequestHandler(new RefreshProjectHandler()));
			_httpServer.createContext("/refreshGit", new RequestHandler(new RefreshGitHandler()));
			_httpServer.createContext("/validate", new RequestHandler(new ValidateComponentHandler()));
			_httpServer.createContext("/revalidate", new RequestHandler(new RevalidateHandler()));
			_httpServer.createContext("/purgeMarkers", new RequestHandler(new PurgeMarkersHandler()));
			_httpServer.createContext("/elementApi", new RequestHandler(new ElementApiHandler()));
			_httpServer.createContext("/registerApp", new RequestHandler(new RegisterAppHandler()));
			_httpServer.createContext("/apps", new RequestHandler(new AppsHandler()));
			_httpServer.createContext("/launch", new RequestHandler(new LaunchHandler()));
			_httpServer.createContext("/stop", new RequestHandler(new StopHandler()));
			_httpServer.createContext("/restart", new RequestHandler(new RestartHandler()));
			_httpServer.createContext("/status", new RequestHandler(new StatusHandler()));
			_httpServer.createContext("/problems", new RequestHandler(new ProblemsHandler()));
			_httpServer.createContext("/console", new RequestHandler(new ConsoleHandler()));
			_httpServer.createContext("/breakpoints", new RequestHandler(new BreakpointsHandler()));
			_httpServer.createContext("/openProject", new RequestHandler(new OpenProjectHandler()));
			_httpServer.createContext("/activity", new RequestHandler(new ActivityHandler()));
			_httpServer.createContext("/watch", new RequestHandler(new WatchHandler()));
			_httpServer.createContext("/dialogs", new RequestHandler(new DialogsHandler()));
			_httpServer.createContext("/createProject", new RequestHandler(new CreateProjectHandler()));
			_httpServer.createContext("/importProject", new RequestHandler(new ImportProjectHandler()));
			_httpServer.createContext("/elementRegistry", new RequestHandler(new ElementRegistryHandler()));
			_httpServer.createContext("/componentApi", new RequestHandler(new ComponentApiHandler()));
			_httpServer.createContext("/keypath", new RequestHandler(new KeypathHandler()));
			_httpServer.createContext("/find", new RequestHandler(new FindHandler()));
			_httpServer.createContext("/callers", new RequestHandler(new CallersHandler()));
			_httpServer.createContext("/rename", new RequestHandler(new RenameHandler()));
			_httpServer.createContext("/quickfix", new RequestHandler(new QuickfixHandler()));
			_httpServer.createContext("/context", new RequestHandler(new ContextHandler()));
			_httpServer.createContext("/threads", new RequestHandler(new ThreadsHandler()));
			_httpServer.createContext("/where", new RequestHandler(new WhereHandler()));
			// "/" catches every otherwise-unmatched path, so the index doubles as the 404:
			// a typo'd endpoint answers with the list of real ones.
			_httpServer.createContext("/", new RequestHandler(new IndexHandler()));

			// Start following launch consoles so /console can serve them (incl. post-mortem).
			ConsoleBuffer.install();

			// Record the apps that stop, for the Running Apps view's history.
			LaunchHistory.install();

			// Resume the debugger's unasked-for suspensions in dev-server launches (a hang, otherwise).
			AutoResume.install();

			// Use a small daemon thread pool. Requests are short-lived (open an
			// editor, refresh a resource) and arrive one at a time in practice.
			_httpServer.setExecutor(java.util.concurrent.Executors.newCachedThreadPool(runnable -> {
				Thread t = new Thread(runnable, "Parsley Dev Server Request");
				t.setDaemon(true);
				return t;
			}));

			_httpServer.start();
		}
		catch (Throwable t) {
			_httpServer.stop(0);
			_httpServer = null;
			throw t;
		}
	}

	public synchronized void stop() {
		if (_httpServer != null) {
			// Delay 0 = stop immediately, don't wait for in-flight exchanges.
			_httpServer.stop(0);
			_httpServer = null;
		}
	}

	public synchronized boolean isRunning() {
		return _httpServer != null;
	}

	/**
	 * Adapts a {@link DevServerHandler} to the JDK {@link HttpHandler}, parsing
	 * the query string and applying uniform response/error handling. Any
	 * {@code pw} parameter that legacy clients send is simply ignored (see the
	 * class-level note on why there is no password).
	 */
	private final class RequestHandler implements HttpHandler {
		private final DevServerHandler _delegate;

		RequestHandler(DevServerHandler delegate) {
			_delegate = delegate;
		}

		@Override
		public void handle(HttpExchange exchange) throws IOException {
			// Recorded into the ActivityLog after the response is sent (never before —
			// recording must not add latency), so /activity and /watch can show what
			// the server is being asked to do.
			final long startNanos = System.nanoTime();
			final String path = exchange.getRequestURI().getPath();
			final String rawQuery = exchange.getRequestURI().getRawQuery();
			try {
				Map<String, String> params = parseQuery(rawQuery);
				// A handler may return a response body (e.g. validation JSON); a null
				// return is the fire-and-forget case, answered with a plain "ok".
				String body = _delegate.handle(params);
				final String sent = body != null ? body : "ok";
				respond(exchange, 200, sent);
				ActivityLog.record(path, rawQuery, 200, elapsedMillis(startNanos), sent);
			}
			catch (Exception e) {
				ComponenteditorPlugin.getDefault().log(e);
				// JSON like every other failure, so a client never parses two shapes. The 500
				// (and "internal") is what tells it apart from an "error" about the call itself:
				// this is a dev-server bug, and retrying or rephrasing won't help.
				final String sent = "{\"error\":" + DevServerJson.str("internal error: " + e) + ",\"internal\":true}";
				ActivityLog.record(path, rawQuery, 500, elapsedMillis(startNanos), sent);
				try {
					respond(exchange, 500, sent);
				}
				catch (IOException ignored) {
					// Connection already gone — nothing useful to do.
				}
			}
			finally {
				exchange.close();
			}
		}

		private long elapsedMillis(long startNanos) {
			return (System.nanoTime() - startNanos) / 1_000_000;
		}
	}

	private static void respond(HttpExchange exchange, int code, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		// Advertise JSON or HTML when the body is one, so clients (curl | jq, and the
		// browser opening /watch) treat it correctly; everything else is plain text.
		exchange.getResponseHeaders().set("Content-Type", contentTypeFor(body));
		exchange.sendResponseHeaders(code, bytes.length);
		try (OutputStream os = exchange.getResponseBody()) {
			os.write(bytes);
		}
	}

	private static String contentTypeFor(String body) {
		if (body != null && !body.isEmpty()) {
			char first = body.charAt(0);
			if (first == '{' || first == '[') {
				return "application/json; charset=utf-8";
			}
			// The /watch page is the one HTML response; a browser given text/plain
			// would render its source instead of the page.
			if (first == '<') {
				return "text/html; charset=utf-8";
			}
		}
		return "text/plain; charset=utf-8";
	}

	/**
	 * Parses a raw query string into decoded key/value pairs. Tolerates both
	 * {@code &} and the HTML-escaped {@code &amp;} as separators, because the
	 * two runtime code paths that build these URLs differ on which they use.
	 *
	 * @param rawQuery the raw (still-encoded) query string, or {@code null}
	 * @return a map of decoded parameter names to decoded values (never null)
	 */
	static Map<String, String> parseQuery(String rawQuery) {
		Map<String, String> result = new HashMap<>();
		if (rawQuery == null || rawQuery.isEmpty()) {
			return result;
		}
		// Normalize the escaped separator to a plain one before splitting.
		String normalized = rawQuery.replace("&amp;", "&");
		for (String pair : normalized.split("&")) {
			if (pair.isEmpty()) {
				continue;
			}
			int eq = pair.indexOf('=');
			if (eq == -1) {
				result.put(decode(pair), "");
			}
			else {
				result.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
			}
		}
		return result;
	}

	private static String decode(String s) {
		return URLDecoder.decode(s, StandardCharsets.UTF_8);
	}
}
