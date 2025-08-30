package com.tag.stocktrading;

import com.tag.stocktrading.classify.ScopeClassifier;
import com.tag.stocktrading.config.AppConfig;
import com.tag.stocktrading.config.FeatureFlags;
import com.tag.stocktrading.features.FeatureExtractor;
import com.tag.stocktrading.nlp.SentimentService;
import com.tag.stocktrading.service.*;
import com.tag.stocktrading.workflow.*;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.*;

public class App {

    public static void main(String[] args) throws Exception {
        AppConfig cfg = AppConfig.loadFromProperties();
        FeatureFlags ff = FeatureFlags.fromEnv();

        // Core services
        SentimentService sentiment = new SentimentService();
        ScopeClassifier classifier  = new ScopeClassifier();
        NewsService news           = new NewsService(cfg.newsApiKey());
        PriceService prices        = new PriceService(cfg.alphaVantageKey());

        // Social aggregator (Reddit + Stocktwits)
        RedditService reddit = new RedditService(
                cfg.redditClientId(), cfg.redditClientSecret(),
                cfg.redditUsername(), cfg.redditPassword(),
                cfg.redditUserAgent(), cfg.redditSubs(), cfg.redditLookbackDays(),
                sentiment
        );
        StocktwitsService stocktwits = new StocktwitsService(
                sentiment, cfg.stocktwitsLookbackHours(), cfg.stocktwitsMaxMsg()
        );
        SocialAggregatorService socialAgg = new SocialAggregatorService(reddit, stocktwits);
        SlackNotifier slack = new SlackNotifier(cfg.slackWebhookUrl());

        // Shared feature extractor (discovery + lite share this)
        FeatureExtractor fx = new FeatureExtractor(cfg, news, socialAgg, prices);

        // Orchestrator (Discover → Plan → Analyze → Persist/Report)
        Orchestrator orch = new Orchestrator(cfg, ff, news, prices, socialAgg, slack, fx)
                .setAnalyzers(
                        new DeepAnalyzer(news, prices, socialAgg, classifier, sentiment, slack),
                        new LiteAnalyzer(fx, fx.headlineCache())
                );

        if (cfg.runOnStart()) {
            orch.runOnce();
        }

        scheduleDaily(cfg.zone(), cfg.scheduleTime(), orch::runOnce);
        Thread.currentThread().join();
    }

    private static void scheduleDaily(ZoneId zone, String hhmm, Runnable task) {
        String[] parts = hhmm.split(":");
        int H = Integer.parseInt(parts[0]), M = Integer.parseInt(parts[1]);
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
        long initialDelayMs = millisUntilNext(zone, H, M);
        long oneDayMs = TimeUnit.DAYS.toMillis(1);

        exec.scheduleAtFixedRate(() -> {
            try { task.run(); } catch (Throwable t) { t.printStackTrace(); }
        }, initialDelayMs, oneDayMs, TimeUnit.MILLISECONDS);

        System.out.printf("Scheduler active: daily %02d:%02d (%s), starts in %d min%n",
                H, M, zone, initialDelayMs/60000);
    }

    private static long millisUntilNext(ZoneId zone, int hour, int minute) {
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime next = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0);
        if (!next.isAfter(now)) next = next.plusDays(1);
        return java.time.Duration.between(now, next).toMillis();
    }
}
