package com.tag.stocktrading.model;

import java.time.Instant;

public class Article {
  public String title, description, content, url, source;
  public String body; public Instant publishedAt;
  public double sentiment; public Scope scope = Scope.UNKNOWN; public double weightedScore;
  public String bodyOrFallback(){
    String fb = (title!=null?title:"") + " " + (description!=null?description:"") + " " + (content!=null?content:"");
    return (body!=null && !body.isBlank()) ? body : fb;
  }
}
