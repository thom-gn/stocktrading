package com.tag.stocktrading.service;

import com.tag.stocktrading.model.Social;

import java.time.LocalDate;

public class SocialAggregatorService {
    private final RedditService reddit;
    private final StocktwitsService stocktwits;

    public SocialAggregatorService(RedditService reddit, StocktwitsService stocktwits) {
        this.reddit = reddit;
        this.stocktwits = stocktwits;
    }

    /** Keep signature compatible with your existing call sites */
    public Social fetchSocial(String ticker, LocalDate from) throws Exception {
        int rPos=0, rNeg=0, sPos=0, sNeg=0;

        try {
            Social r = reddit != null ? reddit.fetchCounts(ticker) : new Social(0,0,0,0);
            rPos = r.redditPos; rNeg = r.redditNeg;
        } catch (Exception e) {
            System.out.println("Reddit fetch failed for " + ticker + ": " + e.getMessage());
        }
        try {
            Social st = stocktwits != null ? stocktwits.fetchCounts(ticker) : new Social(0,0,0,0);
            sPos = st.twitterPos; sNeg = st.twitterNeg;
        } catch (Exception e) {
            System.out.println("Stocktwits fetch failed for " + ticker + ": " + e.getMessage());
        }

        return new Social(rPos, rNeg, sPos, sNeg);
    }
}
