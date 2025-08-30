package com.tag.stocktrading.io;

import com.tag.stocktrading.model.*;
import java.sql.*;
import java.time.*;
import java.util.List;

public class DbService {
  public static Connection open(String url, String user, String pass) throws SQLException { return DriverManager.getConnection(url, user, pass); }

  public static void upsertSocial(Connection db, String ticker, LocalDate fromDate, Social s) throws SQLException {
    String sql = """
        MERGE INTO social_sentiment AS t
        USING (VALUES (?, ?)) AS src(ticker, from_date)
          ON t.ticker = src.ticker AND t.from_date = src.from_date
        WHEN MATCHED THEN
          UPDATE SET reddit_pos = ?, reddit_neg = ?, twitter_pos = ?, twitter_neg = ?
        WHEN NOT MATCHED THEN
          INSERT (ticker, from_date, reddit_pos, reddit_neg, twitter_pos, twitter_neg)
          VALUES (src.ticker, src.from_date, ?, ?, ?, ?);
        """;
    try (PreparedStatement ps = db.prepareStatement(sql)) {
      int i = 1;
      ps.setString(i++, ticker);
      ps.setDate(i++, Date.valueOf(fromDate));
      // update values
      ps.setInt(i++, s.redditPos);
      ps.setInt(i++, s.redditNeg);
      ps.setInt(i++, s.twitterPos);
      ps.setInt(i++, s.twitterNeg);
      // insert values
      ps.setInt(i++, s.redditPos);
      ps.setInt(i++, s.redditNeg);
      ps.setInt(i++, s.twitterPos);
      ps.setInt(i++, s.twitterNeg);
      ps.executeUpdate();
    }
  }

  public static void insertArticle(Connection db, String ticker, Article a) throws SQLException {
    String sql = """
        IF NOT EXISTS (SELECT 1 FROM news_article WHERE url = ?)
        BEGIN
          INSERT INTO news_article
            (ticker, published_at, scope, raw_sentiment, weighted_score, source, title, url)
          VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        END
        """;
    try (PreparedStatement ps = db.prepareStatement(sql)) {
      int i = 1;
      ps.setString(i++, a.url); // exists check
      ps.setString(i++, ticker);
      if (a.publishedAt != null) {
        OffsetDateTime odt = a.publishedAt.atOffset(ZoneOffset.UTC);
        ps.setObject(i++, odt); // DATETIMEOFFSET
      } else {
        ps.setNull(i++, Types.TIMESTAMP_WITH_TIMEZONE);
      }
      ps.setString(i++, a.scope.name());
      ps.setDouble(i++, a.sentiment);
      ps.setDouble(i++, a.weightedScore);
      ps.setString(i++, a.source);
      ps.setString(i++, a.title);
      ps.setString(i++, a.url);
      ps.executeUpdate();
    }
  }

  public static void insertSignal(Connection db, String ticker,
                                  double newsSent, double close, double sma50, double sma200, double rsi14,
                                  double socialIndex, int socialVolume, double finalScore,
                                  Signal signal) throws SQLException {
    String sql = """
        INSERT INTO trading_signal
          (ticker, sentiment, [close], sma50, sma200, rsi14,
           social_index, social_volume, score, signal)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;
    try (PreparedStatement ps = db.prepareStatement(sql)) {
      int i = 1;
      ps.setString(i++, ticker);
      ps.setDouble(i++, newsSent);
      ps.setDouble(i++, close);
      ps.setDouble(i++, sma50);
      ps.setDouble(i++, sma200);
      ps.setDouble(i++, rsi14);
      ps.setDouble(i++, socialIndex);
      ps.setInt(i++, socialVolume);
      ps.setDouble(i++, finalScore);
      ps.setString(i++, signal.name());
      ps.executeUpdate();
    }
  }
  
  public static void insertUniverseSnapshot(Connection db, LocalDate asOfDate, List<String> tickers) throws SQLException {
	    if (tickers == null || tickers.isEmpty()) return;
	    String sql = "INSERT INTO universe_members (as_of_date, ticker) VALUES (?, ?)";
	    try (PreparedStatement ps = db.prepareStatement(sql)) {
	      for (String t : tickers) {
	        ps.setDate(1, Date.valueOf(asOfDate));
	        ps.setString(2, t);
	        ps.addBatch();
	      }
	      ps.executeBatch();
	    }
	  }

	  public static void insertDiscoveryCandidates(Connection db, Instant runAt, List<String> tickers, List<Double> scores) throws SQLException {
	    if (tickers == null || scores == null || tickers.isEmpty()) return;
	    String sql = "INSERT INTO discovery_candidates (run_at, rank, ticker, score) VALUES (?, ?, ?, ?)";
	    try (PreparedStatement ps = db.prepareStatement(sql)) {
	      for (int i=0; i<tickers.size(); i++) {
	        ps.setObject(1, runAt.atOffset(ZoneOffset.UTC));
	        ps.setInt(2, i+1);
	        ps.setString(3, tickers.get(i));
	        ps.setDouble(4, scores.get(i));
	        ps.addBatch();
	      }
	      ps.executeBatch();
	    }
	  }
}
