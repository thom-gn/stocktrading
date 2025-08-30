package com.tag.stocktrading.model;

import java.time.LocalDate;

public class Bar { 
	public LocalDate date; 
	public double close; 
	public Bar(LocalDate d,double c){ 
		date=d; close=c; 
		} 
	}
