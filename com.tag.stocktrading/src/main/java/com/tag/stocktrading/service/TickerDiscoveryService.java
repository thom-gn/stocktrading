package com.tag.stocktrading.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tag.stocktrading.config.AppConfig;
import com.tag.stocktrading.features.FeatureExtractor;
import com.tag.stocktrading.features.Features;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.*;

/**
 * TickerDiscoveryService
 *
 * Universe build rules (cheap pre-filter):
 *  - Exchange(s): cfg.universeExchanges() (e.g., ["US"])
 *  - Type       : "Common Stock" only (skip ETFs, funds, warrants, prefs)
 *  - MIC gate   : keep primary US venues (XNYS, XNAS, ARCA, BATS, IEXG)
 *  - Market cap : >= universeMinMarketCap (USD). Finnhub profile2 returns marketCap in *millions* USD → multiply by 1e6.
 *  - Liquidity  : price >= universeMinPrice AND (price * intradayVolume) >= universeMinDollarVol.
 *
 * After universe is built, each symbol is scored with FeatureExtractor (newsPulse, socialPulse, momentum, volSurge),
 * then ranked and top-N returned.
 */
public class TickerDiscoveryService {

    private final AppConfig cfg;
    private final FeatureExtractor fx;

    private final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper M = new ObjectMapper();

    // Keep primary US trading venues
    private static final Set<String> ALLOWED_MICS = Set.of("XNYS", "XNAS", "ARCX", "BATS", "IEXG");

    public TickerDiscoveryService(AppConfig cfg, FeatureExtractor fx) {
        this.cfg = cfg;
        this.fx  = fx;
    }

    /** Build the investable universe from Finnhub symbol list + quick filters. */
    private List<String> buildUniverse() throws Exception {
        Set<String> symbols = new HashSet<>();

        for (String ex : cfg.universeExchanges()) {
            String url = "https://finnhub.io/api/v1/stock/symbol?exchange=" + ex + "&token=" + cfg.finnhubKey();
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                System.out.println("Universe: failed listing symbols for exchange " + ex + " (HTTP " + resp.statusCode() + ")");
                continue;
            }
            JsonNode arr = M.readTree(resp.body());
            if (arr == null || !arr.isArray()) continue;

            int total = arr.size();
            int i = 0;
            for (JsonNode n : arr) {
                i++;
                String symbol = n.path("symbol").asText("");
                String type   = n.path("type").asText("");
                String mic    = n.path("mic").asText("");

                // progress line (may not overwrite in some IDEs; still helpful)
                System.out.printf("Universe filter progress: %d/%d (symbol=%s)%n", i, total, symbol);

                if (symbol.isEmpty()) { continue; }
                if (!"Common Stock".equalsIgnoreCase(type)) {
                    System.out.printf("   REJ %s : type=%s%n", symbol, type);
                    continue;
                }
                if (!ALLOWED_MICS.contains(mic)) {
                    System.out.printf("   REJ %s : mic=%s not allowed%n", symbol, mic);
                    continue;
                }

                if (passesLiquidityAndSize(symbol)) {
                    System.out.printf("   KEEP %s%n", symbol);
                    symbols.add(symbol);
                }
                // small throttle to be nice to the API
                Thread.sleep(Math.max(0, cfg.apiPauseMs() / 5));
            }
        }

