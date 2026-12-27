// Run with:  java tools/Simulator.java http://localhost:8080 <webhook-secret> [orders] [riders]
// The server needs EVAL_MODE=true. Uses only the JDK.
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class Simulator {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static String base, secret;
    record Actor(long id, String token) {}

    static HttpResponse<String> call(String method, String path, String body, String... headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) request.headers(headers);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static List<Actor> actors(String json, String group) {
        var block = Pattern.compile("\"" + group + "\":\\[(.*?)\\]").matcher(json);
        var list = new ArrayList<Actor>();
        if (block.find()) {
            var m = Pattern.compile("\"id\":(\\d+),\"token\":\"([^\"]+)\"").matcher(block.group(1));
            while (m.find()) list.add(new Actor(Long.parseLong(m.group(1)), m.group(2)));
        }
        return list;
    }

    static String bearer(Actor a) { return "Bearer " + a.token(); }

    public static void main(String[] args) throws Exception {
        base = args[0];
        secret = args[1];
        int orderCount = args.length > 2 ? Integer.parseInt(args[2]) : 200;
        int riderCount = args.length > 3 ? Integer.parseInt(args[3]) : 100;
        String setup = call("POST", "/api/eval/actors", "{\"riders\":" + riderCount + ",\"restaurants\":10,"
                + "\"customers\":20,\"near\":{\"lat\":12.97,\"lng\":77.59},\"rider_capacity\":2}").body();
        var riders = actors(setup, "riders");
        var restaurants = actors(setup, "restaurants");
        var customers = actors(setup, "customers");
        var assigned = new ConcurrentHashMap<Long, Set<Long>>(); // order -> riders that accepted it
        var finished = ConcurrentHashMap.<Long>newKeySet();
        var timer = Executors.newScheduledThreadPool(32);

        for (Actor rider : riders) {
            timer.scheduleWithFixedDelay(() -> { // ping every 5 seconds, with small movement
                try {
                    call("POST", "/api/riders/" + rider.id() + "/location", "{\"lat\":" + (12.97 + Math.random() / 100)
                            + ",\"lng\":" + (77.59 + Math.random() / 100) + "}", "Authorization", bearer(rider));
                } catch (Exception e) { System.err.println(e); }
            }, 0, 5, TimeUnit.SECONDS);
            timer.scheduleWithFixedDelay(() -> { // accept offers, then deliver
                try {
                    var body = call("GET", "/api/riders/" + rider.id() + "/offers", null,
                            "Authorization", bearer(rider)).body();
                    var m = Pattern.compile("\\{[^{}]*\\}").matcher(body.substring(body.indexOf('[') + 1));
                    while (m.find()) {
                        long offer = number(m.group(), "offer_id"), order = number(m.group(), "order_id");
                        var res = call("POST", "/api/riders/" + rider.id() + "/offers/" + offer + "/accept", "{}",
                                "Authorization", bearer(rider));
                        if (res.statusCode() == 200) {
                            assigned.computeIfAbsent(order, k -> ConcurrentHashMap.newKeySet()).add(rider.id());
                            for (String s : new String[] {"PICKED_UP", "DELIVERED"}) {
                                call("POST", "/api/orders/" + order + "/status", "{\"status\":\"" + s + "\"}",
                                        "Authorization", bearer(rider));
                            }
                            finished.add(order);
                        }
                    }
                } catch (Exception e) { System.err.println(e); }
            }, 1, 1, TimeUnit.SECONDS);
        }

        int created = 0;
        for (int i = 0; i < orderCount; i++) {
            Actor customer = customers.get(i % customers.size());
            Actor restaurant = restaurants.get(i % restaurants.size());
            var res = call("POST", "/api/orders", "{\"restaurant_id\":" + restaurant.id() + ",\"total\":250}",
                    "Authorization", bearer(customer), "Idempotency-Key", UUID.randomUUID().toString());
            if (res.statusCode() != 201) {
                System.out.println("create failed: " + res.body());
                continue;
            }
            long order = number(res.body(), "id");
            pay(order);
            for (String s : new String[] {"ACCEPTED", "READY"}) {
                call("POST", "/api/orders/" + order + "/status", "{\"status\":\"" + s + "\"}",
                        "Authorization", bearer(restaurant));
            }
            created++;
        }
        long deadline = System.currentTimeMillis() + 120_000;
        while (finished.size() < created && System.currentTimeMillis() < deadline) Thread.sleep(1000);
        timer.shutdownNow();
        long doubles = assigned.values().stream().filter(s -> s.size() > 1).count();
        System.out.println("created=" + created + " delivered=" + finished.size() + " doubleAssigned=" + doubles);
        System.exit(0);
    }

    static long number(String json, String field) {
        var m = Pattern.compile("\"" + field + "\":(\\d+)").matcher(json);
        if (!m.find()) throw new IllegalStateException("no " + field + " in " + json);
        return Long.parseLong(m.group(1));
    }

    static void pay(long order) throws Exception {
        long t = System.currentTimeMillis() / 1000;
        String body = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":"
                + order + ",\"amount\":250}}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((t + "." + body).getBytes()));
        call("POST", "/api/payments/webhook", body, "X-Signature", "t=" + t + ",v1=" + sig);
    }
}
