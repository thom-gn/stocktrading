package com.tag.stocktrading;

import com.fasterxml.jackson.databind.*;
import edu.stanford.nlp.pipeline.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.select.Elements;

import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.sql.Date;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/**
 * TradingSignalApp
 * End-to-end pipeline with feature flags, scheduler, CSV export, PostgreSQL storage, Slack alerts,
 * Stanford CoreNLP sentiment, scope classification (global/national/regional/sector),
 * NewsAPI (news), Alpha Vantage (prices & overview), Finnhub (social sentiment).
 *
 * Env vars (example .env):
 * NEWSAPI_KEY=...
 * ALPHAVANTAGE_API_KEY=...
 * FINNHUB_API_KEY=...
 * JDBC_URL=jdbc:postgresql://db:5432/markets
 * JDBC_USER=postgres
 * JDBC_PASSWORD=secret
 * SLACK_WEBHOOK_URL=https://hooks.slack.com/services/XXX/YYY/ZZZ
 * TICKERS=AAPL,TSLA
 * SOCIAL_LOOKBACK_DAYS=14
 * RUN_ON_START=true
 * SCHEDULE_TIME=07:30
 * APP_TZ=Europe/Amsterdam
 * API_PAUSE_MS=1000
 * OUTPUT_DIR=/opt/app/data
 *
 * Feature flags (booleans):
 * ENABLE_NEWS=true
 * ENABLE_SOCIAL=true
 * ENABLE_TA=true
 * ENABLE_DB=true
 * ENABLE_CSV=true
 * ENABLE_SLACK=true
 */
public class TradingSignalApp {

    // ===== ENV KEYS =====
    private static final String NEWSAPI_KEY = System.getenv("NEWSAPI_KEY");
    private static final String ALPHAVANTAGE_KEY = System.getenv("ALPHAVANTAGE_API_KEY");
    private static final String FINNHUB_KEY = System.getenv("FINNHUB_API_KEY");

    private static final String JDBC_URL = System.getenv("JDBC_URL");
    private static final String JDBC_USER = System.getenv("JDBC_USER");
    private static final String JDBC_PASSWORD = System.getenv("JDBC_PASSWORD");

    private static final String SLACK_WEBHOOK_URL = System.getenv("SLACK_WEBHOOK_URL");

    // ===== Infra =====
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final StanfordCoreNLP PIPELINE = buildPipeline();

    // ===== Config / Lexicons =====
    enum Scope { GLOBAL, NATIONAL, REGIONAL, SECTOR, UNKNOWN }
    enum Signal { BUY, HOLD, SELL }

    private static final Map<String, List<String>> COUNTRY_ALIASES = buildCountryAliases();
    private static final Map<String, List<String>> SECTOR_KEYWORDS = buildSectorKeywords();

    public static void main(String[] args) throws Exception {
        // Basic env checks (only when corresponding features enabled)
        if (isEnabled("ENABLE_NEWS", true)) require(NEWSAPI_KEY, "NEWSAPI_KEY");
        if (isEnabled("ENABLE_TA", true) || isEnabled("ENABLE_NEWS", true)) require(ALPHAVANTAGE_KEY, "ALPHAVANTAGE_API_KEY");
        if (isEnabled("ENABLE_SOCIAL", true)) require(FINNHUB_KEY, "FINNHUB_API_KEY");
        if (isEnabled("ENABLE_DB", true)) {
            require(JDBC_URL, "JDBC_URL");
            require(JDBC_USER, "JDBC_USER");
            require(JDBC_PASSWORD, "JDBC_PASSWORD");
        }
        if (isEnabled("ENABLE_SLACK", true)) require(SLACK_WEBHOOK_URL, "SLACK_WEBHOOK_URL");

        List<String> tickers = parseTickers(System.getenv().getOrDefault("TICKERS", "AAPL,TSLA"));
        LocalDate socialFrom = LocalDate.now().minusDays(
                Integer.parseInt(System.getenv().getOrDefault("SOCIAL_LOOKBACK_DAYS", "14")));

        boolean runOnStart = Boolean.parseBoolean(System.getenv().getOrDefault("RUN_ON_START", "true"));
        String schedTime = System.getenv().getOrDefault("SCHEDULE_TIME", "07:30"); // HH:mm in APP_TZ
        ZoneId zone = ZoneId.of(System.getenv().getOrDefault("APP_TZ", "Europe/Amsterdam"));

        if (runOnStart) {
            runOnce(tickers, socialFrom);
        }

        scheduleDaily(zone, schedTime, () -> runOnce(tickers, socialFrom));
        Thread.currentThread().join();
    }

