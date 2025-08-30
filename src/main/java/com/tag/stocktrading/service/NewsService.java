package com.tag.stocktrading.service;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.tag.stocktrading.model.Article;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

public class NewsService {
  private final String apiKey;
  private final HttpClient http = HttpClient.newBuilder()
      .followRedirects(HttpClient.Redirect.NORMAL)
      .cookieHandler(new java.net.CookieManager(null, java.net.CookiePolicy.ACCEPT_NONE))
      .build();
  private static final ObjectMapper MAPPER = new ObjectMapper();

  public NewsService(String apiKey) { this.apiKey = apiKey; }

  /** Counts recent headlines for a ticker without scraping article bodies. */
  public int countHeadlines(String ticker, int daysBack) throws Exception {
    Instant from = Instant.now().minus(Duration.ofDays(daysBack));
    String url = "https://newsapi.org/v2/everything?q=" + URLEncoder.encode(ticker, StandardCharsets.UTF_8)
        + "&language=en&sortBy=publishedAt&pageSize=100&from=" + URLEncoder.encode(from.toString(), StandardCharsets.UTF_8)
        + "&apiKey=" + apiKey;

    HttpResponse<String> resp = http.send(
        HttpRequest.newBuilder(URI.create(url)).GET().build(),
        HttpResponse.BodyHandlers.ofString());

    if (resp.statusCode() != 200) return 0;

    JsonNode root = MAPPER.readTree(resp.body());
    JsonNode arr = root.get("articles");
    return (arr != null && arr.isArray()) ? arr.size() : 0;
  }

  /** Fetch recent articles (metadata first). Body can be fetched later via bestEffortArticleText. */
  public List<Article> fetchNewsArticles(String ticker, int pageSize, int daysBack) throws Exception {
    Instant from = Instant.now().minus(Duration.ofDays(daysBack));
    String url = "https://newsapi.org/v2/everything?q="
        + URLEncoder.encode(ticker, StandardCharsets.UTF_8)
        + "&language=en&sortBy=publishedAt&pageSize=" + Math.min(100, Math.max(1, pageSize))
        + "&from=" + URLEncoder.encode(from.toString(), StandardCharsets.UTF_8)
        + "&apiKey=" + apiKey;

    HttpResponse<String> resp = http.send(
        HttpRequest.newBuilder(URI.create(url)).GET().build(),
        HttpResponse.BodyHandlers.ofString());

    if (resp.statusCode() != 200) return List.of();

    JsonNode root = MAPPER.readTree(resp.body());
    ArrayNode arr = (ArrayNode) root.get("articles");
    if (arr == null) return List.of();

    List<Article> out = new ArrayList<>();
    for (JsonNode n : arr) {
      Article a = new Article();
      a.source = n.path("source").path("name").asText("");
      a.title  = n.path("title").asText("");
      a.url    = n.path("url").asText("");
      String publishedAt = n.path("publishedAt").asText(null);
      a.publishedAt = (publishedAt != null) ? Instant.parse(publishedAt) : null;
      out.add(a);
    }
    return out;
  }

  /** Try to fetch the article body; fall back to title if blocked. */
  public String bestEffortArticleText(Article a) {
    try {
      if (a == null || a.url == null || a.url.isBlank()) return a.title != null ? a.title : "";
      HttpResponse<String> resp = http.send(
          HttpRequest.newBuilder(URI.create(a.url)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() != 200) return (a.title != null ? a.title : "");
      String html = resp.body();
      String text = html.replaceAll("(?s)<script.*?</script>", " ")
                        .replaceAll("(?s)<style.*?</style>", " ")
                        .replaceAll("<[^>]+>", " ")
                        .replaceAll("\\s+", " ")
                        .trim();
      if (text.length() < 200) return (a.title != null ? a.title : "");
      if (text.length() > 8000) text = text.substring(0, 8000);
      return text;
    } catch (Exception e) {
      return (a != null && a.title != null) ? a.title : "";
    }
  }
}
