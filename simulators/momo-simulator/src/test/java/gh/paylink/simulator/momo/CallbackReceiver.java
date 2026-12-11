package gh.paylink.simulator.momo;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The client's webhook endpoint: a real HTTP server on localhost that records every callback. It can
 * be told to answer 500 to a reference's next callbacks.
 */
public final class CallbackReceiver {

    /** One callback as it arrived; {@code accepted} says whether it was answered 200. */
    public record Received(String reference, String signature, String body, boolean accepted) {
    }

    private final HttpServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final Map<String, AtomicInteger> failuresLeft = new ConcurrentHashMap<>();

    CallbackReceiver() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/callbacks", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String reference = JsonPath.read(body, "$.reference");
            AtomicInteger left = failuresLeft.get(reference);
            boolean accept = left == null || left.getAndDecrement() <= 0;
            received.add(new Received(reference, exchange.getRequestHeaders().getFirst("X-Momo-Signature"), body, accept));
            exchange.sendResponseHeaders(accept ? 200 : 500, -1);
            exchange.close();
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/callbacks";
    }

    /** Answers 500 to the next {@code times} callbacks for {@code reference}. */
    public void failFor(String reference, int times) {
        failuresLeft.put(reference, new AtomicInteger(times));
    }

    public List<Received> callbacksFor(String reference) {
        return received.stream().filter(r -> r.reference().equals(reference)).toList();
    }
}