    // ===== Scheduler =====
    private static void scheduleDaily(ZoneId zone, String hhmm, Runnable task) {
        String[] parts = hhmm.split(":");
        int H = Integer.parseInt(parts[0]);
        int M = Integer.parseInt(parts[1]);

        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
        Runnable wrapped = () -> { try { task.run(); } catch (Throwable t) { t.printStackTrace(); } };

        long initialDelayMs = millisUntilNext(zone, H, M);
        long oneDayMs = TimeUnit.DAYS.toMillis(1);
        exec.scheduleAtFixedRate(wrapped, initialDelayMs, oneDayMs, TimeUnit.MILLISECONDS);

        System.out.printf("Scheduler active: daily %02d:%02d (%s), starts in %d min%n",
                H, M, zone, initialDelayMs / 60000);
    }

    private static long millisUntilNext(ZoneId zone, int hour, int minute) {
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime next = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0);
        if (!next.isAfter(now)) next = next.plusDays(1);
        return Duration.between(now, next).toMillis();
    }

    // ===== Single run =====
    private static void runOnce(List<String> tickers, LocalDate socialFrom) {
        System.out.println("=== Run @ " + ZonedDateTime.now() + " ===");
        Path outDir = Paths.get(System.getenv().getOrDefault("OUTPUT_DIR", "/opt/app/data"));
        try { Files.createDirectories(outDir); } catch (IOException ignored) {}
        Path csvPath = outDir.resolve("news_scoped_export.csv");

        try (CSVWriter csv = isEnabled("ENABLE_CSV", true) ? new CSVWriter(csvPath.toString()) : null;
             Connection db = isEnabled("ENABLE_DB", true) ? DriverManager.getConnection(JDBC_URL, JDBC_USER, JDBC_PASSWORD) : null) {

            if (csv != null) {
                csv.header("ticker","publishedAt","scope","rawSentiment","weightedScore",
                           "source","title","url",
                           "redditPos","redditNeg","twitterPos","twitterNeg","finalSignal");
            }

            for (String ticker : tickers) {
                try {
                    processTicker(ticker, socialFrom, csv, db);
                    Thread.sleep(Integer.parseInt(System.getenv().getOrDefault("API_PAUSE_MS", "1000")));
                } catch (Exception ex) {
                    System.err.println("Error for ticker " + ticker + ": " + ex.getMessage());
                }
            }
            if (csv != null) System.out.println("CSV written: " + csvPath);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void processTicker(String ticker, LocalDate socialFrom, CSVWriter csv, Connection db) throws Exception {
        System.out.println("\n===== " + ticker + " =====");

        CompanyProfile profile = fetchCompanyProfile(ticker);

        // 1) News + sentiment + scope
        List<Article> articles = new ArrayList<>();
        if (isEnabled("ENABLE_NEWS", true)) {
            articles = fetchNewsArticles(ticker, 25, 4);
            for (Article a : articles) {
                a.body = bestEffortArticleText(a);
                a.sentiment = sentimentScore(a.bodyOrFallback());
                a.scope = classifyScope(a, profile);
                a.weightedScore = weightedSentiment(a, profile);
            }
        }

        // 2) Social sentiment
        Social social = new Social(0,0,0,0);
        if (isEnabled("ENABLE_SOCIAL", true)) {
            social = fetchFinnhubSocial(ticker, socialFrom);
        }

        // 3) Aggregated scoped sentiment
        double avgScopedSent = 0.0;
        if (isEnabled("ENABLE_NEWS", true)) {
            avgScopedSent = averageScoped(articles);
        }

        // 4) Technicals
        List<Bar> bars = new ArrayList<>();
        double close = 0, sma50 = 0, sma200 = 0, rsi14 = 0;
        if (isEnabled("ENABLE_TA", true)) {
            bars = fetchDailyCloses(ticker, 260);
            if (bars.size() >= 200) {
                close = bars.get(bars.size()-1).close;
                sma50 = sma(bars, 50);
                sma200 = sma(bars, 200);
                rsi14 = rsi(bars, 14);
            } else {
                System.out.println("Not enough price data for SMA200; skipping TA-dependent signal.");
            }
        }

        // 5) Combine into signal
        Signal signal = Signal.HOLD;
        if (isEnabled("ENABLE_TA", true) || isEnabled("ENABLE_NEWS", true)) {
            signal = combineSignal(avgScopedSent, close, sma50, sma200, rsi14);
        }

        // 6) Persist DB
        if (db != null) {
            if (isEnabled("ENABLE_SOCIAL", true)) upsertSocial(db, ticker, socialFrom, social);
            if (isEnabled("ENABLE_NEWS", true)) for (Article a : articles) insertArticle(db, ticker, a);
            insertSignal(db, ticker, avgScopedSent, close, sma50, sma200, rsi14, signal);
        }

        // 7) CSV
        if (csv != null && isEnabled("ENABLE_NEWS", true)) {
            for (Article a : articles) {
                csv.row(
                    ticker,
                    a.publishedAt != null ? a.publishedAt.toString() : "",
                    a.scope != null ? a.scope.name() : "",
                    fmt(a.sentiment),
                    fmt(a.weightedScore),
                    safe(a.source),
                    safe(trim(a.title, 200)),
                    safe(a.url),
                    Integer.toString(social.redditPos),
                    Integer.toString(social.redditNeg),
                    Integer.toString(social.twitterPos),
                    Integer.toString(social.twitterNeg),
                    signal.name()
                );
            }
        }

        // 8) Slack alert
        if (isEnabled("ENABLE_SLACK", true) && signal == Signal.BUY) {
            sendSlackAlert(ticker, avgScopedSent, close, sma50, sma200, rsi14, articles);
        }

        // 9) Console summary
        System.out.printf("Signal: %s | Sent %.2f | Close %.2f | SMA50 %.2f | SMA200 %.2f | RSI14 %.1f%n",
                signal, avgScopedSent, close, sma50, sma200, rsi14);
    }

    // ===== Helpers =====
    static boolean isEnabled(String key, boolean defaultVal) {
        String v = System.getenv(key);
        if (v == null) return defaultVal;
        return v.equalsIgnoreCase("true") || v.equalsIgnoreCase("1") || v.equalsIgnoreCase("yes");
    }
    static void require(String v, String name){ if (v == null || v.isBlank()) throw new IllegalStateException("Missing env var: " + name); }
    static List<String> parseTickers(String csv){ return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList(); }
    static String fmt(double d){ return String.format(Locale.US, "%.3f", d); }
    static String safe(String s){ return s==null? "": s; }
    static String trim(String s, int max){ return (s!=null && s.length()>max) ? s.substring(0,max-1)+"…" : s; }

    // ===== NLP pipeline =====
    private static StanfordCoreNLP buildPipeline() {
        Properties props = new Properties();
        props.setProperty("annotators", "tokenize,ssplit,parse,sentiment,ner");
        props.setProperty("tokenize.options", "ptb3Escaping=false");
        return new StanfordCoreNLP(props);
    }

    // ===== Models =====
    static class CompanyProfile { String ticker,country,sector; Set<String> regions = Set.of(); }
    static class Article {
        String title, description, content, url, source;
        String body; Instant publishedAt;
        double sentiment; Scope scope = Scope.UNKNOWN; double weightedScore;
        String bodyOrFallback(){ String fb = (title!=null?title:"") + " " + (description!=null?description:"") + " " + (content!=null?content:""); return (body!=null && !body.isBlank()) ? body : fb; }
    }
    static class Bar { LocalDate date; double close; Bar(LocalDate d,double c){ date=d; close=c; } }
    static class Social { int redditPos, redditNeg, twitterPos, twitterNeg; Social(int rP,int rN,int tP,int tN){ redditPos=rP; redditNeg=rN; twitterPos=tP; twitterNeg=tN; } }

    // ===== Profiles =====
    static CompanyProfile fetchCompanyProfile(String ticker) throws Exception {
        String url = "https://www.alphavantage.co/query?function=OVERVIEW&symbol=" + URLEncoder.encode(ticker, StandardCharsets.UTF_8) + "&apikey=" + ALPHAVANTAGE_KEY;
        HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
        JsonNode n = MAPPER.readTree(resp.body());
        CompanyProfile p = new CompanyProfile();
        p.ticker = ticker; p.country = n.path("Country").asText(""); p.sector  = n.path("Sector").asText("");
        return p;
    }

    // ===== News =====
    static List<Article> fetchNewsArticles(String ticker, int pageSize, int daysBack) throws Exception {
        LocalDateTime from = LocalDateTime.now(ZoneOffset.UTC).minusDays(daysBack);
        String q = URLEncoder.encode(ticker, StandardCharsets.UTF_8);
        String url = "https://newsapi.org/v2/everything?q=" + q +
                "&language=en&sortBy=publishedAt&pageSize=" + pageSize +
                "&from=" + URLEncoder.encode(from.toString(), StandardCharsets.UTF_8) +
                "&apiKey=" + NEWSAPI_KEY;
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder(URI.create(url)).header("User-Agent","Mozilla/5.0").GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        if (resp.statusCode() != 200) throw new RuntimeException("NewsAPI status " + resp.statusCode());
        JsonNode arr = MAPPER.readTree(resp.body()).get("articles");
        if (arr == null || !arr.isArray()) return List.of();
        List<Article> out = new ArrayList<>();
        for (JsonNode n : arr) {
            Article a = new Article();
            a.title = text(n, "title");
            a.description = text(n, "description");
            a.content = text(n, "content");
            a.url = text(n, "url");
            a.source = n.path("source").path("name").asText("");
            a.publishedAt = parseInstant(text(n, "publishedAt"));
            if (a.title != null && a.url != null) out.add(a);
        }
        return out;
    }

    static String bestEffortArticleText(Article a) {
        try {
            Document doc = Jsoup.connect(a.url).userAgent("Mozilla/5.0").timeout(8000).get();
            Elements article = doc.select("article");
            String text = article.isEmpty()
                    ? doc.select("p").stream().map(e -> e.text()).collect(Collectors.joining("\n"))
                    : article.select("p").stream().map(e -> e.text()).collect(Collectors.joining("\n"));
            text = text.replaceAll("\\s+", " ").trim();
            if (text.length() > 8000) text = text.substring(0, 8000);
            return text;
        } catch (Exception ex) { return null; }
    }

    // ===== Sentiment + Scope =====
    static double sentimentScore(String text) {
        if (text == null || text.isBlank()) return 0.0;
        CoreDocument doc = new CoreDocument(text);
        PIPELINE.annotate(doc);
        double sum=0, tokens=0;
        for (CoreSentence s: doc.sentences()){
            String lab = s.sentiment();
            double sc = lab.equalsIgnoreCase("Very negative") ? 0 :
                        lab.equalsIgnoreCase("Negative") ? 1 :
                        lab.equalsIgnoreCase("Neutral") ? 2 :
                        lab.equalsIgnoreCase("Positive") ? 3 :
                        lab.equalsIgnoreCase("Very positive") ? 4 : 2;
            int len = s.tokens().size(); sum += sc * len; tokens += len;
        }
        if (tokens==0) return 0.0; return ((sum/tokens) - 2.0) / 2.0; // 0..4 -> -1..+1
    }

    static Scope classifyScope(Article a, CompanyProfile p) {
        String text = a.bodyOrFallback().toLowerCase(Locale.ROOT);
        if (mentionsSector(text, p.sector)) return Scope.SECTOR;
        if (mentionsCountry(text, p.country) || domainImpliesCountry(a.url, p.country)) return Scope.NATIONAL;
        if (mentionsAny(text, p.regions)) return Scope.REGIONAL;
        if (mentionsGlobalMacro(text) || domainImpliesGlobal(a.url)) return Scope.GLOBAL;
        return Scope.UNKNOWN;
    }

    static double scopeWeight(Scope s){
        return switch (s) {
            case SECTOR   -> 1.30;
            case NATIONAL -> 1.20;
            case REGIONAL -> 1.15;
            case GLOBAL   -> 1.10;
            default       -> 1.00;
        };
    }

    static double weightedSentiment(Article a, CompanyProfile p){
        Instant now = Instant.now();
        long ageHrs = Math.max(1, Duration.between(a.publishedAt != null ? a.publishedAt : now, now).toHours());
        double recencyW = 1.0 / Math.sqrt(ageHrs);
        double lengthW  = Math.min(1.0, (a.body != null ? a.body.length() : 0) / 4000.0);
        double scopeW   = scopeWeight(a.scope);
        double w = scopeW * (0.5 * recencyW + 0.5 * lengthW);
        return a.sentiment * (0.6 + 0.4 * w);
    }

    static double averageScoped(List<Article> arts){
        if (arts.isEmpty()) return 0.0;
        double num=0, den=0; Instant now = Instant.now();
        for (Article a: arts){
            long ageHrs = Math.max(1, Duration.between(a.publishedAt != null ? a.publishedAt : now, now).toHours());
            double recencyW = 1.0 / Math.sqrt(ageHrs);
            double lengthW  = Math.min(1.0, (a.body != null ? a.body.length() : 0) / 4000.0);
            double scopeW   = scopeWeight(a.scope);
            double w = scopeW * (0.5 * recencyW + 0.5 * lengthW);
            num += a.sentiment * w; den += w;
        }
        return den==0 ? 0.0 : num/den;
    }

    // ===== TA =====
    static List<Bar> fetchDailyCloses(String ticker, int maxDays) throws Exception {
        String url = "https://www.alphavantage.co/query?function=TIME_SERIES_DAILY_ADJUSTED&symbol=" +
                URLEncoder.encode(ticker, StandardCharsets.UTF_8) + "&outputsize=full&apikey=" + ALPHAVANTAGE_KEY;
        HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode ts = MAPPER.readTree(resp.body()).get("Time Series (Daily)");
        if (ts == null || !ts.isObject()) return List.of();
        List<Bar> bars = new ArrayList<>();
        Iterator<String> it = ts.fieldNames();
        while (it.hasNext()){
            String date = it.next();
            JsonNode d = ts.get(date);
            double close = d.path("5. adjusted close").asDouble(d.path("4. close").asDouble());
            bars.add(new Bar(LocalDate.parse(date), close));
        }
        bars.sort(Comparator.comparing(b -> b.date));
        if (bars.size() > maxDays) bars = bars.subList(bars.size()-maxDays, bars.size());
        return bars;
    }

    static double sma(List<Bar> bars, int period){ if (bars.size() < period) return Double.NaN; double sum=0; for (int i=bars.size()-period;i<bars.size();i++) sum+=bars.get(i).close; return sum/period; }
    static double rsi(List<Bar> bars, int period){ if (bars.size() <= period) return Double.NaN; double gain=0, loss=0; for (int i=bars.size()-period;i<bars.size();i++){ double ch = bars.get(i).close - bars.get(i-1).close; if (ch>=0) gain+=ch; else loss-=ch; } gain/=period; loss/=period; double rs = (loss==0)? 100 : gain/loss; return 100 - (100/(1+rs)); }

    static Signal combineSignal(double sentiment, double close, double sma50, double sma200, double rsi14){
        double trend = (close > sma50 && sma50 > sma200) ? 1.0 : (close > sma200 ? 0.6 : 0.2);
        double rsi   = rsi14 < 30 ? 1.0 : rsi14 > 70 ? 0.0 : 0.5;
        double sent  = (sentiment + 1.0) / 2.0; // -1..+1 -> 0..1
        double score = 0.45*sent + 0.40*trend + 0.15*rsi;
        if (score >= 0.67) return Signal.BUY;
        if (score <= 0.33) return Signal.SELL;
        return Signal.HOLD;
    }

    // ===== Social (Finnhub) =====
    static Social fetchFinnhubSocial(String ticker, LocalDate from) throws Exception {
        String url = String.format("https://finnhub.io/api/v1/stock/social-sentiment?symbol=%s&from=%s&token=%s",
                URLEncoder.encode(ticker, StandardCharsets.UTF_8), from, FINNHUB_KEY);
        HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode()!=200) { return new Social(0,0,0,0); }
        JsonNode root = MAPPER.readTree(resp.body());
        JsonNode reddit = root.get("reddit"); JsonNode twitter = root.get("twitter");
        int rPos=0,rNeg=0,tPos=0,tNeg=0;
        if (reddit!=null && reddit.isArray()) for (JsonNode r: reddit){ rPos += r.path("positiveMention").asInt(0); rNeg += r.path("negativeMention").asInt(0); }
        if (twitter!=null && twitter.isArray()) for (JsonNode t: twitter){ tPos += t.path("positiveMention").asInt(0); tNeg += t.path("negativeMention").asInt(0); }
        return new Social(rPos,rNeg,tPos,tNeg);
    }

    // ===== DB ops =====
    static void upsertSocial(Connection db, String ticker, LocalDate fromDate, Social s) throws SQLException {
        String sql = """
            insert into social_sentiment(ticker, from_date, reddit_pos, reddit_neg, twitter_pos, twitter_neg)
            values (?, ?, ?, ?, ?, ?)
            on conflict (ticker, from_date)
            do update set reddit_pos=excluded.reddit_pos, reddit_neg=excluded.reddit_neg,
                          twitter_pos=excluded.twitter_pos, twitter_neg=excluded.twitter_neg
            """;
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setString(1, ticker);
            ps.setDate(2, Date.valueOf(fromDate));
            ps.setInt(3, s.redditPos);
            ps.setInt(4, s.redditNeg);
            ps.setInt(5, s.twitterPos);
            ps.setInt(6, s.twitterNeg);
            ps.executeUpdate();
        }
    }

    static void insertArticle(Connection db, String ticker, Article a) throws SQLException {
        String sql = """
            insert into news_article(ticker, published_at, scope, raw_sentiment, weighted_score, source, title, url)
            values (?, ?, ?, ?, ?, ?, ?, ?)
            on conflict (url) do nothing
            """;
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setString(1, ticker);
            if (a.publishedAt != null) ps.setTimestamp(2, Timestamp.from(a.publishedAt)); else ps.setNull(2, Types.TIMESTAMP);
            ps.setString(3, a.scope.name());
            ps.setDouble(4, a.sentiment);
            ps.setDouble(5, a.weightedScore);
            ps.setString(6, a.source);
            ps.setString(7, a.title);
            ps.setString(8, a.url);
            ps.executeUpdate();
        }
    }

    static void insertSignal(Connection db, String ticker, double sentiment, double close, double sma50, double sma200, double rsi14, Signal signal) throws SQLException {
        String sql = """
            insert into trading_signal(ticker, sentiment, close, sma50, sma200, rsi14, signal)
            values (?, ?, ?, ?, ?, ?, ?)
            """;
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setString(1, ticker);
            ps.setDouble(2, sentiment);
            ps.setDouble(3, close);
            ps.setDouble(4, sma50);
            ps.setDouble(5, sma200);
            ps.setDouble(6, rsi14);
            ps.setString(7, signal.name());
            ps.executeUpdate();
        }
    }

    // ===== Slack =====
    static void sendSlackAlert(String ticker, double sent, double close, double sma50, double sma200, double rsi14, List<Article> arts) {
        try {
            String top = arts.stream()
                    .sorted(Comparator.comparingDouble((Article x) -> x.weightedScore).reversed())
                    .limit(3)
                    .map(a -> String.format("• [%s] (%.2f) %s – %s", a.scope, a.weightedScore, trim(a.title, 120), a.url))
                    .collect(Collectors.joining("\\n"));

            String text = String.format(
                    ":rocket: *BUY* %s\\nSent: %.2f | Close: %.2f | SMA50: %.2f | SMA200: %.2f | RSI14: %.1f\\nTop news:\\n%s",
                    ticker, sent, close, sma50, sma200, rsi14, top
            );

            String payload = "{\"text\":\"" + text.replace("\"","\\\"") + "\"}";
            HttpRequest req = HttpRequest.newBuilder(URI.create(SLACK_WEBHOOK_URL))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HTTP.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {}
    }

    // ===== Helpers (text, parse, heuristics) =====
    static String text(JsonNode n, String field){ JsonNode v=n.get(field); return (v==null||v.isNull())?null:v.asText(); }
    static Instant parseInstant(String iso){ if (iso==null) return null; try { return Instant.from(DateTimeFormatter.ISO_DATE_TIME.parse(iso)); } catch(Exception e){ return null; } }

    static boolean mentionsSector(String text, String sector){
        if (sector == null || sector.isBlank()) return false;
        List<String> kws = SECTOR_KEYWORDS.getOrDefault(sector.toLowerCase(Locale.ROOT), List.of());
        if (!kws.isEmpty()) for (String k: kws) if (text.contains(k)) return true;
        return text.contains(sector.toLowerCase(Locale.ROOT));
    }
    static boolean mentionsCountry(String text, String country){
        if (country == null || country.isBlank()) return false;
        List<String> aliases = COUNTRY_ALIASES.getOrDefault(country.toLowerCase(Locale.ROOT), List.of(country.toLowerCase(Locale.ROOT)));
        for (String a : aliases) if (text.contains(a)) return true;
        return false;
    }
    static boolean domainImpliesCountry(String url, String country){
        if (url == null || country == null) return false; String u = url.toLowerCase(Locale.ROOT);
        if (country.equalsIgnoreCase("Netherlands") && (u.contains(".nl/") || u.endsWith(".nl"))) return true;
        if (country.equalsIgnoreCase("United States") && (u.contains(".gov/") || u.endsWith(".gov"))) return true;
        if (country.equalsIgnoreCase("United Kingdom") && (u.endsWith(".uk") || u.contains(".gov.uk"))) return true;
        if (country.equalsIgnoreCase("Germany") && (u.endsWith(".de"))) return true;
        return false;
    }
    static boolean mentionsAny(String text, Set<String> words){ if (words == null || words.isEmpty()) return false; for (String w : words) if (text.contains(w.toLowerCase(Locale.ROOT))) return true; return false; }
    static boolean mentionsGlobalMacro(String text){ return text.contains("federal reserve") || text.contains("ecb") || text.contains("bank of england") || text.contains("rate hike") || text.contains("rate cut") || text.contains("opec") || text.contains("geopolitical") || text.contains("tariff") || text.contains("inflation") || text.contains("cpi") || text.contains("pmi") || text.contains("fx") || text.contains("currency"); }
    static boolean domainImpliesGlobal(String url){ if (url == null) return false; String u = url.toLowerCase(Locale.ROOT); return u.contains("imf.org") || u.contains("worldbank.org") || u.contains("ecb.europa.eu") || u.contains("bis.org") || u.contains("opec.org") || u.contains("who.int") || u.contains("wto.org"); }

    static Map<String, List<String>> buildCountryAliases(){
        Map<String,List<String>> m = new HashMap<>();
        m.put("united states", List.of("united states","u.s.","us","usa","america"));
        m.put("netherlands",   List.of("netherlands","nederland","dutch"));
        m.put("united kingdom",List.of("united kingdom","uk","u.k.","britain","england"));
        m.put("germany",       List.of("germany","deutschland"));
        m.put("france",        List.of("france","français"));
        m.put("italy",         List.of("italy","italia"));
        m.put("china",         List.of("china","prc"));
        m.put("japan",         List.of("japan","nihon"));
        return m;
    }
    static Map<String, List<String>> buildSectorKeywords(){
        Map<String,List<String>> m = new HashMap<>();
        m.put("technology", List.of("semiconductor","chip","cloud","ai","artificial intelligence","data center","software","hardware","gpu","foundry"));
        m.put("communication services", List.of("social media","advertising","streaming","telecom","broadband"));
        m.put("consumer discretionary", List.of("retail","e-commerce","ev","automotive","apparel","luxury"));
        m.put("consumer staples", List.of("grocery","beverage","household products","tobacco"));
        m.put("health care", List.of("fda","clinical trial","drug approval","biotech","vaccine","medtech"));
        m.put("financials", List.of("bank","loan","credit","mortgage","insurance","fintech","basel"));
        m.put("industrials", List.of("manufacturing","logistics","aerospace","defense","supply chain","machinery"));
        m.put("energy", List.of("opec","oil","gas","lng","refinery","upstream","downstream","renewables"));
        m.put("materials", List.of("mining","steel","lithium","copper","chemicals","commodities"));
        m.put("utilities", List.of("electricity","grid","power plant","tariff","renewable"));
        m.put("real estate", List.of("reits","rent","occupancy","commercial real estate","cap rate"));
        return m;
    }

    // ===== CSV helper =====
    static class CSVWriter implements Closeable {
        private final PrintWriter out;
        CSVWriter(String path) throws IOException { this.out = new PrintWriter(new OutputStreamWriter(new FileOutputStream(path), StandardCharsets.UTF_8)); }
        void header(String... cols){ row(cols); }
        void row(String... cols){ String line = Arrays.stream(cols).map(CSVWriter::esc).collect(Collectors.joining(",")); out.println(line); out.flush(); }
        static String esc(String s){ if (s == null) return ""; boolean need = s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r"); String t = s.replace("\"","\"\""); return need ? "\""+t+"\"" : t; }
        @Override public void close(){ out.close(); }
    }
}
