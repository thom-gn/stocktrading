CREATE TABLE news_article (
    id BIGINT IDENTITY PRIMARY KEY,
    ticker NVARCHAR(50) NOT NULL,
    published_at DATETIMEOFFSET,
    scope NVARCHAR(50),
    raw_sentiment FLOAT,
    weighted_score FLOAT,
    source NVARCHAR(255),
    title NVARCHAR(500),
    url NVARCHAR(1000) UNIQUE
);

CREATE TABLE social_sentiment (
    id BIGINT IDENTITY PRIMARY KEY,
    ticker NVARCHAR(50) NOT NULL,
    from_date DATE NOT NULL,
    reddit_pos INT DEFAULT 0,
    reddit_neg INT DEFAULT 0,
    twitter_pos INT DEFAULT 0,
    twitter_neg INT DEFAULT 0,
    created_at DATETIMEOFFSET DEFAULT SYSDATETIMEOFFSET(),
    CONSTRAINT uq_ticker_from UNIQUE (ticker, from_date)
);

CREATE TABLE trading_signal (
    id BIGINT IDENTITY PRIMARY KEY,
    ticker NVARCHAR(50) NOT NULL,
    computed_at DATETIMEOFFSET DEFAULT SYSDATETIMEOFFSET(),
    sentiment FLOAT,
    [close] FLOAT,
    sma50 FLOAT,
    sma200 FLOAT,
    rsi14 FLOAT,
    signal NVARCHAR(20)
);

