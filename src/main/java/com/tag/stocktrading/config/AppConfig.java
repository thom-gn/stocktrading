package com.tag.stocktrading.config;

import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

public record AppConfig(
    String newsApiKey,
    String alphaVantageKey,
    String finnhubKey,

    String jdbcUrl,
    String jdbcUser,
    String jdbcPassword,

    String slackWebhookUrl,

    List<String> tickers,
    LocalDate socialFrom,
    boolean runOnStart,
    String scheduleTime,
    ZoneId zone,
    int apiPauseMs,
    Path outputDir,

    // scoring weights
    double weightNews,
    double weightSocial,
    double weightTrend,
    double weightRsi,
    int socialMinVolume,

    // Universe & discovery
    List<String> universeExchanges,
    double universeMinPrice,
    double universeMinDollarVol,
    double universeMinMarketCap,
    int discoveryTopN,
    double discWNews,
    double discWSocial,
    double discWVolume,
    double discWMomentum,
    boolean discoveryEnabled,

    // Short-circuit (budget & gating)
    boolean shortcircuitEnabled,
    int shortcircuitMinNewsHeadlines,
    int shortcircuitMaxDeepDivePerRun,
    boolean shortcircuitAlwaysDeepDiveOwned,

    // Reddit
    String redditClientId,
    String redditClientSecret,
    String redditUsername,
    String redditPassword,
    String redditUserAgent,
    List<String> redditSubs,
    int redditLookbackDays,

    // Stocktwits
    int stocktwitsLookbackHours,
    int stocktwitsMaxMsg
) {
  public static AppConfig loadFromProperties() {
    Properties props = new Properties();
    try (InputStream in = AppConfig.class.getClassLoader().getResourceAsStream("application.properties")) {
      if (in == null) throw new IllegalStateException("application.properties not found in classpath");
      props.load(in);
    } catch (IOException e) { throw new RuntimeException("Failed to load application.properties", e); }

    String news = props.getProperty("newsapi.key");
    String av   = props.getProperty("alphavantage.key");
    String fin  = props.getProperty("finnhub.key");

    String jdbcUrl = props.getProperty("jdbc.url");
    String jdbcUser = props.getProperty("jdbc.user");
    String jdbcPass = props.getProperty("jdbc.password");

    String slackUrl = props.getProperty("slack.webhook.url");

    List<String> tickers = Arrays.stream(props.getProperty("tickers", "").split(","))
            .map(String::trim).filter(s -> !s.isEmpty()).toList();

    int lookbackDays = Integer.parseInt(props.getProperty("social.lookback.days", "14"));

    boolean runOnStart = Boolean.parseBoolean(props.getProperty("run.on.start", "true"));
    String schedule = props.getProperty("schedule.time", "07:30");
    ZoneId zone = ZoneId.of(props.getProperty("app.tz", "Europe/Amsterdam"));
    int pauseMs = Integer.parseInt(props.getProperty("api.pause.ms", "1000"));
    Path outDir = Paths.get(props.getProperty("output.dir", "/opt/app/data"));

    double wNews   = Double.parseDouble(props.getProperty("weight.news", "0.35"));
    double wSocial = Double.parseDouble(props.getProperty("weight.social", "0.15"));
    double wTrend  = Double.parseDouble(props.getProperty("weight.trend", "0.40"));
    double wRsi    = Double.parseDouble(props.getProperty("weight.rsi", "0.10"));
    int socialMin  = Integer.parseInt(props.getProperty("social.min.volume", "50"));

    List<String> exchs = Arrays.stream(props.getProperty("universe.exchanges", "US").split(","))
            .map(String::trim).filter(s -> !s.isEmpty()).toList();
    double minPrice   = Double.parseDouble(props.getProperty("universe.min.price", "3"));
    double minDollarV = Double.parseDouble(props.getProperty("universe.min.dollar_vol", "20000000"));
    double minMCap    = Double.parseDouble(props.getProperty("universe.min.market_cap", "2000000000"));

    int topN = Integer.parseInt(props.getProperty("discovery.topN", "50"));
    double dNews = Double.parseDouble(props.getProperty("discovery.weight.news", "0.35"));
    double dSoc  = Double.parseDouble(props.getProperty("discovery.weight.social", "0.20"));
    double dVol  = Double.parseDouble(props.getProperty("discovery.weight.volume", "0.30"));
    double dMom  = Double.parseDouble(props.getProperty("discovery.weight.momentum", "0.15"));
    boolean discoveryEnabled = Boolean.parseBoolean(props.getProperty("discovery.enabled", "true"));

    boolean scEnabled = Boolean.parseBoolean(props.getProperty("shortcircuit.enabled", "true"));
    int scMinHeadlines = Integer.parseInt(props.getProperty("shortcircuit.min_news_headlines", "1"));
    int scMaxDeep = Integer.parseInt(props.getProperty("shortcircuit.max_deep_dive_per_run", "25"));
    boolean scOwnedAlways = Boolean.parseBoolean(props.getProperty("shortcircuit.always_deep_dive_owned", "true"));

    // Reddit
    String rId     = props.getProperty("reddit.client.id", "");
    String rSecret = props.getProperty("reddit.client.secret", "");
    String rUser   = props.getProperty("reddit.username", "");
    String rPass   = props.getProperty("reddit.password", "");
    String rUA     = props.getProperty("reddit.useragent", "stock-app/1.0 by you");
    List<String> rSubs = Arrays.stream(props.getProperty("reddit.subs", "stocks,investing,wallstreetbets").split(","))
            .map(String::trim).filter(s -> !s.isEmpty()).toList();
    int rLookback = Integer.parseInt(props.getProperty("reddit.lookback.days", "2"));

    // Stocktwits
    int stHours = Integer.parseInt(props.getProperty("stocktwits.lookback.hours", "24"));
    int stMax   = Integer.parseInt(props.getProperty("stocktwits.max.messages", "400"));

    return new AppConfig(
      news, av, fin,
      jdbcUrl, jdbcUser, jdbcPass,
      slackUrl,
      tickers,
      LocalDate.now().minusDays(lookbackDays),
      runOnStart,
      schedule,
      zone,
      pauseMs,
      outDir,
      wNews, wSocial, wTrend, wRsi,
      socialMin,
      exchs, minPrice, minDollarV, minMCap,
      topN, dNews, dSoc, dVol, dMom,
      discoveryEnabled,
      scEnabled, scMinHeadlines, scMaxDeep, scOwnedAlways,
      rId, rSecret, rUser, rPass, rUA, rSubs, rLookback,
      stHours, stMax
    );
  }
}
