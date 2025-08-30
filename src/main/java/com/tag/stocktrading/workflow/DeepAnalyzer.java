package com.tag.stocktrading.workflow;

import com.tag.stocktrading.classify.ScopeClassifier;
import com.tag.stocktrading.config.AppConfig;
import com.tag.stocktrading.config.FeatureFlags;
import com.tag.stocktrading.io.CsvExporter;
import com.tag.stocktrading.io.DbService;
import com.tag.stocktrading.model.*;
import com.tag.stocktrading.nlp.SentimentService;
import com.tag.stocktrading.service.NewsService;
import com.tag.stocktrading.service.PriceService;
import com.tag.stocktrading.service.SlackNotifier;
import com.tag.stocktrading.service.SocialAggregatorService;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

public class DeepAnalyzer implements Analyzer {

    private final NewsService news;
    private final PriceService prices;
    private final SocialAggregatorService socialAgg;
    private final ScopeClassifier classifier;
    private final SentimentService sentiment;
    private final SlackNotifier slack;

    public DeepAnalyzer(NewsService news,
                        PriceService prices,
                        SocialAggregatorService socialAgg,
                        ScopeClassifier classifier,
                        SentimentService sentiment,
                        SlackNotifier slack) {
        this.news = news;
        this.prices = prices;
        this.socialAgg = socialAgg;
        this.classifier = classifier;
        this.sentiment = sentiment;
        this.slack = slack;
    }

    @Override
    public void analyze(TickerTask task, AppConfig cfg, FeatureFlags ff,
                        CsvExporter csv, Connection db) throws Exception {
        final String ticker = task.ticker;
        System.out.println("----- " + ticker + " [deep] -----");

        CompanyProfile profile = prices.fetchCompanyProfile(ticker);

        // 1) News (titles + bodies), scoped sentiment
        List<Article> articles = new ArrayList<>();
        if (ff.enableNews()) {
            articles = news.fetchNewsArticles(ticker, 25, 4);
            System.out.println("[" + ticker + "] fetched " + articles.size() + " news articles for scoring");
            for (Article a : articles) {
                a.body = news.bestEffortArticleText(a);
                a.sentiment = sentiment.score(a.bodyOrFallback());
                a.scope = classifier.classify(a, profile);
                a.weightedScore = classifier.weightedSentiment(a);
            }
        }
        double newsSent = ff.enableNews() ? classifier.averageScoped(articles) : 0.0;

        // 2) Social (aggregated)
        Social soc = new Social(0,0,0,0);
        if (ff.enableSocial()) {
            soc = socialAgg.fetchSocial(ticker, cfg.socialFrom());
        }
        int socialVolume = soc.redditPos + soc.redditNeg + soc.twitterPos + soc.twitterNeg;
        double socialIndex = 0.0;
        if (socialVolume > 0) {
            socialIndex = ((soc.redditPos + soc.twitterPos) - (soc.redditNeg + soc.twitterNeg)) / (double) socialVolume;
        }
        if (socialVolume < cfg.socialMinVolume()) socialIndex = 0.0;

        // 3) Technicals (full)
        double close=0,sma50=0,sma200=0,rsi14=0;
        if (ff.enableTa()) {
            List<Bar> bars = prices.fetchDailyCloses(ticker, 260);
            if (bars.size() >= 200) {
                close  = bars.get(bars.size()-1).close;
                sma50  = prices.sma(bars, 50);
                sma200 = prices.sma(bars, 200);
                rsi14  = prices.rsi(bars, 14);
            } else {
                System.out.println("[" + ticker + "] Not enough price data for SMA200 (have " + bars.size() + ")");
            }
        }

        // 4) Score + Signal
        double finalScore = Scoring.score(
                newsSent, socialIndex, close, sma50, sma200, rsi14,
                cfg.weightNews(), cfg.weightSocial(), cfg.weightTrend(), cfg.weightRsi());
        Signal signal = Scoring.toSignal(finalScore);

        // Save into task
        task.newsSent = newsSent;
        task.socialIndex = socialIndex;
        task.socialVolume = socialVolume;
        task.close = close; task.sma50 = sma50; task.sma200 = sma200; task.rsi14 = rsi14;
        task.finalScore = finalScore; task.signal = signal;

        // Persist
        if (ff.enableDb() && db != null) {
            if (ff.enableSocial()) DbService.upsertSocial(db, ticker, cfg.socialFrom(), soc);
            if (ff.enableNews())   for (Article a : articles) DbService.insertArticle(db, ticker, a);
            DbService.insertSignal(db, ticker, newsSent, close, sma50, sma200, rsi14,
                    socialIndex, socialVolume, finalScore, signal);
        }

        // CSV rows per article
        if (csv != null && ff.enableNews()) {
            for (Article a : articles) {
                csv.row(ticker,
                        a.publishedAt != null ? a.publishedAt.toString() : "",
                        a.scope != null ? a.scope.name() : "",
                        CsvExporter.fmt(a.sentiment),
                        CsvExporter.fmt(a.weightedScore),
                        CsvExporter.safe(a.source),
                        CsvExporter.safe(CsvExporter.trim(a.title, 200)),
                        CsvExporter.safe(a.url),
                        Integer.toString(soc.redditPos), Integer.toString(soc.redditNeg),
                        Integer.toString(soc.twitterPos), Integer.toString(soc.twitterNeg),
                        CsvExporter.fmt(socialIndex), Integer.toString(socialVolume),
                        CsvExporter.fmt(finalScore), signal.name());
            }
        }

        // Slack alert on BUY
        if (ff.enableSlack() && signal == Signal.BUY) {
            slack.sendBuyAlert(ticker, newsSent, close, sma50, sma200, rsi14, articles);
        }

        System.out.printf("[" + ticker + "][deep] Signal=%s | News %.3f | Social %.3f (vol %d) | Close %.2f | SMA50 %.2f | SMA200 %.2f | RSI14 %.1f | Score %.3f%n",
                signal, newsSent, socialIndex, socialVolume, close, sma50, sma200, rsi14, finalScore);
    }
}