        List<String> out = new ArrayList<>(symbols);
        Collections.sort(out);
        return out;
    }

    /** Check market cap (USD), price >= min, and price*volume >= min dollar volume. */
    private boolean passesLiquidityAndSize(String symbol) {
        try {
            // --- Market cap (profile2) ---
            String profUrl = "https://finnhub.io/api/v1/stock/profile2?symbol=" + symbol + "&token=" + cfg.finnhubKey();
            HttpResponse<String> p = http.send(HttpRequest.newBuilder(URI.create(profUrl)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (p.statusCode() != 200) {
                System.out.printf("   REJ %s : profile HTTP %d%n", symbol, p.statusCode());
                return false;
            }
            JsonNode prof = M.readTree(p.body());
            double mcapMillions = prof.path("marketCapitalization").asDouble(0); // millions USD
            double mcapUSD = mcapMillions * 1_000_000d;
            if (mcapUSD < cfg.universeMinMarketCap()) {
                System.out.printf("   REJ %s : mcap %.0f < %.0f%n", symbol, mcapUSD, cfg.universeMinMarketCap());
                return false;
            }

            // --- Price & intraday volume (quote) ---
            String qUrl = "https://finnhub.io/api/v1/quote?symbol=" + symbol + "&token=" + cfg.finnhubKey();
            HttpResponse<String> q = http.send(HttpRequest.newBuilder(URI.create(qUrl)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (q.statusCode() != 200) {
                System.out.printf("   REJ %s : quote HTTP %d%n", symbol, q.statusCode());
                return false;
            }
            JsonNode quote = M.readTree(q.body());
            double price = quote.path("c").asDouble(0);
            double vol   = quote.path("v").asDouble(0);

            if (price <= 0) {
                System.out.printf("   REJ %s : price<=0%n", symbol);
                return false;
            }
            if (price < cfg.universeMinPrice()) {
                System.out.printf("   REJ %s : price %.3f < %.3f%n", symbol, price, cfg.universeMinPrice());
                return false;
            }

            double dollarVol = price * vol;
            if (dollarVol < cfg.universeMinDollarVol()) {
                System.out.printf("   REJ %s : $vol %.1f < %.1f (price=%.4f, vol=%.0f)%n",
                        symbol, dollarVol, cfg.universeMinDollarVol(), price, vol);
                return false;
            }

            return true;
        } catch (Exception e) {
            System.out.printf("   REJ %s : exception %s%n", symbol, e.toString());
            return false;
        }
    }

    /** Score universe and return top-N tickers. */
    public List<String> discoverTopN(int topN) throws Exception {
        List<String> universe = buildUniverse();
        System.out.println("Discovery: universe size = " + universe.size());
        if (universe.isEmpty()) return List.of();

        record Row(String t, double news, double social, double mom, double vol, double score) {}
        List<Row> rows = new ArrayList<>(universe.size());

        for (String t : universe) {
            try {
                Features f = fx.extract(t, FeatureExtractor.Options.discoveryCheap(true));
                double score = cfg.discWNews()     * f.newsPulse()
                             + cfg.discWSocial()   * f.socialPulse()
                             + cfg.discWVolume()   * f.volSurge()
                             + cfg.discWMomentum() * f.momentum();

                rows.add(new Row(t, f.newsPulse(), f.socialPulse(), f.momentum(), f.volSurge(), score));

                System.out.printf(
                        "Discovery score [%s]: newsPulse=%.3f, socialPulse=%.3f, momentum=%.3f, volSurge=%.3f -> total=%.3f%n",
                        t, f.newsPulse(), f.socialPulse(), f.momentum(), f.volSurge(), score
                );

                Thread.sleep(Math.max(0, cfg.apiPauseMs() / 3));
            } catch (Exception e) {
                System.out.println("Discovery: skipping " + t + " due to " + e);
            }
        }

        rows.sort(Comparator.comparingDouble(r -> -r.score));
        int n = Math.min(topN, rows.size());

        System.out.println("Discovery: Top " + n + " candidates (weights: news=" + cfg.discWNews()
                + ", social=" + cfg.discWSocial() + ", volume=" + cfg.discWVolume()
                + ", momentum=" + cfg.discWMomentum() + ")");
        System.out.printf("%-6s | %-8s | %-11s | %-8s | %-9s | %-8s%n",
                "Rank", "Ticker", "NewsPulse", "Social", "Momentum", "Score");
        System.out.println("---------------------------------------------------------------");
        for (int i = 0; i < n; i++) {
            Row r = rows.get(i);
            System.out.printf("%-6d | %-8s | %-11.3f | %-8.3f | %-9.3f | %-8.3f%n",
                    i + 1, r.t, r.news, r.social, r.mom, r.score);
        }

        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(rows.get(i).t);
        return out;
    }
}
