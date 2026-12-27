package com.tomatolive.rider;

import java.util.List;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoRadiusCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

// Positions live only in Redis (memory): pings are frequent and only the latest one matters
@Service
public class LocationService {
    private static final String GEO = "riders:geo";   // rider id -> position
    private static final String SEEN = "riders:seen"; // rider id -> time of last ping
    private static final long OFFLINE_AFTER_MS = 60_000;

    private final StringRedisTemplate redis;

    public LocationService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void ping(long riderId, double lat, double lng) {
        String id = Long.toString(riderId);
        redis.opsForGeo().add(GEO, new Point(lng, lat), id); // Redis wants longitude first
        redis.opsForZSet().add(SEEN, id, System.currentTimeMillis());
    }

    public boolean online(String id) {
        Double seen = redis.opsForZSet().score(SEEN, id);
        return seen != null && seen >= System.currentTimeMillis() - OFFLINE_AFTER_MS;
    }

    // Online riders within 5 km, nearest first
    public List<Long> nearest(double lat, double lng) {
        var results = redis.opsForGeo().radius(GEO,
                new Circle(new Point(lng, lat), new Distance(5, Metrics.KILOMETERS)),
                GeoRadiusCommandArgs.newGeoRadiusArgs().sortAscending().limit(500));
        if (results == null) {
            return List.of();
        }
        return results.getContent().stream()
                .map(r -> r.getContent().getName())
                .filter(this::online)
                .map(Long::parseLong)
                .toList();
    }

    // Returns {lat, lng}, or null if unknown or offline
    public double[] position(long riderId) {
        String id = Long.toString(riderId);
        if (!online(id)) {
            return null;
        }
        var points = redis.opsForGeo().position(GEO, id);
        if (points == null || points.isEmpty() || points.get(0) == null) {
            return null;
        }
        return new double[] {points.get(0).getY(), points.get(0).getX()};
    }

    @Scheduled(fixedDelay = 10_000) // remove silent riders so searches stay small
    public void removeOffline() {
        double cutoff = System.currentTimeMillis() - OFFLINE_AFTER_MS;
        var stale = redis.opsForZSet().rangeByScore(SEEN, 0, cutoff);
        if (stale != null && !stale.isEmpty()) {
            redis.opsForGeo().remove(GEO, stale.toArray(new String[0]));
            redis.opsForZSet().removeRangeByScore(SEEN, 0, cutoff);
        }
    }
}
