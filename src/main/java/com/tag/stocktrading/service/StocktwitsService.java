package com.tag.stocktrading.service;

import com.fasterxml.jackson.databind.*;
import com.tag.stocktrading.model.Social;
import com.tag.stocktrading.nlp.SentimentService;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;

/**
 * Pulls Stocktwits messages for a symbol and scores with SentimentService.
 * Public endpoints; mind their rate limits & attribution.
 */
public class StocktwitsService {
    private final HttpClient http = HttpClient.newBuilder().build();
    private static final ObjectMapper M = new ObjectMapper();

    private final SentimentService sentiment;
    private final int lookbackHours;
    private final int maxMsgs;

    public StocktwitsService(SentimentService sentiment, int lookbackHours, int maxMsgs) {
        this.sentiment = sentiment;
        this.lookbackHours = lookbackHours;
        this.maxMsgs = maxMsgs;
    }

    public Social fetchCounts(String ticker) throws Exception {
        String url = "https://api.stocktwits.com/api/2/streams/symbol/"
                   + URLEncoder.encode(ticker, StandardCharsets.UTF_8) + ".json";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Accept", "application/json")
                .GET().build();
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new RuntimeException("Stocktwits fetch failed " + r.statusCode());
        }

        JsonNode root = M.readTree(r.body());
        JsonNode msgs = root.path("messages");
        if (!msgs.isArray()) return new Social(0, 0, 0, 0);

        ZonedDateTime cutoff = ZonedDateTime.now(ZoneId.of("UTC")).minusHours(lookbackHours);
        int pos = 0, neg = 0, count = 0;
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss Z yyyy", java.util.Locale.ENGLISH);

        for (JsonNode m : msgs) {
            if (count >= maxMsgs) break;
            String body = m.path("body").asText("");
            String createdAt = m.path("created_at").asText(""); // e.g. "Mon Jan 02 15:04:05 +0000 2006"
            if (!createdAt.isEmpty()) {
                try {
                    ZonedDateTime when = ZonedDateTime.parse(createdAt, fmt);
                    if (when.isBefore(cutoff)) continue;
                } catch (Exception ignore) {}
            }
            double s = sentiment.score(body);
            if (s > 0.2) pos++; else if (s < -0.2) neg++;
            count++;
        }
        // Map Stocktwits to "twitter" fields to reuse your schema
        return new Social(0, 0, pos, neg);
    }
}
