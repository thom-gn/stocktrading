package com.tag.stocktrading.service;

import com.tag.stocktrading.model.*;
import com.fasterxml.jackson.databind.*;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

public class PriceService {
	private final String key;
	private final HttpClient http = HttpClient.newHttpClient();
	private static final ObjectMapper MAPPER = new ObjectMapper();

	public PriceService(String key) {
		this.key = key;
	}

	public CompanyProfile fetchCompanyProfile(String ticker) throws Exception {
		String url = "https://www.alphavantage.co/query?function=OVERVIEW&symbol="
				+ URLEncoder.encode(ticker, StandardCharsets.UTF_8) + "&apikey=" + key;
		var resp = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
				HttpResponse.BodyHandlers.ofString());
		var n = MAPPER.readTree(resp.body());
		var p = new CompanyProfile();
		p.ticker = ticker;
		p.country = n.path("Country").asText("");
		p.sector = n.path("Sector").asText("");
		return p;
	}

	public List<Bar> fetchDailyCloses(String ticker, int maxDays) throws Exception {
	    final int MIN_NEEDED = Math.max(220, maxDays);   // enough for SMA200/RSI14
	    final int MAX_ATTEMPTS = 3;
	    final long RATE_LIMIT_SLEEP_MS = 60_000L;
	    final long BACKOFF_MS = 1_500L;

	    // First try PREMIUM (adjusted). If blocked, we will fallback to FREE (daily).
	    String[] functions = new String[] { "TIME_SERIES_DAILY_ADJUSTED", "TIME_SERIES_DAILY" };

	    for (String fn : functions) {
	        String url = "https://www.alphavantage.co/query?function=" + fn
	                + "&symbol=" + URLEncoder.encode(ticker, StandardCharsets.UTF_8)
	                + "&outputsize=full"
	                + "&apikey=" + key;

	        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
	            HttpResponse<String> resp = http.send(
	                HttpRequest.newBuilder(URI.create(url)).GET().build(),
	                HttpResponse.BodyHandlers.ofString());

	            if (resp.statusCode() != 200) {
	                if (attempt == MAX_ATTEMPTS) break; // try next function
	                Thread.sleep(BACKOFF_MS * attempt);
	                continue;
	            }

	            JsonNode root = MAPPER.readTree(resp.body());

	            // Premium / rate limit / info messages
	            if (root.has("Note") || root.has("Information") || root.has("Error Message")) {
	                String msg = root.has("Note") ? root.get("Note").asText()
	                              : root.has("Information") ? root.get("Information").asText()
	                              : root.get("Error Message").asText();

	                // If it's telling us "premium endpoint", break to fallback to FREE function
	                boolean premiumGate = msg.toLowerCase().contains("premium endpoint");
	                if (premiumGate) {
	                    // move to next function (non-adjusted)
	                    break;
	                }

	                // Otherwise likely rate-limit – wait and retry
	                if (attempt == MAX_ATTEMPTS) break; // try next function
	                Thread.sleep(RATE_LIMIT_SLEEP_MS);
	                continue;
	            }

	            // Parse series
	            JsonNode ts = root.get("Time Series (Daily)");
	            if (ts == null || !ts.isObject()) {
	                if (attempt == MAX_ATTEMPTS) break; // try next function
	                Thread.sleep(BACKOFF_MS * attempt);
	                continue;
	            }

	            List<Bar> bars = new ArrayList<>();
	            Iterator<String> it = ts.fieldNames();
	            boolean adjusted = "TIME_SERIES_DAILY_ADJUSTED".equals(fn);
	            while (it.hasNext()) {
	                String date = it.next();
	                JsonNode d = ts.get(date);
	                double close = adjusted
	                        ? d.path("5. adjusted close").asDouble(d.path("4. close").asDouble())
	                        : d.path("4. close").asDouble();
	                bars.add(new Bar(LocalDate.parse(date), close));
	            }
	            bars.sort(Comparator.comparing(b -> b.date));
	            if (bars.size() > MIN_NEEDED) {
	                bars = bars.subList(bars.size() - MIN_NEEDED, bars.size());
	            }
	            return bars;
	        }
	        // next loop iteration: fallback to TIME_SERIES_DAILY
	    }

	    throw new RuntimeException("Alpha Vantage: unable to fetch daily prices for " + ticker
	            + " (premium gate or rate limits).");
	}



	public double sma(java.util.List<Bar> bars, int period) {
		if (bars.size() < period)
			return Double.NaN;
		double sum = 0;
		for (int i = bars.size() - period; i < bars.size(); i++)
			sum += bars.get(i).close;
		return sum / period;
	}

	public double rsi(java.util.List<Bar> bars, int period) {
		if (bars.size() <= period)
			return Double.NaN;
		double g = 0, l = 0;
		for (int i = bars.size() - period; i < bars.size(); i++) {
			double ch = bars.get(i).close - bars.get(i - 1).close;
			if (ch >= 0)
				g += ch;
			else
				l -= ch;
		}
		g /= period;
		l /= period;
		double rs = (l == 0) ? 100 : g / l;
		return 100 - (100 / (1 + rs));
	}

	public Signal combineSignal(double sentiment, double close, double sma50, double sma200, double rsi14) {
		double trend = (close > sma50 && sma50 > sma200) ? 1.0 : (close > sma200 ? 0.6 : 0.2);
		double rsi = rsi14 < 30 ? 1.0 : rsi14 > 70 ? 0.0 : 0.5;
		double sent = (sentiment + 1.0) / 2.0;
		double score = 0.45 * sent + 0.40 * trend + 0.15 * rsi;
		if (score >= 0.67)
			return Signal.BUY;
		if (score <= 0.33)
			return Signal.SELL;
		return Signal.HOLD;
	}
}