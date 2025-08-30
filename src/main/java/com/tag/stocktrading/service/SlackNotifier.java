package com.tag.stocktrading.service;

import com.tag.stocktrading.model.Article;
import com.tag.stocktrading.model.Signal;

import java.net.URI;
import java.net.http.*;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

public class SlackNotifier {
	private final String webhook;
	private final HttpClient http = HttpClient.newHttpClient();

	public SlackNotifier(String webhook) {
		this.webhook = webhook;
	}

	public void sendBuyAlert(String ticker, double sent, double close, double sma50, double sma200, double rsi14,
			List<Article> arts) {
		if (webhook == null || webhook.isBlank())
			return;
		try {
			String top = arts.stream().sorted(Comparator.comparingDouble((Article x) -> x.weightedScore).reversed())
					.limit(3).map(a -> String.format("• [%s] (%.2f) %s – %s", a.scope, a.weightedScore,
							trim(a.title, 120), a.url))
					.collect(Collectors.joining("\\n"));
			String text = String.format(
					":rocket: *BUY* %s\\nSent: %.2f | Close: %.2f | SMA50: %.2f | SMA200: %.2f | RSI14: %.1f\\nTop news:\\n%s",
					ticker, sent, close, sma50, sma200, rsi14, top);
			String payload = "{\"text\":\"" + text.replace("\"", "\\\"") + "\"}";
			HttpRequest req = HttpRequest.newBuilder(URI.create(webhook)).header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(payload)).build();
			http.send(req, HttpResponse.BodyHandlers.discarding());
		} catch (Exception ignored) {
		}
	}

	private static String trim(String s, int max) {
		return (s != null && s.length() > max) ? s.substring(0, max - 1) + "…" : s;
	}
}
