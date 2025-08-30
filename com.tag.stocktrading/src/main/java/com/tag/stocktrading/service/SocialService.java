package com.tag.stocktrading.service;

import com.tag.stocktrading.model.Social;
import com.fasterxml.jackson.databind.*;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

public class SocialService {
	private final String token;
	private final HttpClient http = HttpClient.newHttpClient();
	private static final ObjectMapper MAPPER = new ObjectMapper();

	public SocialService(String token) {
		this.token = token;
	}

	public Social fetchSocial(String ticker, LocalDate from) throws Exception {
		String url = String.format("https://finnhub.io/api/v1/stock/social-sentiment?symbol=%s&from=%s&token=%s",
				URLEncoder.encode(ticker, StandardCharsets.UTF_8), from, token);
		HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
				HttpResponse.BodyHandlers.ofString());
		if (resp.statusCode() != 200)
			return new Social(0, 0, 0, 0);
		var root = MAPPER.readTree(resp.body());
		var reddit = root.get("reddit");
		var twitter = root.get("twitter");
		int rP = 0, rN = 0, tP = 0, tN = 0;
		if (reddit != null && reddit.isArray())
			for (var r : reddit) {
				rP += r.path("positiveMention").asInt(0);
				rN += r.path("negativeMention").asInt(0);
			}
		if (twitter != null && twitter.isArray())
			for (var t : twitter) {
				tP += t.path("positiveMention").asInt(0);
				tN += t.path("negativeMention").asInt(0);
			}
		return new Social(rP, rN, tP, tN);
	}
}