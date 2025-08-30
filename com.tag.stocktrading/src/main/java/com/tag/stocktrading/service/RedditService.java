package com.tag.stocktrading.service;

import com.fasterxml.jackson.databind.*;
import com.tag.stocktrading.nlp.SentimentService;
import com.tag.stocktrading.model.Social;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Pulls Reddit posts for a set of subreddits and scores with SentimentService.
 * Uses Reddit "script" app OAuth (username/password).
 */
public class RedditService {
    private final String clientId;
    private final String clientSecret;
    private final String username;
    private final String password;
    private final String userAgent;
    private final List<String> subreddits;
    private final int lookbackDays;
    private final SentimentService sentiment;

    private final HttpClient http = HttpClient.newBuilder().build();
    private static final ObjectMapper M = new ObjectMapper();

    private String bearerToken = null;
    private Instant tokenExpires = Instant.EPOCH;

    // Accept both $MSFT and bare MSFT as a whole word
    private static Pattern cashtag(String t) {
        String safe = Pattern.quote(t.toUpperCase(Locale.ROOT));
        return Pattern.compile("(^|[^A-Z0-9])\\$?" + safe + "([^A-Z0-9]|$)");
    }

    public RedditService(String clientId, String clientSecret, String username, String password,
                         String userAgent, List<String> subreddits, int lookbackDays,
                         SentimentService sentiment) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.username = username;
        this.password = password;
        this.userAgent = userAgent != null ? userAgent : "trading-signal-app/1.0";
        this.subreddits = subreddits;
        this.lookbackDays = lookbackDays;
        this.sentiment = sentiment;
    }

    public Social fetchCounts(String ticker) throws Exception {
        ensureToken();
        Pattern p = cashtag(ticker);
        ZonedDateTime cutoff = ZonedDateTime.now(ZoneId.of("UTC")).minusDays(lookbackDays);

        int pos = 0, neg = 0;
        for (String sub : subreddits) {
            // Use "new" listing; filter locally by ticker regex and cutoff
            String url = "https://oauth.reddit.com/r/" + URLEncoder.encode(sub, StandardCharsets.UTF_8)
                       + "/new?limit=100";
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("Authorization", "Bearer " + bearerToken)
                    .header("User-Agent", userAgent)
                    .GET().build();
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) continue;

            JsonNode root = M.readTree(r.body()).path("data").path("children");
            if (!root.isArray()) continue;

            for (JsonNode child : root) {
                JsonNode d = child.path("data");
                String title = d.path("title").asText("");
                String self  = d.path("selftext").asText("");
                String text = (title + " " + self).trim();

                // created_utc is seconds epoch
                long created = d.path("created_utc").asLong(0);
                if (created > 0) {
                    ZonedDateTime when = Instant.ofEpochSecond(created).atZone(ZoneId.of("UTC"));
                    if (when.isBefore(cutoff)) continue;
                }

                if (!p.matcher(text.toUpperCase(Locale.ROOT)).find()) continue;

                double s = sentiment.score(text); // -1..+1-ish
                if (s > 0.2) pos++; else if (s < -0.2) neg++;
            }

            // polite pause to avoid rate limits
            Thread.sleep(800);
        }

        return new Social(pos, neg, 0, 0); // map Reddit into redditPos/Neg; twitter fields filled by Stocktwits
    }

    private void ensureToken() throws Exception {
        if (bearerToken != null && Instant.now().isBefore(tokenExpires.minusSeconds(30))) return;

        String body = "grant_type=password"
                + "&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);

        HttpRequest req = HttpRequest.newBuilder(URI.create("https://www.reddit.com/api/v1/access_token"))
                .header("Authorization", "Basic " + base64(clientId + ":" + clientSecret))
                .header("User-Agent", userAgent)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new RuntimeException("Reddit OAuth failed: " + r.statusCode() + " body=" + r.body());
        }
        JsonNode node = M.readTree(r.body());
        bearerToken = node.path("access_token").asText(null);
        int expiresIn = node.path("expires_in").asInt(3600);
        tokenExpires = Instant.now().plusSeconds(expiresIn);
    }

    private static String base64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
