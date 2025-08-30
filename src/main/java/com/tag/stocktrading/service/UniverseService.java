package com.tag.stocktrading.service;

import com.fasterxml.jackson.databind.*;

import java.net.URI;
import java.net.http.*;
import java.time.LocalDate;
import java.util.*;

/**
 * Builds a daily investable universe using Finnhub symbol list + quick filters.
 * Filters: exchange(s), price, $volume, market cap — all configurable via AppConfig.
 */
public class UniverseService {
  private final String finnhubKey;
  private final HttpClient http = HttpClient.newHttpClient();
  private static final ObjectMapper M = new ObjectMapper();

  private final Set<String> exchanges; // e.g., [US] or [NYSE,NASDAQ]
  private final double minPrice;
  private final double minDollarVol;
  private final double minMarketCap;

  public UniverseService(String finnhubKey, Collection<String> exchanges,
                         double minPrice, double minDollarVol, double minMarketCap) {
    this.finnhubKey = finnhubKey;
    this.exchanges = new HashSet<>(exchanges);
    this.minPrice = minPrice;
    this.minDollarVol = minDollarVol;
    this.minMarketCap = minMarketCap;
  }

  /** Returns tickers like [AAPL, TSLA, ...] */
  public List<String> buildUniverse() throws Exception {
    List<String> out = new ArrayList<>();
    for (String ex : exchanges) {
      String url = "https://finnhub.io/api/v1/stock/symbol?exchange=" + ex + "&token=" + finnhubKey;
      HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() != 200) continue;
      JsonNode arr = M.readTree(r.body());
      if (arr == null || !arr.isArray()) continue;
      for (JsonNode n : arr) {
        String symbol = n.path("symbol").asText("");
        String type   = n.path("type").asText("");
        if (symbol.isEmpty()) continue;
        if (type.equalsIgnoreCase("ETF") || type.equalsIgnoreCase("FUND")) continue; // skip ETFs/funds
        if (!isLiquidLarge(symbol)) continue;
        out.add(symbol);
      }
    }
    // de-dupe
    return out.stream().distinct().sorted().toList();
  }

  private boolean isLiquidLarge(String symbol) {
    try {
      // Profile for market cap
      String profUrl = "https://finnhub.io/api/v1/stock/profile2?symbol=" + symbol + "&token=" + finnhubKey;
      HttpResponse<String> p = http.send(HttpRequest.newBuilder(URI.create(profUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
      JsonNode prof = M.readTree(p.body());
      double mcap = prof.path("marketCapitalization").asDouble(0);
      if (mcap < minMarketCap) return false;

      // Quote for price + intraday volume
      String qUrl = "https://finnhub.io/api/v1/quote?symbol=" + symbol + "&token=" + finnhubKey;
      HttpResponse<String> q = http.send(HttpRequest.newBuilder(URI.create(qUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
      JsonNode quote = M.readTree(q.body());
      double price = quote.path("c").asDouble(0);
      double vol   = quote.path("v").asDouble(0);
      if (price < minPrice) return false;
      if (price * vol < minDollarVol) return false;
      return true;
    } catch (Exception e) {
      return false;
    }
  }
}